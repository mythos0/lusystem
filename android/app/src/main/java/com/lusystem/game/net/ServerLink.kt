package com.lusystem.game.net

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lusystem.game.BuildConfig
import com.lusystem.game.auth.Lxa
import com.lusystem.game.premium.ItemStore
import com.lusystem.game.premium.ThemeManager
import com.lusystem.game.ui.PremiumActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * Link to the owner's LuSystem Windows server through its Cloudflare tunnel.
 *
 * - discovers the current tunnel URL from server/tunnel.json on GitHub (signed)
 * - LXA-1 passwordless handshake
 * - realtime event loop (long-poll): notifications with images, premium gifts,
 *   grants, denials, catalog changes
 * - match-status heartbeat (online/offline + playing state on the dashboard)
 */
object ServerLink {

    const val TUNNEL_JSON_URL =
        "https://raw.githubusercontent.com/mythos0/lusystem/main/server/tunnel.json"

    sealed class State {
        object Disconnected : State()
        object Discovering : State()
        data class Online(val url: String, val playerName: String? = null) : State()
        data class Error(val msg: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Disconnected)
    val state: StateFlow<State> get() = _state

    @Volatile var baseUrl: String? = null
        private set
    @Volatile var session: Lxa.Session? = null
        private set

    private lateinit var appCtx: Context
    val deviceId: String by lazy {
        val prefs = appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
        var id = prefs.getString("deviceId", null)
        if (id == null) {
            id = try {
                android.provider.Settings.Secure.getString(appCtx.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
            } catch (e: Exception) { null } ?: java.util.UUID.randomUUID().toString()
            prefs.edit().putString("deviceId", id).apply()
        }
        id
    }

    var playerName: String
        get() = appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE).getString("playerName", "Player") ?: "Player"
        set(v) { appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE).edit().putString("playerName", v).apply() }

    @Volatile private var loopRunning = false
    @Volatile private var wantRunning = false
    @Volatile private var lastStatusSent = 0L
    @Volatile private var currentStatus = "idle"

    private val deviceInfo: String
        get() = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}|Android ${android.os.Build.VERSION.RELEASE}|app ${BuildConfig.VERSION_NAME}"

    fun init(context: Context) {
        appCtx = context.applicationContext
    }

    fun onAppForeground() {
        wantRunning = true
        if (!loopRunning) {
            loopRunning = true
            thread(name = "server-link", isDaemon = true) { loop() }
        }
    }

    fun onAppBackground() {
        wantRunning = false
    }

    /** Always-on mode: keep the link alive even when the app is backgrounded (LinkService). */
    @Volatile var alwaysOn = false

    private val monitor = Object()
    @Volatile private var forceDiscover = false

    /** Interruptible sleep so [kick] can wake the loop instantly. */
    private fun sleepQuiet(ms: Long) {
        synchronized(monitor) { monitor.wait(ms) }
    }

    /** Force immediate re-discovery + reconnect (watchdog / network change). */
    fun kick() {
        forceDiscover = true
        session = null
        baseUrl = null
        synchronized(monitor) { monitor.notifyAll() }
    }

    /** Ensure a working tunnel URL + LXA session; true when ready. */
    fun ensureSession(): Boolean {
        if (session != null && baseUrl != null) return true
        if (baseUrl == null && !discover()) return false
        return hello()
    }

    /** Authenticated POST to the LuServer; null on transport failure. */
    fun apiPost(path: String, body: JSONObject): HttpResult? {
        val base = baseUrl ?: return null
        return try {
            Http.postJson(base.trimEnd('/') + path, body, sessionHeaders(), 15000)
        } catch (_: Exception) { null }
    }

    /** Authenticated GET to the LuServer; null on transport failure. */
    fun apiGet(path: String): HttpResult? {
        val base = baseUrl ?: return null
        return try {
            Http.getJson(base.trimEnd('/') + path, sessionHeaders(), 15000)
        } catch (_: Exception) { null }
    }

    private fun loop() {
        var lastDiscoveryAttempt = 0L
        while (true) {
            try {
                if (!wantRunning && !alwaysOn) {
                    _state.value = State.Disconnected
                    sleepQuiet(1500)
                    continue
                }
                if (baseUrl == null || session == null) {
                    val now = System.currentTimeMillis()
                    if (forceDiscover || now - lastDiscoveryAttempt > 45000) {
                        forceDiscover = false
                        lastDiscoveryAttempt = now
                        _state.value = State.Discovering
                        if (discover()) {
                            hello()
                        }
                    }
                    if (session == null) {
                        if (_state.value !is State.Error) _state.value = State.Disconnected
                        sleepQuiet(5000)
                        continue
                    }
                }
                // event long-poll
                val base = baseUrl!!
                val since = appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
                    .getLong("eventCursor", 0)
                val url = base.trimEnd('/') + "/api/events?deviceId=" + java.net.URLEncoder.encode(deviceId, "UTF-8") +
                    "&since=$since"
                val resp = Http.getJson(url, sessionHeaders(), timeoutMs = 35000)
                if (resp.status == 401 || resp.status == 403) {
                    session = null
                    continue
                }
                if (resp.status == 200) {
                    _state.value = State.Online(base, playerName)
                    val body = resp.json()
                    if (body.optBoolean("ok")) {
                        val evs = body.optJSONArray("events")
                        val ackIds = ArrayList<Long>()
                        if (evs != null) {
                            for (i in 0 until evs.length()) {
                                val env = evs.getJSONObject(i)
                                val id = env.optLong("eventId", 0)
                                try {
                                    if (Lxa.verifyEventSig(env)) {
                                        dispatch(env)
                                    }
                                } catch (e: Exception) { /* skip malformed */ }
                                if (id > 0) ackIds.add(id)
                            }
                        }
                        if (ackIds.isNotEmpty()) {
                            appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
                                .edit().putLong("eventCursor", ackIds.max()).apply()
                            thread(isDaemon = true) {
                                try { ack(ackIds) } catch (_: Exception) {}
                            }
                        }
                        // heartbeat status every 30 s while connected
                        val now = System.currentTimeMillis()
                        if (now - lastStatusSent > 30000) sendStatus(currentStatus, force = true)
                    }
                } else {
                    sleepQuiet(3000)
                }
            } catch (e: Exception) {
                _state.value = State.Disconnected
                baseUrl = null
                session = null
                sleepQuiet(8000)
            }
        }
    }

    /** Fetch + verify tunnel.json from GitHub. */
    fun discover(): Boolean {
        return try {
            val r = Http.getJson("$TUNNEL_JSON_URL?t=${System.currentTimeMillis()}", timeoutMs = 15000)
            if (r.status != 200) return false
            val info = Lxa.verifyTunnelJson(r.text())
            if (info == null) {
                _state.value = State.Error("server link not published yet")
                false
            } else {
                baseUrl = info.url
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    fun sessionHeaders(): Map<String, String> {
        val s = session ?: return emptyMap()
        return mapOf("X-LXA-Session" to s.header())
    }

    /** LXA-1 handshake. */
    fun hello(): Boolean {
        val base = baseUrl ?: return false
        return try {
            val ts = System.currentTimeMillis() / 1000
            val nonce = Lxa.newNonce()
            val body = JSONObject()
                .put("deviceId", deviceId)
                .put("playerName", playerName)
                .put("deviceInfo", deviceInfo)
                .put("ts", ts)
                .put("nonce", nonce)
            val r = Http.postJson(
                base.trimEnd('/') + "/api/hello", body,
                mapOf("X-LXA-Auth" to Lxa.helloAuth(deviceId, ts, nonce)),
                timeoutMs = 15000
            )
            if (r.status == 200 && r.json().optBoolean("ok")) {
                val o = r.json()
                val ts2 = o.getLong("ts2")
                val pid = o.getString("serverPublicId")
                session = Lxa.computeSession(deviceId, ts2, pid)
                true
            } else false
        } catch (e: Exception) {
            false
        }
    }

    fun ack(ids: List<Long>) {
        val base = baseUrl ?: return
        Http.postJson(
            base.trimEnd('/') + "/api/ack",
            JSONObject().put("eventIds", org.json.JSONArray(ids)), sessionHeaders(), 15000
        )
    }

    /** Report match status to the server dashboard (online/offline + match state). */
    fun sendStatus(status: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && status == currentStatus && now - lastStatusSent < 25000) return
        val base = baseUrl ?: return
        val s = session ?: return
        currentStatus = status
        lastStatusSent = now
        thread(isDaemon = true) {
            try {
                Http.postJson(
                    base.trimEnd('/') + "/api/status",
                    JSONObject().put("status", status).put("deviceId", deviceId)
                        .put("playerName", playerName),
                    mapOf("X-LXA-Session" to s.header()), 12000
                )
            } catch (_: Exception) {}
        }
    }

    private fun dispatch(env: JSONObject) {
        val type = env.optString("type")
        val payload = env.optJSONObject("payload") ?: return
        when (type) {
            "notification" -> {
                val imageUrl = if (payload.has("imageUrl") && !payload.isNull("imageUrl"))
                    payload.getString("imageUrl") else null
                NotifyCenter.addServerNotification(
                    appCtx, payload.optString("title", "LuSystem"),
                    payload.optString("body", ""), imageUrl, env.optLong("ts", System.currentTimeMillis())
                )
            }
            "gift", "grant" -> {
                val item = ItemStore.installFromServer(env) { url, dest ->
                    val abs = if (url.startsWith("http")) url else baseUrl!!.trimEnd('/') + url
                    Http.downloadToFile(abs, dest, sessionHeaders())
                }
                if (item == null) {
                    NotifyCenter.banner(appCtx, "Premium item failed to install")
                } else if (item.hotApply) {
                    ThemeManager.apply(item)
                    NotifyCenter.banner(appCtx, "Premium item received: ${item.name} — applied!")
                } else {
                    NotifyCenter.banner(appCtx, "Premium item received: ${item.name}")
                    NotifyCenter.restartNeeded(appCtx, item)
                }
            }
            "denied" -> {
                NotifyCenter.banner(appCtx, "Request denied: ${payload.optString("name", "item")}")
            }
            "catalog_changed" -> { /* shop refreshes next open */ }
        }
    }

    // ------------------------------------------------------------------
    // Shop API
    // ------------------------------------------------------------------

    fun catalog(): org.json.JSONArray? {
        val base = baseUrl ?: return null
        if (session == null && !hello()) return null
        return try {
            val r = Http.getJson(base.trimEnd('/') + "/api/premium/catalog", sessionHeaders(), 15000)
            if (r.status == 200) r.json().optJSONArray("items") else null
        } catch (e: Exception) { null }
    }

    fun requestItem(itemId: String): Boolean {
        val base = baseUrl ?: return false
        if (session == null && !hello()) return false
        return try {
            val r = Http.postJson(
                base.trimEnd('/') + "/api/premium/request",
                JSONObject().put("itemId", itemId), sessionHeaders(), 15000
            )
            r.status == 200 && r.json().optBoolean("ok")
        } catch (e: Exception) { false }
    }
}

/**
 * Server notifications: in-app overlay + rich system notification with image,
 * plus lightweight banners ("item received") and restart-needed prompts.
 */
object NotifyCenter {

    data class ServerNotification(
        val eventId: Long,
        val title: String,
        val body: String,
        val imageUrl: String?,
        val bitmap: Bitmap?,
        val ts: Long,
        var read: Boolean = false
    )

    private val _items = MutableStateFlow<List<ServerNotification>>(emptyList())
    val items: StateFlow<List<ServerNotification>> get() = _items

    @Volatile var overlayListener: ((ServerNotification) -> Unit)? = null
    @Volatile var bannerListener: ((String) -> Unit)? = null
    @Volatile var restartListener: ((com.lusystem.game.premium.PremiumItem) -> Unit)? = null

    private const val CHANNEL_SERVER = "lusystem_server"

    fun addServerNotification(ctx: Context, title: String, body: String, imageUrl: String?, ts: Long) {
        var bitmap: Bitmap? = null
        if (imageUrl != null) {
            thread(isDaemon = true) {
                try {
                    val base = ServerLink.baseUrl ?: return@thread
                    val abs = if (imageUrl.startsWith("http")) imageUrl else base.trimEnd('/') + imageUrl
                    val tmp = File(ctx.cacheDir, "notif_img_${ts}.png")
                    Http.downloadToFile(abs, tmp, ServerLink.sessionHeaders())
                    val bmp = BitmapFactory.decodeFile(tmp.absolutePath)
                    val n = ServerNotification(ts, title, body, imageUrl, bmp, ts)
                    synchronized(_items) {
                        _items.value = listOf(n) + _items.value.take(49)
                    }
                    overlayListener?.invoke(n)
                    postSystem(ctx, n)
                } catch (_: Exception) {}
            }
            // show text-only immediately, image follows
            val n = ServerNotification(ts, title, body, imageUrl, null, ts)
            synchronized(_items) { _items.value = listOf(n) + _items.value.take(49) }
            overlayListener?.invoke(n)
            postSystem(ctx, n)
        } else {
            val n = ServerNotification(ts, title, body, null, null, ts)
            synchronized(_items) { _items.value = listOf(n) + _items.value.take(49) }
            overlayListener?.invoke(n)
            postSystem(ctx, n)
        }
    }

    fun banner(ctx: Context, msg: String) {
        overlayListenerSafe { }
        bannerListener?.invoke(msg)
        // also post a low-key system notification when app in background
    }

    fun restartNeeded(ctx: Context, item: com.lusystem.game.premium.PremiumItem) {
        restartListener?.invoke(item)
    }

    fun markAllRead() {
        synchronized(_items) {
            _items.value = _items.value.map { it.copy(read = true) }
        }
    }

    private fun overlayListenerSafe(x: () -> Unit) = x()

    private fun postSystem(ctx: Context, n: ServerNotification) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVER, "Server notifications", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val pi = PendingIntent.getActivity(ctx, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(ctx, CHANNEL_SERVER)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(n.title)
            .setContentText(n.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.body))
            .setAutoCancel(true)
            .setContentIntent(pi)
        if (n.bitmap != null) {
            b.setStyle(NotificationCompat.BigPictureStyle().bigPicture(n.bitmap).setSummaryText(n.body))
        }
        try {
            nm.notify((n.eventId % 100000).toInt() + 200, b.build())
        } catch (_: Exception) {}
    }
}

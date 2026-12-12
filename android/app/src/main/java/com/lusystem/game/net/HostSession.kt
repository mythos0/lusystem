package com.lusystem.game.net

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.lusystem.game.game.Capture
import com.lusystem.game.game.Engine
import com.lusystem.game.game.GEvent
import com.lusystem.game.game.HomeEvent
import com.lusystem.game.game.LegalMove
import com.lusystem.game.game.MatchStartEvent
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RollEvent
import com.lusystem.game.game.RuleOptions
import com.lusystem.game.game.ShadowEngine
import com.lusystem.game.game.TurnEvent
import com.lusystem.game.game.WinEvent
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Drives an [Engine]: AI turns, remote-player timeouts, and UI callbacks.
 * Used by the host device for every mode (local, WiFi, hotspot, BT, tunnel).
 */
class MatchDriver(
    val engine: Engine,
    private val ui: Ui,
    var remoteTimeoutMs: Long = 60000L,
    /** Simulated AI thinking delay (600–1200ms feels human in-game; small in tests). */
    var aiDelayMs: Long = 850L
) {
    interface Ui {
        fun onEvents(events: List<GEvent>)               // driver thread
        fun onNeedRoll(seat: Int)                        // main thread
        fun onNeedMove(seat: Int, legal: List<LegalMove>)// main thread
        fun onMatchOver(placements: List<Int>)           // main thread
    }

    private val main = Handler(Looper.getMainLooper())
    private val sched: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "match-driver").apply { isDaemon = true }
    }
    @Volatile private var shutdown = false
    @Volatile private var pendingRemoteTimeoutSeat = -1

    fun start() {
        fireEvents(listOf(engine.events.first())) // match_start
        // Emit the first TurnEvent so the just-opened GameActivity / guests replay
        // it and know whose turn it is (engine state alone carries no event).
        fireEvents(listOf(engine.turnEventForCurrent()))
        main.post { pumpUiState() }
        scheduleAiIfNeeded()
    }

    /**
     * Re-deliver the current input requirement to the UI.
     *
     * GameActivity attaches AFTER start(): startActivity is async while this
     * driver's first pumpUiState already ran on the main queue, so the first
     * roll prompt went to the previous (stub) ui and was lost. GameActivity
     * calls this once it is set up — without it the match would sit at
     * "Starting match..." forever with ROLL disabled.
     */
    fun promptNow() {
        main.post { pumpUiState() }
    }

    /** Roll for a LOCAL seat (host device, incl. pass & play). */
    fun hostRoll(): RollEvent? {
        val spec = engine.seats[engine.turn] ?: return null
        if (spec.kind != PlayerKind.LOCAL || engine.dice != 0) return null
        val before = engine.seq
        val ev = engine.roll()
        val new = engine.eventsSince(before)
        fireEvents(new)
        main.post { pumpUiState() }
        scheduleAiIfNeeded()
        scheduleRemoteTimeoutIfNeeded()
        return ev
    }

    fun hostMove(tokenIdx: Int): Boolean {
        val spec = engine.seats[engine.turn] ?: return false
        if (spec.kind != PlayerKind.LOCAL || engine.dice == 0) return false
        return applyMoveChecked(tokenIdx)
    }

    /** Roll for a REMOTE seat (network request). */
    fun remoteRoll(seat: Int): Boolean {
        val spec = engine.seats[engine.turn] ?: return false
        if (engine.turn != seat || spec.kind != PlayerKind.REMOTE || engine.dice != 0) return false
        val before = engine.seq
        engine.roll()
        fireEvents(engine.eventsSince(before))
        main.post { pumpUiState() }
        scheduleAiIfNeeded()
        scheduleRemoteTimeoutIfNeeded()
        return true
    }

    fun remoteMove(seat: Int, tokenIdx: Int): Boolean {
        val spec = engine.seats[engine.turn] ?: return false
        if (engine.turn != seat || spec.kind != PlayerKind.REMOTE || engine.dice == 0) return false
        return applyMoveChecked(tokenIdx)
    }

    private fun applyMoveChecked(tokenIdx: Int): Boolean {
        if (engine.legalMoves().none { it.token == tokenIdx }) return false
        val before = engine.seq
        engine.applyMove(tokenIdx)
        fireEvents(engine.eventsSince(before))
        main.post { pumpUiState() }
        if (engine.gameOver) {
            main.post { ui.onMatchOver(engine.finished.toList()) }
        } else {
            scheduleAiIfNeeded()
            scheduleRemoteTimeoutIfNeeded()
        }
        return true
    }

    private fun fireEvents(events: List<GEvent>) {
        if (events.isNotEmpty()) ui.onEvents(events)
    }

    /** Called on main thread: tells the UI what input is needed now. */
    private fun pumpUiState() {
        if (shutdown || engine.gameOver) return
        val seat = engine.turn
        val spec = engine.seats[seat] ?: return
        when (spec.kind) {
            PlayerKind.LOCAL -> if (engine.dice == 0) ui.onNeedRoll(seat) else ui.onNeedMove(seat, engine.legalMoves())
            else -> {}
        }
    }

    private fun scheduleAiIfNeeded() {
        val seat = engine.turn
        val spec = engine.seats[seat] ?: return
        if (spec.kind == PlayerKind.AI) {
            sched.schedule({ aiStep() }, aiDelayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun scheduleRemoteTimeoutIfNeeded() {
        val seat = engine.turn
        val spec = engine.seats[seat] ?: return
        if (spec.kind == PlayerKind.REMOTE) {
            pendingRemoteTimeoutSeat = seat
            sched.schedule({
                if (!shutdown && !engine.gameOver && engine.turn == seat && pendingRemoteTimeoutSeat == seat) {
                    autoPlayFor(seat)
                }
            }, remoteTimeoutMs, TimeUnit.MILLISECONDS)
        } else {
            pendingRemoteTimeoutSeat = -1
        }
    }

    /** Auto-play (best move) for a seat — used for AI and for timed-out remote players. */
    fun autoPlayFor(seat: Int) {
        if (shutdown || engine.gameOver || engine.turn != seat) return
        val spec = engine.seats[seat] ?: return
        val level = if (spec.kind == PlayerKind.AI) spec.aiLevel else 2
        val before = engine.seq
        if (engine.dice == 0) {
            engine.roll()
            if (!engine.gameOver && engine.turn == seat && engine.dice != 0) {
                val legal = engine.legalMoves()
                if (legal.isNotEmpty()) {
                    engine.applyMove(com.lusystem.game.game.Ai.choose(engine, level).token)
                }
            }
        } else {
            val legal = engine.legalMoves()
            if (legal.isNotEmpty()) {
                engine.applyMove(com.lusystem.game.game.Ai.choose(engine, level).token)
            }
        }
        fireEvents(engine.eventsSince(before))
        main.post { pumpUiState() }
        if (engine.gameOver) main.post { ui.onMatchOver(engine.finished.toList()) }
        else { scheduleAiIfNeeded(); scheduleRemoteTimeoutIfNeeded() }
    }

    private fun aiStep() {
        if (shutdown || engine.gameOver) return
        val seat = engine.turn
        val spec = engine.seats[seat] ?: return
        if (spec.kind != PlayerKind.AI) return
        autoPlayFor(seat)
    }

    fun shutdown() {
        shutdown = true
        sched.shutdownNow()
    }
}

/**
 * Host-side lobby + match session. Owns seats, the embedded HTTP server,
 * the Bluetooth host, and (optionally) a Cloudflare tunnel for remote join.
 */
class HostSession(
    hostName: String,
    @Volatile var rules: RuleOptions,
    @Volatile var ui: HostUi
) {
    interface HostUi {
        fun onLobbyChanged(seats: List<PlayerSpec>, statuses: Map<Int, String>)   // main thread
        fun onEvents(events: List<GEvent>)                                        // network/driver thread
        fun onMatchStarted(specs: List<PlayerSpec>, rules: RuleOptions)           // main thread
        fun onNeedRoll(seat: Int)                                                 // main thread
        fun onNeedMove(seat: Int, legal: List<LegalMove>)                         // main thread
        fun onMatchOver(placements: List<Int>)                                    // main thread
        fun onPlayerStatus(seat: Int, status: String)                             // main thread
    }

    val seats: Array<PlayerSpec?> = arrayOfNulls(4)
    val playerStatus = HashMap<Int, String>()
    private val conns = HashMap<Int, Conn>() // remote connections per seat
    class Conn(val deviceId: String, @Volatile var lastSeen: Long)

    @Volatile var started = false
    @Volatile var engine: Engine? = null
    @Volatile var driver: MatchDriver? = null
    var httpServer: MiniHttpServer? = null
        private set
    var btHost: BtHost? = null
        private set
    @Volatile var tunnelUrl: String? = null

    val lock = Object()
    var lobbyRev = 0L
        private set

    private val main = Handler(Looper.getMainLooper())

    init {
        seats[0] = PlayerSpec(0, PlayerKind.LOCAL, hostName)
        playerStatus[0] = "lobby"
        bumpLobby()
    }
    private fun bumpLobby() {
        synchronized(lock) {
            lobbyRev++
            lock.notifyAll()
        }
        main.post { ui.onLobbyChanged(seats.filterNotNull(), HashMap(playerStatus)) }
    }

    // ------------------------------------------------------------------
    // Seat management (host UI)
    // ------------------------------------------------------------------

    fun addLocalSeat(name: String): Int? = addSeat(PlayerKind.LOCAL, name, 1)
    fun addAiSeat(name: String, level: Int): Int? = addSeat(PlayerKind.AI, name, level)

    private fun addSeat(kind: PlayerKind, name: String, level: Int): Int? {
        if (started) return null
        val seat = synchronized(lock) {
            val s = seats.indexOfFirst { it == null }
            if (s >= 0) {
                seats[s] = PlayerSpec(s, kind, name, level)
                playerStatus[s] = "lobby"
            }
            s
        }
        if (seat < 0) return null
        bumpLobby()
        return seat
    }

    fun removeSeat(seat: Int) {
        if (started || seat == 0) return
        synchronized(lock) {
            seats[seat] = null
            playerStatus.remove(seat)
            conns.remove(seat)
        }
        bumpLobby()
    }

    fun activeSeatCount(): Int = seats.count { it != null }

    // ------------------------------------------------------------------
    // Transports
    // ------------------------------------------------------------------

    fun startHttp(port: Int = 4761): Int {
        stopHttp()
        val srv = MiniHttpServer(port) { req -> httpRoute(req) }
        srv.start()
        httpServer = srv
        return srv.boundPort
    }

    fun stopHttp() {
        httpServer?.stop()
        httpServer = null
    }

    fun startBt(): Boolean {
        stopBt()
        val host = BtHost(this)
        val ok = host.start()
        btHost = if (ok) host else null
        return ok
    }

    fun stopBt() {
        btHost?.stop()
        btHost = null
    }

    // ------------------------------------------------------------------
    // Protocol router (shared by HTTP + Bluetooth)
    // ------------------------------------------------------------------

    private fun httpRoute(req: HttpReq): HttpResp {
        val op = when {
            req.method == "GET" && req.path == "/api/ping" -> "ping"
            req.method == "GET" && req.path == "/api/lobby" -> "lobby"
            req.method == "GET" && req.path == "/api/state" -> "state"
            req.method == "POST" && req.path == "/api/join" -> "join"
            req.method == "POST" && req.path == "/api/leave" -> "leave"
            req.method == "POST" && req.path == "/api/start" -> "start"
            req.method == "POST" && req.path == "/api/roll" -> "roll"
            req.method == "POST" && req.path == "/api/move" -> "move"
            req.method == "POST" && req.path == "/api/status" -> "status"
            else -> return HttpResp.error(404, "no route")
        }
        val args = JSONObject().apply {
            req.query.forEach { (k, v) -> putOpt(k, v) }
            if (req.body.isNotEmpty()) {
                val body = req.json()
                body.keys().forEach { k -> put(k, body.get(k)) }
            }
        }
        val timeout = if (op == "lobby" || op == "state") 20000L else 30000L
        val resp = routeJson(op, args, timeout)
        return HttpResp.json(resp)
    }

    /** JSON op protocol: {"op": "...", ...} — used verbatim over Bluetooth. */
    fun routeJson(op: String, args: JSONObject, timeoutMs: Long = 30000L): JSONObject {
        return try {
            when (op) {
                "ping" -> JSONObject().put("ok", true).put("game", "lusystem").put("proto", 1)
                    .put("name", seats[0]?.name ?: "host").put("started", started)

                "join" -> {
                    if (started) JSONObject().put("ok", false).put("error", "match already started")
                    else synchronized(lock) {
                        val seat = seats.indexOfFirst { it == null }
                        if (seat < 0) JSONObject().put("ok", false).put("error", "lobby full")
                        else {
                            val name = args.optString("name", "Player").take(20)
                            val dev = args.optString("deviceId", "unknown")
                            seats[seat] = PlayerSpec(seat, PlayerKind.REMOTE, name)
                            playerStatus[seat] = "lobby"
                            conns[seat] = Conn(dev, System.currentTimeMillis())
                            bumpLobby()
                            JSONObject().put("ok", true).put("playerId", seat)
                                .put("color", seat).put("seats", seatsJson())
                        }
                    }
                }

                "leave" -> {
                    val seat = args.optInt("playerId", -1)
                    synchronized(lock) {
                        val spec = seats.getOrNull(seat)
                        if (spec?.kind == PlayerKind.REMOTE && !started) {
                            seats[seat] = null; playerStatus.remove(seat); conns.remove(seat)
                            bumpLobby()
                        } else if (spec?.kind == PlayerKind.REMOTE) {
                            playerStatus[seat] = "left"
                        }
                    }
                    JSONObject().put("ok", true)
                }

                "lobby" -> {
                    val since = args.optLong("rev", 0)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    synchronized(lock) {
                        while (lobbyRev <= since && !started) {
                            val left = deadline - System.currentTimeMillis()
                            if (left <= 0) break
                            lock.wait(left)
                        }
                        JSONObject().put("ok", true).put("rev", lobbyRev)
                            .put("seats", seatsJson()).put("started", started)
                            .put("rules", rules.toJson())
                    }
                }

                "start" -> {
                    val seat = args.optInt("playerId", -1)
                    if (seat != 0) JSONObject().put("ok", false).put("error", "only host can start")
                    else if (started) JSONObject().put("ok", false).put("error", "already started")
                    else if (activeSeatCount() < 2) JSONObject().put("ok", false).put("error", "need at least 2 players")
                    else {
                        startMatch()
                        JSONObject().put("ok", true)
                    }
                }

                "state" -> {
                    val seat = args.optInt("playerId", -1)
                    val since = args.optLong("sinceSeq", 0)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    synchronized(lock) {
                        var eng = engine
                        while (!started || eng == null || eng.seq <= since) {
                            val left = deadline - System.currentTimeMillis()
                            if (left <= 0) break
                            lock.wait(left.coerceAtMost(1000))
                            eng = engine
                            if (started && eng != null && eng.seq > since) break
                            if (started && eng != null && eng.gameOver) break
                        }
                        if (!started || eng == null) JSONObject().put("ok", true).put("started", false)
                        else eng.snapshotJson(since).put("ok", true).put("started", true)
                            .put("gameOver", eng.gameOver)
                            .put("playerId", seat)
                    }
                }

                "roll" -> {
                    val seat = args.optInt("playerId", -1)
                    conns[seat]?.lastSeen = System.currentTimeMillis()
                    val ok = driver?.remoteRoll(seat) ?: false
                    if (ok) JSONObject().put("ok", true)
                    else JSONObject().put("ok", false).put("error", "not your turn")
                }

                "move" -> {
                    val seat = args.optInt("playerId", -1)
                    conns[seat]?.lastSeen = System.currentTimeMillis()
                    val ok = driver?.remoteMove(seat, args.optInt("token", -1)) ?: false
                    if (ok) JSONObject().put("ok", true)
                    else JSONObject().put("ok", false).put("error", "illegal move")
                }

                "status" -> {
                    val seat = args.optInt("playerId", -1)
                    val status = args.optString("status", "idle")
                    conns[seat]?.lastSeen = System.currentTimeMillis()
                    playerStatus[seat] = status
                    main.post { ui.onPlayerStatus(seat, status) }
                    JSONObject().put("ok", true)
                }

                else -> JSONObject().put("ok", false).put("error", "unknown op $op")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "error")
        }
    }

    private fun seatsJson(): JSONArray {
        val arr = JSONArray()
        synchronized(lock) {
            seats.filterNotNull().forEach { arr.put(it.toJson().put("status", playerStatus[it.seat] ?: "lobby")) }
        }
        return arr
    }

    // ------------------------------------------------------------------
    // Match lifecycle
    // ------------------------------------------------------------------

    fun startMatch(): Boolean {
        if (started) return false
        val specs: List<PlayerSpec>
        synchronized(lock) {
            specs = seats.filterNotNull().sortedBy { it.seat }
            if (specs.size < 2) return false
            started = true
            lobbyRev++
            lock.notifyAll()
        }
        val eng = Engine(specs, rules, SecureRandom().nextLong())
        eng.matchStartEvent()
        engine = eng
        val drv = MatchDriver(eng, object : MatchDriver.Ui {
            override fun onEvents(events: List<GEvent>) {
                synchronized(lock) { lock.notifyAll() }
                ui.onEvents(events)
            }
            override fun onNeedRoll(seat: Int) = ui.onNeedRoll(seat)
            override fun onNeedMove(seat: Int, legal: List<LegalMove>) = ui.onNeedMove(seat, legal)
            override fun onMatchOver(placements: List<Int>) = ui.onMatchOver(placements)
        })
        driver = drv
        specs.forEach { if (it.kind != PlayerKind.LOCAL) playerStatus[it.seat] = "playing" }
        playerStatus[0] = "playing"
        main.post {
            ui.onMatchStarted(specs, rules)
            ui.onLobbyChanged(specs, HashMap(playerStatus))
        }
        drv.start()
        return true
    }

    fun hostRoll() = driver?.hostRoll()
    fun hostMove(token: Int) = driver?.hostMove(token) ?: false
    fun promptNow() = driver?.promptNow()

    fun shutdown() {
        driver?.shutdown()
        stopHttp()
        stopBt()
        synchronized(lock) { lock.notifyAll() }
    }

    fun hostIp(): String? = localIpAddress()
}

/** Process-wide host hub + foreground service control. */
object HostHub {
    @Volatile var session: HostSession? = null

    fun begin(context: Context, session: HostSession) {
        this.session = session
        try {
            val i = Intent(context, HostService::class.java)
            android.os.Build.VERSION.SDK_INT >= 26
            if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(i)
            else context.startService(i)
        } catch (_: Exception) {}
    }

    fun end(context: Context) {
        session?.shutdown()
        session = null
        try { context.stopService(Intent(context, HostService::class.java)) } catch (_: Exception) {}
    }
}

class HostService : android.app.Service() {
    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val chId = "lusystem_host"
        val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(chId, "Hosting", android.app.NotificationManager.IMPORTANCE_LOW)
            )
        }
        val text = "Hosting a LuSystem match — players can join"
        val n: android.app.Notification =
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val pi = android.app.PendingIntent.getActivity(
                    this, 0, packageManager.getLaunchIntentForPackage(packageName),
                    android.app.PendingIntent.FLAG_IMMUTABLE
                )
                android.app.Notification.Builder(this, chId)
                    .setContentTitle("LuSystem")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setContentIntent(pi)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(this)
                    .setContentTitle("LuSystem").setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_menu_manage).build()
            }
        startForeground(1001, n)
        return START_STICKY
    }
}

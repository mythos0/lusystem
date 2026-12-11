package com.lusystem.game.net

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Always-on LuServer link (foreground service).
 *
 * Keeps the ServerLink event loop (the Cloudflare-tunnel long-poll connection to the
 * owner's Windows server) alive 24/7, even when the app is in the background:
 *  - starts with the app (and after reboot via BootReceiver) when enabled
n *  - watchdog: detects dead links and forces instant re-discovery + handshake
 *  - reacts to network changes (wifi/cellular transitions) with immediate restart
 *  - persistent status notification so Android never kills it silently
 *
 * This is what lets the server push gifts & notifications to the phone at any time.
 */
class LinkService : Service() {

    companion object {
        const val CHANNEL_ID = "lusystem_link"
        const val NOTIF_ID = 1001
        const val PREFS = "lusystem"

        @Volatile var isRunning = false
            private set

        fun setEnabled(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("stayConnected", on).apply()
            val intent = Intent(ctx, LinkService::class.java)
            if (on) ContextCompat.startForegroundService(ctx, intent)
            else ctx.stopService(intent)
        }

        fun startIfEnabled(ctx: Context) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean("stayConnected", true)) return
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, LinkService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private var watchdog: Thread? = null
    private var connMgr: ConnectivityManager? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startForegroundWithState("connecting to LuSystem server…")

        // Drive the ServerLink loop even in background
        ServerLink.alwaysOn = true
        ServerLink.onAppForeground()

        // Immediate restart when the network comes back (airplane mode, wifi hop)
        try {
            connMgr = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    ServerLink.kick()
                }
            }
            netCallback = cb
            connMgr?.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
        } catch (_: Exception) {
        }

        // Watchdog: every 20 s make sure the link is alive; kick if not
        watchdog = Thread({
            var lastKick = 0L
            while (isRunning) {
                try {
                    Thread.sleep(20000)
                    val s = ServerLink.state.value
                    val dead = s is ServerLink.State.Disconnected || s is ServerLink.State.Error
                    if (dead && System.currentTimeMillis() - lastKick > 30000) {
                        lastKick = System.currentTimeMillis()
                        ServerLink.kick()
                    }
                    updateNotification(when (s) {
                        is ServerLink.State.Online -> "LuServer online — " + s.url.removePrefix("https://")
                        is ServerLink.State.Error -> "LuServer offline (${s.msg.take(40)}) — retrying"
                        ServerLink.State.Discovering -> "finding LuSystem server…"
                        else -> "LuServer offline — retrying"
                    })
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Exception) {
                }
            }
        }, "link-watchdog").apply { isDaemon = true }.also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // START_STICKY: if the system kills us, restart the link automatically
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        watchdog?.interrupt()
        try { netCallback?.let { connMgr?.unregisterNetworkCallback(it) } } catch (_: Exception) {}
        ServerLink.alwaysOn = false
        ServerLink.onAppBackground()
        super.onDestroy()
        // Self-restart if killed while user wants the connection (best effort)
        if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("stayConnected", true)) {
            try { ContextCompat.startForegroundService(applicationContext, Intent(applicationContext, LinkService::class.java)) } catch (_: Exception) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithState(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Server link (always-on)", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pi = PendingIntent.getActivity(this, 3, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("LuSystem — server link")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            val pi = PendingIntent.getActivity(this, 3, launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("LuSystem — server link")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .build()
            nm.notify(NOTIF_ID, notif)
        } catch (_: Exception) {}
    }
}

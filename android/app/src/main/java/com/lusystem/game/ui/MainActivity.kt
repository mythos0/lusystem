package com.lusystem.game.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lusystem.game.coins.LusyWallet
import com.lusystem.game.data.HistoryStore
import com.lusystem.game.net.NotifyCenter
import com.lusystem.game.net.ServerLink
import com.lusystem.game.util.Sounds
import com.lusystem.game.util.Updater

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var serverChip: TextView
    private lateinit var notifBadge: TextView
    private lateinit var walletText: TextView
    private var updatePrompted = false
    private val statusUpdater = object : Runnable {
        override fun run() {
            serverChip.text = when (val s = ServerLink.state.value) {
                is ServerLink.State.Online -> "SERVER ONLINE"
                is ServerLink.State.Error -> "SERVER: ${s.msg.take(28)}"
                ServerLink.State.Discovering -> "finding server..."
                else -> "server offline"
            }
            notifBadge.text = "${NotifyCenter.items.value.size}"
            notifBadge.visibility = if (NotifyCenter.items.value.isEmpty()) View.GONE else View.VISIBLE
            main.postDelayed(this, 4000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5)
        }
    }

    override fun onResume() {
        super.onResume()
        NotifyCenter.overlayListener = { n -> runOnUiThread { showNotificationCard(n.title, n.body, n.bitmap) } }
        NotifyCenter.bannerListener = { m -> runOnUiThread { toastBanner(m) } }
        main.post(statusUpdater)
        refreshWallet()
        checkForUpdates()
    }

    override fun onPause() {
        main.removeCallbacks(statusUpdater)
        super.onPause()
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.rgb(16, 18, 26))

        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 70, 40, 50)
        }

        col.addView(TextView(this).apply {
            text = "LuSystem"
            setTextColor(Color.WHITE)
            textSize = 40f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "the best Ludo"
            setTextColor(Color.rgb(255, 215, 64))
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 26)
        })

        fun menuBtn(label: String, sub: String, onClick: () -> Unit): Button = Button(this).apply {
            text = label
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { onClick() }
            setPadding(20, 22, 20, 22)
        }

        col.addView(menuBtn("Play vs AI", "smart opponents, 3 levels") { go("ai") })
        col.addView(menuBtn("Pass & Play", "2-4 players, one phone") { go("pass") })
        col.addView(menuBtn("Host Match", "WiFi • hotspot • Bluetooth • tunnel") { go("host") })
        col.addView(menuBtn("Join Match", "connect to a friend's game") { go("join") })
        col.addView(menuBtn("Premium Shop", "boards, tokens, dice & effects") {
            startActivity(Intent(this, PremiumActivity::class.java))
        })
        col.addView(menuBtn("Settings", "") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })

        serverChip = TextView(this).apply {
            setTextColor(Color.rgb(120, 220, 160))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 26, 0, 0)
        }
        col.addView(serverChip)

        // wallet + stats line
        walletText = TextView(this).apply {
            setTextColor(Color.rgb(255, 215, 64))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        col.addView(walletText)

        scroll.addView(col)
        root.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        notifBadge = TextView(this).apply {
            text = "0"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(228, 58, 62))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val blp = FrameLayout.LayoutParams(78, 78, Gravity.TOP or Gravity.END)
        blp.topMargin = 24; blp.marginEnd = 24
        root.addView(notifBadge, blp)

        setContentView(root)
    }

    private fun go(mode: String) {
        startActivity(Intent(this, LobbyActivity::class.java).putExtra("mode", mode))
    }

    private fun refreshWallet() {
        val b = LusyWallet.balance.value
        val g = HistoryStore.totalGames()
        val w = HistoryStore.wins()
        walletText.text = if (g > 0) "LUSY $b  \u2022  $g games  \u2022  $w wins" else "LUSY $b"
    }

    private fun checkForUpdates() {
        if (updatePrompted) return
        updatePrompted = true
        Thread({
            val rel = Updater.check()
            if (rel != null) {
                runOnUiThread { Updater.promptAndInstall(this, rel) }
            }
        }, "update-check").start()
    }

    private fun showNotificationCard(title: String, body: String, bitmap: android.graphics.Bitmap?) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(245, 28, 30, 44))
            setPadding(24, 20, 24, 20)
        }
        card.addView(TextView(this).apply {
            text = title; setTextColor(Color.WHITE); textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = body; setTextColor(Color.rgb(200, 205, 220)); textSize = 14f
        })
        if (bitmap != null) {
            card.addView(ImageView(this).apply {
                setImageBitmap(bitmap); adjustViewBounds = true; setPadding(0, 12, 0, 0)
            })
        }
        val root = findViewById<FrameLayout>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        lp.topMargin = 60; lp.marginStart = 30; lp.marginEnd = 30
        card.setOnClickListener { (root as? android.view.ViewGroup)?.removeView(card) }
        root.addView(card, lp)
        Sounds.play("notify")
        main.postDelayed({ (root as? android.view.ViewGroup)?.removeView(card) }, 7000)
    }

    private fun toastBanner(msg: String) {
        val t = TextView(this).apply {
            text = msg
            setTextColor(Color.rgb(16, 18, 26))
            setBackgroundColor(Color.rgb(255, 215, 64))
            gravity = Gravity.CENTER
            setPadding(20, 16, 20, 16)
        }
        val root = findViewById<FrameLayout>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = 140
        root.addView(t, lp)
        main.postDelayed({ (root as? android.view.ViewGroup)?.removeView(t) }, 3000)
    }
}

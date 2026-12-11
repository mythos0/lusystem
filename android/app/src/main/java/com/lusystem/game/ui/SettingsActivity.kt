package com.lusystem.game.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.lusystem.game.net.ServerLink
import com.lusystem.game.util.Sounds

class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(34, 50, 34, 40)
        }

        fun header(s: String) = TextView(this).apply {
            text = s; setTextColor(Color.WHITE); textSize = 22f
            setTypeface(typeface, Typeface.BOLD); setPadding(0, 24, 0, 12)
        }
        fun body(s: String) = TextView(this).apply {
            text = s; setTextColor(Color.rgb(170, 176, 196)); textSize = 13f
            setPadding(0, 4, 0, 10)
        }

        root.addView(header("Settings"))

        root.addView(body("Player name (shown in matches and on the server dashboard)"))
        val nameEdit = EditText(this).apply {
            setText(ServerLink.playerName)
            setTextColor(Color.WHITE)
        }
        root.addView(nameEdit)

        root.addView(body("Sound effects"))
        val soundSwitch = Switch(this).apply {
            text = "Game sounds"
            setTextColor(Color.WHITE)
            isChecked = Sounds.enabled
            setOnCheckedChangeListener { _, checked ->
                Sounds.enabled = checked
                getSharedPreferences("lusystem", MODE_PRIVATE).edit().putBoolean("sound", checked).apply()
            }
        }
        root.addView(soundSwitch)

        root.addView(header("LuSystem Server"))
        root.addView(body(
            "Premium items, gifts and notifications come from the owner's LuSystem Windows server, " +
                "reached through a Cloudflare tunnel. The current link is auto-discovered from this " +
                "repository's server/tunnel.json and cryptographically verified (LXA-1)."
        ))
        val serverInfo = TextView(this).apply {
            setTextColor(Color.rgb(120, 220, 160)); textSize = 13f
            text = when (val s = ServerLink.state.value) {
                is ServerLink.State.Online -> "Online: ${s.url}"
                is ServerLink.State.Error -> "Offline (${s.msg})"
                ServerLink.State.Discovering -> "Discovering server link..."
                else -> "Offline"
            }
        }
        root.addView(serverInfo)
        root.addView(Button(this).apply {
            text = "Re-check server link"
            setOnClickListener {
                Thread {
                    ServerLink.discover()
                    runOnUiThread {
                        serverInfo.text = when (val s = ServerLink.state.value) {
                            is ServerLink.State.Online -> "Online: ${s.url}"
                            is ServerLink.State.Error -> "Offline (${s.msg})"
                            ServerLink.State.Discovering -> "Discovering server link..."
                            else -> "Offline"
                        }
                    }
                }.start()
            }
        })
        root.addView(body("Device id: ${ServerLink.deviceId}"))

        root.addView(header("About & permissions"))
        root.addView(body(
            "LuSystem is a local-multiplayer Ludo game.\n\n" +
                "Permissions used:\n" +
                "• Internet / network state — WiFi & tunnel multiplayer, premium server\n" +
                "• WiFi state & nearby devices — hotspot hosting and host discovery\n" +
                "• Location — required by Android for Bluetooth scanning (Android < 12)\n" +
                "• Bluetooth connect/scan — Bluetooth multiplayer\n" +
                "• Notifications — server announcements with images, gift alerts\n" +
                "• Foreground service — keeps a hosted match alive with the screen off\n\n" +
                "No data leaves your device except: player name, device model, and match status " +
                "(online/offline, in-lobby/playing), which the owner's server uses to show active players " +
                "and deliver premium content you requested."
        ))

        root.addView(Button(this).apply {
            text = "Save name"
            setOnClickListener {
                ServerLink.playerName = nameEdit.text.toString().trim().ifEmpty { "Player" }
                android.widget.Toast.makeText(this@SettingsActivity, "Saved", android.widget.Toast.LENGTH_SHORT).show()
            }
        })

        scroll.addView(root)
        setContentView(scroll)
    }
}

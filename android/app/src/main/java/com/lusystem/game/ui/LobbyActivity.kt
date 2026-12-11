package com.lusystem.game.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.lusystem.game.auth.Lxa
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RuleOptions
import com.lusystem.game.net.Bt
import com.lusystem.game.net.BtClient
import com.lusystem.game.net.BtGuestTransport
import com.lusystem.game.net.CloudflaredTunnel
import com.lusystem.game.net.GuestSession
import com.lusystem.game.net.HostHub
import com.lusystem.game.net.HostSession
import com.lusystem.game.net.HttpGuestTransport
import com.lusystem.game.net.ServerLink
import com.lusystem.game.net.localIpAddress
import kotlin.concurrent.thread

/**
 * Lobby for every mode:
 *  - "pass" / "ai": local seats only
 *  - "host": HostSession with WiFi / hotspot / Bluetooth / Cloudflare-tunnel sharing
 *  - "join": connect to a host by LAN address, Bluetooth device, or tunnel URL
 */
class LobbyActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())

    private var mode = "host"
    private var session: HostSession? = null
    private var guest: GuestSession? = null
    private var tunnel: CloudflaredTunnel? = null
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    private lateinit var seatsBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var shareBox: LinearLayout
    private lateinit var joinBox: LinearLayout
    private lateinit var nameEdit: EditText
    private lateinit var addressEdit: EditText
    private lateinit var btList: LinearLayout
    private lateinit var startBtn: Button
    private var rules = RuleOptions()
    private var lobbyRevSeen = 0L

    private val seatColors = intArrayOf(Color.rgb(228, 58, 62), Color.rgb(46, 160, 78), Color.rgb(240, 180, 41), Color.rgb(42, 108, 210))
    private val seatNames = arrayOf("Red", "Green", "Yellow", "Blue")

    private val btDeviceAdapter = HashMap<String, BluetoothDevice>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra("mode") ?: "host"
        buildUi()
        requestNeededPermissions()

        if (mode == "host" || mode == "pass" || mode == "ai") setupHostSide()
        else setupJoinSide()
    }

    // ------------------------------------------------------------------
    // UI
    // ------------------------------------------------------------------

    private fun buildUi() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 48)
        }
        scroll.addView(root)

        fun title(s: String): TextView = TextView(this).apply {
            text = s; setTextColor(Color.WHITE); textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 12, 0, 12)
        }
        fun body(s: String): TextView = TextView(this).apply {
            text = s; setTextColor(Color.rgb(170, 176, 196)); textSize = 13f
        }

        root.addView(title(
            when (mode) {
                "pass" -> "Pass & Play"
                "ai" -> "Play vs AI"
                "host" -> "Host a match"
                else -> "Join a match"
            }
        ))

        // ---- host sharing options ----
        shareBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (mode == "host") {
            shareBox.addView(body("Let friends join — enable any of these:"))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun chip(label: String, onClick: () -> Unit): Button = Button(this).apply {
                text = label; textSize = 12f
                setOnClickListener { onClick() }
            }
            row.addView(chip("WiFi") { startWifiHosting() }, lpRow())
            row.addView(chip("Hotspot") { startHotspot() }, lpRow())
            row.addView(chip("Bluetooth") { startBtHosting() }, lpRow())
            row.addView(chip("Tunnel") { startTunnelHosting() }, lpRow())
            shareBox.addView(row)
            shareBox.addView(TextView(this).apply {
                setTextColor(Color.rgb(120, 220, 160)); textSize = 14f; setPadding(0, 10, 0, 0)
                id = View.generateViewId()
                tag = "share_info"
                text = ""
            })
        }
        root.addView(shareBox)

        // ---- join inputs ----
        joinBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (mode == "join") {
            joinBox.addView(body("Your name"))
            nameEdit = EditText(this).apply {
                setText(ServerLink.playerName); setTextColor(Color.WHITE)
                setHintTextColor(Color.rgb(120, 126, 150)); hint = "Player name"
            }
            joinBox.addView(nameEdit)
            joinBox.addView(body("Host address (IP:port for WiFi/hotspot, or https://...trycloudflare.com for tunnel)"))
            addressEdit = EditText(this).apply {
                setTextColor(Color.WHITE); setHintTextColor(Color.rgb(120, 126, 150))
                hint = "192.168.1.20:4761  or  https://ab-cd.trycloudflare.com"
                inputType = InputType.TYPE_CLASS_TEXT
            }
            joinBox.addView(addressEdit)
            val joinBtn = Button(this).apply {
                text = "Connect"
                setOnClickListener { connectNetwork() }
            }
            joinBox.addView(joinBtn)
            val scanBtn = Button(this).apply {
                text = "Scan Bluetooth hosts"
                setOnClickListener { scanBt() }
            }
            joinBox.addView(scanBtn)
            joinBox.addView(body("Paired / nearby devices:"))
            btList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            joinBox.addView(btList)
        }
        root.addView(joinBox)

        // ---- seats ----
        root.addView(title("Players"))
        seatsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(seatsBox)

        if (mode != "join") {
            val addRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            addRow.addView(Button(this).apply {
                text = "+ Pass&play seat"; textSize = 12f
                setOnClickListener { addPassSeat() }
            }, lpRow())
            addRow.addView(Button(this).apply {
                text = "+ AI player"; textSize = 12f
                setOnClickListener { addAiSeat() }
            }, lpRow())
            root.addView(addRow)

            val rulesBtn = Button(this).apply {
                text = "Rules..."
                setOnClickListener { rulesDialog() }
            }
            root.addView(rulesBtn)
        }

        startBtn = Button(this).apply {
            text = if (mode == "join") "Waiting for host..." else "Start match"
            textSize = 17f
            setOnClickListener {
                if (mode != "join") startMatch()
            }
        }
        if (mode != "join") startBtn.isEnabled = false
        root.addView(startBtn)

        statusText = body("")
        root.addView(statusText)

        setContentView(scroll)
    }

    private fun lpRow(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 4, 4, 4)
        }
    }

    // ------------------------------------------------------------------
    // Host side
    // ------------------------------------------------------------------

    private fun setupHostSide() {
        val name = ServerLink.playerName
        val s = HostSession(name, rules, object : HostSession.HostUi {
            override fun onLobbyChanged(seats: List<PlayerSpec>, statuses: Map<Int, String>) =
                runOnUiThread { renderSeats(seats, statuses) }
            override fun onEvents(events: List<com.lusystem.game.game.GEvent>) {}
            override fun onMatchStarted(specs: List<PlayerSpec>, rules: RuleOptions) {
                runOnUiThread {
                    ServerLink.sendStatus("playing", force = true)
                    startActivity(Intent(this@LobbyActivity, GameActivity::class.java)
                        .putExtra("mode", GameActivity.MODE_HOST))
                }
            }
            override fun onNeedRoll(seat: Int) {}
            override fun onNeedMove(seat: Int, legal: List<com.lusystem.game.game.LegalMove>) {}
            override fun onMatchOver(placements: List<Int>) {}
            override fun onPlayerStatus(seat: Int, status: String) {}
        })
        session = s
        HostHub.begin(this, s)
        if (mode == "pass") {
            s.addLocalSeat("Player 2")
        } else if (mode == "ai") {
            s.addAiSeat("AI Nova", 2)
        }
        renderSeats(s.seats.filterNotNull(), HashMap(s.playerStatus))
    }

    private fun startWifiHosting() {
        val s = session ?: return
        thread(isDaemon = true) {
            val port = try { s.startHttp(4761) } catch (e: Exception) { -1 }
            runOnUiThread {
                if (port > 0) {
                    val ip = s.hostIp() ?: "?"
                    setShareInfo("WiFi: friends on this network join at  http://$ip:$port\nBluetooth and hotspot also available.")
                    toast("Hosting on http://$ip:$port")
                } else toast("Could not start WiFi hosting")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startHotspot() {
        val s = session ?: return
        if (reservation != null) { toast("Hotspot already on"); return }
        if (s.httpServer == null) startWifiHosting()
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation?) {
                    reservation = r
                    var ssid = "?"; var key = "?"
                    try {
                        if (Build.VERSION.SDK_INT >= 30 && r?.softApConfiguration != null) {
                            ssid = r.softApConfiguration.ssid ?: "?"
                            key = r.softApConfiguration.passphrase ?: "?"
                        } else if (r?.wifiConfiguration != null) {
                            ssid = r.wifiConfiguration?.ssid ?: "?"
                            key = r.wifiConfiguration?.preSharedKey ?: "?"
                        }
                    } catch (e: Exception) {}
                    runOnUiThread {
                        setShareInfo("Hotspot ON: \"$ssid\"  password: $key\nFriends: connect to this WiFi, then join http://${session?.hostIp() ?: "?"}:4761")
                    }
                }
                override fun onFailed(reason: Int) {
                    runOnUiThread {
                        setShareInfo("Hotspot failed ($reason). Enable hotspot manually in phone Settings, then use WiFi hosting with your hotspot IP.")
                    }
                }
                override fun onStopped() {
                    reservation = null
                    runOnUiThread { setShareInfo("Hotspot stopped") }
                }
            }, null)
        } catch (e: Exception) {
            setShareInfo("Hotspot not available here — enable it manually in phone Settings.")
        }
    }

    private fun startBtHosting() {
        val s = session ?: return
        requestNeededPermissions()
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            toast("Enable Bluetooth first"); return
        }
        if (s.httpServer == null) startWifiHosting()
        val ok = s.startBt()
        if (ok) {
            setShareInfo("Bluetooth hosting ON — make this phone discoverable, friends tap \"Scan Bluetooth hosts\".")
            try {
                val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                startActivity(i)
            } catch (e: SecurityException) {
                toast("Grant Bluetooth permission to be discoverable")
            }
        } else toast("Bluetooth hosting failed")
    }

    private fun startTunnelHosting() {
        val s = session ?: return
        if (s.httpServer == null) {
            toast("Start WiFi hosting first"); return
        }
        if (tunnel == null) {
            tunnel = CloudflaredTunnel(this).also {
                it.urlListeners.add { url -> runOnUiThread { setShareInfo("Tunnel share: $url\nFriends anywhere can join with this link.") } }
            }
        }
        if (tunnel?.available() != true) {
            setShareInfo("cloudflared binary missing on this device (arm64 only)")
            return
        }
        tunnel?.start(4761)
        setShareInfo("Starting Cloudflare tunnel...")
    }

    private fun setShareInfo(s: String) {
        val v = shareBox.findViewWithTag<TextView>("share_info")
        v?.text = s
    }

    private fun addPassSeat() {
        val s = session ?: return
        val n = s.seats.count { it?.kind == PlayerKind.LOCAL } + 1
        val seat = s.addLocalSeat("Player $n") ?: run { toast("Lobby full"); return }
        renderSeats(s.seats.filterNotNull(), HashMap(s.playerStatus))
    }

    private fun addAiSeat() {
        val s = session ?: return
        val levels = arrayOf("Easy", "Normal", "Hard")
        AlertDialog.Builder(this)
            .setTitle("AI difficulty")
            .setSingleChoiceItems(levels, 1) { d, which ->
                d.dismiss()
                val level = which
                val names = arrayOf("AI Pixel", "AI Nova", "AI Quantum")
                s.addAiSeat(names[level], level)
                renderSeats(s.seats.filterNotNull(), HashMap(s.playerStatus))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun rulesDialog() {
        val opts = arrayOf(
            "Enter board also on 1 (not just 6)", "Three 6s skip the turn",
            "Stack of 2 blocks captures", "Extra roll on capture",
            "Extra roll on finishing a token", "Keep playing after winner"
        )
        val vals = booleanArrayOf(
            rules.enterOnOne, rules.tripleSixSkips, rules.stackSafe,
            rules.extraOnCapture, rules.extraOnHome, rules.continueAfterWin
        )
        AlertDialog.Builder(this)
            .setTitle("Match rules")
            .setMultiChoiceItems(opts, vals) { _, which, checked -> vals[which] = checked }
            .setPositiveButton("Save") { d, _ ->
                rules = RuleOptions(vals[0], vals[1], vals[2], vals[3], vals[4], vals[5])
                session?.rules = rules
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startMatch() {
        val s = session ?: return
        if (s.activeSeatCount() < 2) { toast("Need at least 2 players"); return }
        val ok = s.startMatch()
        if (!ok) toast("Could not start (need 2+ players)")
    }

    private fun renderSeats(seats: List<PlayerSpec>, statuses: Map<Int, String>) {
        seatsBox.removeAllViews()
        for (p in 0 until 4) {
            val spec = seats.firstOrNull { it.seat == p }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14, 14, 14, 14)
            }
            val dot = View(this).apply {
                setBackgroundColor(if (spec != null) seatColors[p] else Color.rgb(70, 74, 96))
            }
            row.addView(dot, LinearLayout.LayoutParams(46, 46))
            val tv = TextView(this).apply {
                setPadding(20, 0, 0, 0)
                setTextColor(if (spec != null) Color.WHITE else Color.rgb(110, 116, 140))
                textSize = 16f
                text = when {
                    spec == null -> "${seatNames[p]} — empty"
                    spec.kind == PlayerKind.AI -> "${seatNames[p]}: ${spec.name} (AI ${if (spec.aiLevel == 0) "easy" else if (spec.aiLevel == 1) "normal" else "hard"})"
                    spec.kind == PlayerKind.REMOTE -> "${seatNames[p]}: ${spec.name} (joined${if (statuses[p] == "lobby") "" else ", " + statuses[p]})"
                    else -> "${seatNames[p]}: ${spec.name} (this device)"
                }
            }
            row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (spec != null && spec.kind != PlayerKind.LOCAL && spec.seat != 0) {
                row.addView(Button(this).apply {
                    text = "✕"; textSize = 12f
                    setOnClickListener { session?.removeSeat(p); }
                })
            }
            seatsBox.addView(row)
        }
        val s = session
        startBtn.isEnabled = mode != "join" && s != null && s.activeSeatCount() >= 2
    }

    // ------------------------------------------------------------------
    // Join side
    // ------------------------------------------------------------------

    private fun setupJoinSide() {
        renderSeats(emptyList(), emptyMap())
        statusText.text = "Enter the host address (host shows it in their lobby), or scan Bluetooth."
    }

    private fun connectNetwork(address: String? = null) {
        var addr = address ?: addressEdit.text.toString().trim()
        if (addr.isEmpty()) { toast("Enter host address"); return }
        if (!addr.startsWith("http")) addr = "http://$addr"
        val name = nameEdit.text.toString().trim().ifEmpty { "Player" }
        ServerLink.playerName = name
        startBtn.isEnabled = false
        statusText.text = "Connecting to $addr ..."
        thread(isDaemon = true) {
            try {
                val transport = HttpGuestTransport(addr)
                val g = GuestSession(transport)
                val ping = g.ping()
                if (!ping.optBoolean("ok")) throw Exception("not a LuSystem host")
                val join = g.join(name, ServerLink.deviceId)
                if (!join.optBoolean("ok")) throw Exception(join.optString("error", "join failed"))
                runOnUiThread { statusText.text = "Joined as ${seatNames[join.getInt("playerId")]} — waiting for host to start..." }
                MatchSetup.guestSession = g
                // lobby poll until started
                while (true) {
                    val resp = g.lobbyPoll(lobbyRevSeen)
                    lobbyRevSeen = resp.optLong("rev", lobbyRevSeen)
                    val seats = ArrayList<PlayerSpec>()
                    val arr = resp.optJSONArray("seats")
                    if (arr != null) for (i in 0 until arr.length()) seats.add(PlayerSpec.fromJson(arr.getJSONObject(i)))
                    runOnUiThread { renderSeats(seats, emptyMap()) }
                    if (resp.optBoolean("started")) break
                }
                runOnUiThread {
                    ServerLink.sendStatus("playing", force = true)
                    startActivity(Intent(this@LobbyActivity, GameActivity::class.java)
                        .putExtra("mode", GameActivity.MODE_GUEST))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusText.text = "Connection failed: ${e.message}"
                    startBtn.isEnabled = false
                }
            }
        }
    }

    private fun scanBt() {
        requestNeededPermissions()
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) { toast("Enable Bluetooth first"); return }
        btList.removeAllViews()
        btDeviceAdapter.clear()
        fun addDevice(d: BluetoothDevice) {
            try {
                val name = d.name ?: return
                if (btDeviceAdapter.containsKey(name)) return
                btDeviceAdapter[name] = d
                btList.addView(Button(this).apply {
                    text = name; textSize = 13f
                    setOnClickListener { connectBt(d) }
                })
            } catch (e: SecurityException) {}
        }
        try {
            adapter.bondedDevices.forEach { addDevice(it) }
        } catch (e: SecurityException) {
            toast("Grant Bluetooth permissions")
            return
        }
        toast("Scanning for nearby devices...")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val d = i?.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                addDevice(d)
            }
        }
        registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
        try {
            adapter.startDiscovery()
        } catch (e: SecurityException) {
            toast("Grant location/Bluetooth permission to scan")
        }
    }

    private fun connectBt(device: BluetoothDevice) {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val name = nameEdit.text.toString().trim().ifEmpty { "Player" }
        ServerLink.playerName = name
        statusText.text = "Connecting to ${device.name ?: "device"}..."
        thread(isDaemon = true) {
            try {
                val conn = BtClient.connect(adapter, device)
                val g = GuestSession(BtGuestTransport(conn))
                val join = g.join(name, ServerLink.deviceId)
                if (!join.optBoolean("ok")) throw Exception(join.optString("error", "join failed"))
                runOnUiThread { statusText.text = "Joined over Bluetooth as ${seatNames[join.getInt("playerId")]} — waiting for host..." }
                MatchSetup.guestSession = g
                while (true) {
                    val resp = g.lobbyPoll(lobbyRevSeen)
                    lobbyRevSeen = resp.optLong("rev", lobbyRevSeen)
                    val seats = ArrayList<PlayerSpec>()
                    val arr = resp.optJSONArray("seats")
                    if (arr != null) for (i in 0 until arr.length()) seats.add(PlayerSpec.fromJson(arr.getJSONObject(i)))
                    runOnUiThread { renderSeats(seats, emptyMap()) }
                    if (resp.optBoolean("started")) break
                }
                runOnUiThread {
                    ServerLink.sendStatus("playing", force = true)
                    startActivity(Intent(this@LobbyActivity, GameActivity::class.java)
                        .putExtra("mode", GameActivity.MODE_GUEST))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "Bluetooth connect failed: ${e.message}" }
            }
        }
    }

    // ------------------------------------------------------------------
    // Permissions
    // ------------------------------------------------------------------

    private fun requestNeededPermissions() {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) want.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (!granted(Manifest.permission.BLUETOOTH_SCAN)) want.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) want.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (!granted(Manifest.permission.NEARBY_WIFI_DEVICES)) want.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            if (!granted(Manifest.permission.POST_NOTIFICATIONS)) want.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (want.isNotEmpty()) ActivityCompat.requestPermissions(this, want.toTypedArray(), 7)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        reservation?.close()
        // host session lives in HostHub if match started; otherwise tear it down
        val s = session
        if (isFinishing && HostHub.session === s && s?.started != true) {
            HostHub.end(this)
        }
        super.onDestroy()
    }
}

package com.lusystem.game.net

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.ShadowEngine
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Bluetooth multiplayer: RFCOMM host + client with 4-byte length-prefixed
 * JSON frames. Same op protocol as the HTTP host (HostSession.routeJson).
 */
object Bt {
    const val NAME = "LuSystem"
    val SPP_UUID: UUID = UUID.fromString("8f1d3a20-6b4a-4c1e-9d2f-5a3b7e8c1a4d")

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun readFrame(input: BufferedInputStream): JSONObject? {
        val lenBytes = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = input.read(lenBytes, read, 4 - read)
            if (n < 0) return null
            read += n
        }
        val len = ((lenBytes[0].toInt() and 0xFF) shl 24) or ((lenBytes[1].toInt() and 0xFF) shl 16) or
            ((lenBytes[2].toInt() and 0xFF) shl 8) or (lenBytes[3].toInt() and 0xFF)
        if (len <= 0 || len > 4_000_000) return null
        val buf = ByteArray(len)
        read = 0
        while (read < len) {
            val n = input.read(buf, read, len - read)
            if (n < 0) return null
            read += n
        }
        return JSONObject(String(buf, Charsets.UTF_8))
    }

    fun writeFrame(out: BufferedOutputStream, json: JSONObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val len = body.size
        val head = byteArrayOf(
            ((len shr 24) and 0xFF).toByte(), ((len shr 16) and 0xFF).toByte(),
            ((len shr 8) and 0xFF).toByte(), (len and 0xFF).toByte()
        )
        synchronized(out) {
            out.write(head)
            out.write(body)
            out.flush()
        }
    }
}

/** Host side: accept loop, routes frames through the shared HostSession. */
class BtHost(private val session: HostSession) {
    private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        return try {
            val adapter = Bt.adapter(appContextRef ?: return false) ?: return false
            running = true
            serverSocket = adapter.listenUsingRfcommWithServiceRecord(Bt.NAME, Bt.SPP_UUID)
            thread(name = "bt-accept", isDaemon = true) {
                while (running) {
                    try {
                        val sock = serverSocket?.accept() ?: break
                        thread(name = "bt-client", isDaemon = true) { serve(sock) }
                    } catch (e: Exception) {
                        if (running) Thread.sleep(200)
                    }
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun serve(sock: BluetoothSocket) {
        try {
            val input = BufferedInputStream(sock.inputStream)
            val output = BufferedOutputStream(sock.outputStream)
            while (running) {
                val req = Bt.readFrame(input) ?: break
                val op = req.optString("op")
                val resp = session.routeJson(op, req, timeoutMs = 20000)
                resp.put("op", op)
                Bt.writeFrame(output, resp)
                if (op == "leave") break
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    companion object {
        @Volatile var appContextRef: android.content.Context? = null
    }
}

/** Client side connection to a Bluetooth host. */
class BtConn(private val sock: BluetoothSocket) {
    private val input = BufferedInputStream(sock.inputStream)
    private val output = BufferedOutputStream(sock.outputStream)
    private val sendLock = Object()

    fun request(op: String, args: JSONObject = JSONObject(), timeoutMs: Int = 30000): JSONObject {
        val req = JSONObject(args.toString()).put("op", op)
        synchronized(sendLock) {
            Bt.writeFrame(output, req)
            val resp = Bt.readFrame(input) ?: throw java.io.IOException("connection closed")
            return resp
        }
    }

    fun close() {
        try { sock.close() } catch (_: Exception) {}
    }
}

object BtClient {
    /** Connect to a host device. Pass the adapter so discovery can be cancelled first. */
    @SuppressLint("MissingPermission")
    fun connect(adapter: BluetoothAdapter?, device: BluetoothDevice, timeoutMs: Int = 10000): BtConn {
        val sock = device.createRfcommSocketToServiceRecord(Bt.SPP_UUID)
        try {
            try { adapter?.cancelDiscovery() } catch (_: SecurityException) {}
            sock.connect()
            return BtConn(sock)
        } catch (e: Exception) {
            try { sock.close() } catch (_: Exception) {}
            throw e
        }
    }
}

// ---------------------------------------------------------------------------
// Guest transports + session
// ---------------------------------------------------------------------------

interface GuestTransport {
    /** op protocol request; may block for long-polls. */
    fun request(op: String, args: JSONObject = JSONObject(), timeoutMs: Int = 30000): JSONObject
    fun close()
}

class HttpGuestTransport(private val baseUrl: String) : GuestTransport {
    private fun urlFor(op: String): String = baseUrl.trimEnd('/') + "/api/" + op

    override fun request(op: String, args: JSONObject, timeoutMs: Int): JSONObject {
        return if (op == "ping" || op == "lobby" || op == "state") {
            val qs = StringBuilder()
            args.keys().forEach { k -> if (qs.isNotEmpty()) qs.append('&'); qs.append(k).append('=').append(java.net.URLEncoder.encode(args.get(k).toString(), "UTF-8")) }
            Http.getJson(urlFor(op) + (if (qs.isNotEmpty()) "?" + qs else ""), timeoutMs = timeoutMs).json()
        } else {
            Http.postJson(urlFor(op), args, timeoutMs = timeoutMs).json()
        }
    }

    override fun close() {}
}

class BtGuestTransport(private val conn: BtConn) : GuestTransport {
    override fun request(op: String, args: JSONObject, timeoutMs: Int): JSONObject =
        conn.request(op, args, timeoutMs)

    override fun close() = conn.close()
}

/** Guest-side client for a hosted match (WiFi / hotspot / tunnel / Bluetooth). */
class GuestSession(private val transport: GuestTransport) {
    var playerId = -1
        private set
    val shadow = ShadowEngine()
    val seatListeners = ArrayList<(List<PlayerSpec>, Boolean) -> Unit>()

    fun ping(): JSONObject = transport.request("ping", timeoutMs = 8000)

    fun join(name: String, deviceId: String): JSONObject {
        val resp = transport.request("join", JSONObject().put("name", name).put("deviceId", deviceId))
        if (resp.optBoolean("ok")) playerId = resp.getInt("playerId")
        return resp
    }

    fun lobbyPoll(rev: Long): JSONObject = transport.request(
        "lobby", JSONObject().put("rev", rev), timeoutMs = 25000
    )

    fun statePoll(sinceSeq: Long): JSONObject {
        val resp = transport.request(
            "state", JSONObject().put("playerId", playerId).put("sinceSeq", sinceSeq), timeoutMs = 30000
        )
        if (resp.optBoolean("started")) {
            val evs = resp.optJSONArray("events") ?: org.json.JSONArray()
            for (i in 0 until evs.length()) shadow.apply(evs.getJSONObject(i))
        }
        return resp
    }

    fun roll(): JSONObject = transport.request("roll", JSONObject().put("playerId", playerId))
    fun move(token: Int): JSONObject = transport.request("move", JSONObject().put("playerId", playerId).put("token", token))
    fun status(s: String) { try { transport.request("status", JSONObject().put("playerId", playerId).put("status", s), 10000) } catch (_: Exception) {} }
    fun leave() { try { transport.request("leave", JSONObject().put("playerId", playerId), 5000) } catch (_: Exception) {} }

    fun close() = transport.close()
}

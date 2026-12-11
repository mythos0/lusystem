package com.lusystem.game.net

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// ---------------------------------------------------------------------------
// Minimal HTTP/1.1 server (thread per connection, Connection: close).
// Enough for LAN / hotspot / tunnel gameplay with a handful of players.
// ---------------------------------------------------------------------------

class HttpReq(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray
) {
    fun json(): JSONObject = if (body.isEmpty()) JSONObject() else JSONObject(String(body, Charsets.UTF_8))
    fun q(name: String): String? = query[name]
}

class HttpResp(
    val status: Int,
    val contentType: String,
    val body: ByteArray
) {
    companion object {
        fun json(o: JSONObject, status: Int = 200) = HttpResp(status, "application/json; charset=utf-8", o.toString().toByteArray(Charsets.UTF_8))
        fun text(s: String, status: Int = 200) = HttpResp(status, "text/plain; charset=utf-8", s.toByteArray(Charsets.UTF_8))
        fun error(status: Int, msg: String) = json(JSONObject().put("ok", false).put("error", msg), status)
        fun bytes(contentType: String, b: ByteArray) = HttpResp(200, contentType, b)
    }
}

class MiniHttpServer(private val port: Int, private val handler: (HttpReq) -> HttpResp) {

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val pool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "minihttp").apply { isDaemon = true }
    }

    fun start() {
        if (running) return
        running = true
        serverSocket = ServerSocket(port)
        val sock = serverSocket!!
        Thread({
            while (running) {
                try {
                    val client = sock.accept()
                    pool.execute { handle(client) }
                } catch (e: Exception) {
                    if (running) Thread.sleep(50)
                }
            }
        }, "minihttp-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    val boundPort: Int get() = serverSocket?.localPort ?: port

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 70000 // long-poll upper bound + slack
            val input = BufferedInputStream(client.getInputStream())
            var keepAlive = true
            while (keepAlive && running) {
                val req = readRequest(input) ?: break
                val resp = try {
                    handler(req)
                } catch (e: Exception) {
                    HttpResp.error(500, e.message ?: "server error")
                }
                writeResponse(client.getOutputStream(), resp)
                keepAlive = false // Connection: close keeps things simple and robust
            }
            client.close()
        } catch (_: Exception) {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun readRequest(input: InputStream): HttpReq? {
        val lines = ArrayList<String>()
        var line = readLine(input) ?: return null
        val requestLine = line
        while (true) {
            line = readLine(input) ?: return null
            if (line.isEmpty()) break
            lines.add(line)
        }
        val parts = requestLine.split(" ")
        if (parts.size < 3) return null
        val method = parts[0].uppercase()
        val rawPath = parts[1]
        val pathPart = rawPath.substringBefore("?")
        val query = HashMap<String, String>()
        rawPath.substringAfter("?", "").split("&").filter { it.isNotEmpty() }.forEach { kv ->
            val k = kv.substringBefore("=")
            val v = java.net.URLDecoder.decode(kv.substringAfter("=", ""), "UTF-8")
            query[k] = v
        }
        val headers = HashMap<String, String>()
        lines.forEach { h ->
            val idx = h.indexOf(':')
            if (idx > 0) headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (len > 0) {
            val b = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(b, read, len - read)
                if (n < 0) break
                read += n
            }
            b
        } else ByteArray(0)
        return HttpReq(method, pathPart, query, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        var prevCr = false
        while (true) {
            val c = input.read()
            if (c < 0) return if (bos.size() == 0) null else bos.toString("UTF-8")
            if (c == '\n'.code) break
            if (!prevCr) bos.write(c) // skip \r handled by flag
            prevCr = c == '\r'.code
            if (!prevCr && bos.size() > 65536) return null
        }
        return bos.toString("UTF-8")
    }

    private fun writeResponse(out: OutputStream, resp: HttpResp) {
        val statusText = when (resp.status) {
            200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"
            409 -> "Conflict"; 500 -> "Internal Server Error" ; else -> "Status"
        }
        val head = "HTTP/1.1 ${resp.status} $statusText\r\n" +
            "Content-Type: ${resp.contentType}\r\n" +
            "Content-Length: ${resp.body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(resp.body)
        out.flush()
    }
}

// ---------------------------------------------------------------------------
// HTTP client (blocking; call from background threads)
// ---------------------------------------------------------------------------

class HttpResult(val status: Int, val body: ByteArray, val headers: Map<String, String>) {
    fun text() = String(body, Charsets.UTF_8)
    fun json(): JSONObject = JSONObject(text())
}

object Http {
    fun request(
        url: String,
        method: String = "GET",
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 35000
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = minOf(timeoutMs, 12000)
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { readAll(it) } ?: ByteArray(0)
            val hdrs = HashMap<String, String>()
            conn.headerFields?.forEach { (k, v) -> if (k != null && v.isNotEmpty()) hdrs[k.lowercase()] = v.joinToString(",") }
            return HttpResult(code, bytes, hdrs)
        } finally {
            conn.disconnect()
        }
    }

    fun getJson(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 35000): HttpResult =
        request(url, "GET", null, headers, timeoutMs)

    fun postJson(url: String, body: JSONObject, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 35000): HttpResult =
        request(url, "POST", body.toString().toByteArray(Charsets.UTF_8),
            headers + mapOf("Content-Type" to "application/json"), timeoutMs)

    fun downloadToFile(url: String, dest: File, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 60000) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = timeoutMs
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} for $url")
            dest.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun readAll(input: InputStream): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            bos.write(buf, 0, n)
        }
        return bos.toByteArray()
    }
}

// ---------------------------------------------------------------------------
// Utilities
// ---------------------------------------------------------------------------

fun localIpAddress(): String? {
    return try {
        val ifaces = NetworkInterface.getNetworkInterfaces()
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                if (a is Inet4Address && !a.isLoopbackAddress) {
                    val n = a.hostAddress ?: continue
                    if (!n.startsWith("127.")) return n
                }
            }
        }
        null
    } catch (e: Exception) {
        null
    }
}

package com.lusystem.game.auth

import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * LXA-1 client side — passwordless custom auth between LuSystem app and the
 * owner's LuSystem Server. See AUTH_SPEC.md.
 */
object Lxa {
    const val VERSION = "LXA1"

    // LuKey, stored lightly obfuscated (reversed halves), reassembled at runtime.
    private const val A = "83f6d5b49e2c71fa608d42b5e7c1a3f9"
    private const val B = "c8a6f4192d7b0e5c3a68f4d92b7e1c0a"
    val luKey: String by lazy { A.reversed() + B.reversed() }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    fun sha256(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))

    fun hmac(key: ByteArray, msg: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg.toByteArray(Charsets.UTF_8))
    }

    fun daystamp(ts: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = ts * 1000
        return "%04d%02d%02d".format(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
    }

    fun kPub(): ByteArray = sha256("LXA-PUB|" + luKey)

    fun kDev(deviceId: String, ts: Long, prevDay: Boolean = false): ByteArray {
        val day = if (prevDay) daystamp(ts - 86400L) else daystamp(ts)
        return sha256("LXA-DEV|" + luKey + "|" + day)
    }

    fun kSes(serverPublicId: String): ByteArray = sha256("LXA-SES|" + luKey + "|" + serverPublicId)

    /** X-LXA-Auth value for /api/hello */
    fun helloAuth(deviceId: String, ts: Long, nonce: String): String =
        hex(hmac(kDev(deviceId, ts), "hello|$VERSION|$deviceId|$ts|$nonce"))

    fun helloAuthAlt(deviceId: String, ts: Long, nonce: String): String =
        hex(hmac(kDev(deviceId, ts, prevDay = true), "hello|$VERSION|$deviceId|$ts|$nonce"))

    class Session(val deviceId: String, val ts2: Long, val sig: String, val serverPublicId: String) {
        fun header(): String = "$deviceId:$ts2:$sig"
    }

    fun computeSession(deviceId: String, ts2: Long, serverPublicId: String): Session =
        Session(deviceId, ts2, hex(hmac(kSes(serverPublicId), "session|$VERSION|$deviceId|$ts2")), serverPublicId)

    // -------------------------------------------------------------------
    // tunnel.json verification
    // -------------------------------------------------------------------
    data class TunnelInfo(val url: String, val serverPublicId: String, val updatedAt: Long)

    fun tunnelSig(url: String, serverPublicId: String, updatedAt: Long): String =
        hex(hmac(kPub(), "$VERSION|tunnel|$url|$serverPublicId|$updatedAt"))

    /** Verifies sig; returns null when file has no live url or fails verification. */
    fun verifyTunnelJson(jsonText: String): TunnelInfo? {
        return try {
            val o = JSONObject(jsonText)
            val url = o.optString("url", "")
            val pid = o.optString("serverPublicId", "")
            val ts = o.optLong("updatedAt", 0)
            val sig = o.optString("sig", "")
            if (url.isBlank() || pid.isBlank() || ts <= 0 || sig.isBlank()) return null
            if (!url.startsWith("https://")) return null
            if (!sig.equals(tunnelSig(url, pid, ts), ignoreCase = true)) return null
            TunnelInfo(url, pid, ts)
        } catch (e: Exception) {
            null
        }
    }

    // -------------------------------------------------------------------
    // Signed push events (gifts, notifications)
    // -------------------------------------------------------------------
    fun eventSig(eventId: String, deviceId: String?, type: String, payload: String): String =
        hex(hmac(kPub(), "$VERSION|event|$eventId|${deviceId ?: "*"}|$type|$payload"))

    /** Verify a push event envelope: {eventId, deviceId?, type, payload, sig}. */
    fun verifyEventSig(o: JSONObject): Boolean {
        return try {
            val eid = o.getString("eventId")
            val type = o.getString("type")
            val payload = o.getJSONObject("payload").toString()
            val dev = if (o.has("deviceId") && !o.isNull("deviceId")) o.getString("deviceId") else null
            val sig = o.getString("sig")
            sig.equals(eventSig(eid, dev, type, payload), ignoreCase = true)
        } catch (e: Exception) {
            false
        }
    }

    fun newNonce(): String {
        val b = ByteArray(16)
        java.security.SecureRandom().nextBytes(b)
        return hex(b)
    }
}

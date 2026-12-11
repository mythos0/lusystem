package com.lusystem.game

import com.lusystem.game.auth.Lxa
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * LXA-1 cross-language vectors — byte-identical to the C# suite in
 * lusystem-server/tests/LuServer.Core.Tests/LxaVectorTests.cs.
 * Values generated from this very algorithm by scripts/gen_lxa_vectors.py.
 * If any assertion fails, the app and the LuServer can no longer talk.
 */
@RunWith(RobolectricTestRunner::class)
class LxaVectorTest {

    private val dev = "vector-device-1"
    private val ts = 1731000000L
    private val ts2 = 1731000010L
    private val pid = "vector-pub-id"
    private val nonce = "0123456789abcdef"
    private val url = "https://abc-123-x.trycloudflare.com"
    private val updated = 1731000000123L

    @Test
    fun luKeyAssembles() {
        assertEquals(
            "9f3a1c7e5b24d806af17c2e94b5d6f38a0c1e7b29d4f86a3c5e0b7d2914f6a8c",
            Lxa.luKey
        )
    }

    @Test
    fun daystampIsUtc() {
        assertEquals("20241107", Lxa.daystamp(ts))
        assertEquals("20241106", Lxa.daystamp(ts - 86400L))
    }

    @Test
    fun kPubMatches() {
        assertEquals(
            "d78a4672246e77fd320bc6cc8f28728f33adf0edff993fa3a53478f52c59e4e3",
            Lxa.hex(Lxa.kPub())
        )
    }

    @Test
    fun helloAuthMatches() {
        assertEquals(
            "de28cd8924d0e6e4ecc81b61bdee91fc2e22b7a12c7d863a9c7ca6e6b70357d3",
            Lxa.helloAuth(dev, ts, nonce)
        )
    }

    @Test
    fun helloAuthAltMatchesPrevDay() {
        val altTs = 1730913610L
        assertEquals(
            "16e39754b86b107c112745b6f478fedcb54362b49ea6a2d7b09fe175625a5d4e",
            Lxa.helloAuthAlt(dev, altTs, nonce)
        )
    }

    @Test
    fun sessionSigMatches() {
        assertEquals(
            "93650256550ece38267c8d366e3b32c2d897aa55db4e38d158441650b0462403",
            Lxa.hex(Lxa.hmac(Lxa.kSes(pid), "session|LXA1|$dev|$ts2"))
        )
    }

    // ------------------------------------------------------------------
    // tunnel.json produced by the C# LuServer — verified with the REAL
    // org.json (Robolectric), exactly like the production code path.
    // ------------------------------------------------------------------

    @Test
    fun serverTunnelJsonVerifies() {
        val tunnelJson =
            "{\"url\":\"https:\\/\\/abc-123-x.trycloudflare.com\",\"serverPublicId\":\"vector-pub-id\",\"updatedAt\":1731000000123,\"sig\":\"ba91e8becfa53585f1baf64349755a6aa0fd80131066f590574f87f8e29c36fa\"}"
        val info = Lxa.verifyTunnelJson(tunnelJson)
        assertNotNull("server-built tunnel.json must verify", info)
        assertEquals(url, info!!.url)
        assertEquals(pid, info.serverPublicId)
        assertEquals(updated, info.updatedAt)
        // tampered URL must fail
        val tampered = JSONObject(tunnelJson).put("url", "https://evil.example.com").toString()
        assertEquals(null, Lxa.verifyTunnelJson(tampered))
    }

    // ------------------------------------------------------------------
    // Signed event envelope produced by the C# LuServer — the DEFINITIVE
    // cross-language check: org.json re-serialization (payload.toString())
    // must produce the exact string the server signed, including the
    // escaped '/' in URLs, quotes, backslash, newline and unicode chars.
    // ------------------------------------------------------------------

    @Test
    fun serverNotificationEnvelopeVerifiesWithRealOrgJson() {
        val envelope =
            "{\"eventId\":7,\"deviceId\":\"vector-device-1\",\"type\":\"notification\"," +
                "\"payload\":{\"title\":\"Season 3 starts \\/ \\\"Lu Cup\\\" \\\\ tonight\"," +
                "\"body\":\"Line1\\nLine2\\tTabbed — enjoy! ★\",\"imageUrl\":\"\\/notifimg\\/notif-1.png\"}," +
                "\"ts\":1731000000123,\"sig\":\"48be31864be347ebd5054080ef94a1e32b6e52a45d454be90b1e549279916dc0\"}"
        val o = JSONObject(envelope)
        // client ack path: numeric eventId via optLong
        assertEquals(7L, o.optLong("eventId", 0L))
        // client sig path: getString coerces the number to "7"
        assertEquals("7", o.getString("eventId"))
        assertTrue("server-built envelope must verify with real org.json", Lxa.verifyEventSig(o))

        // any single byte flipped must break it
        val tampered = JSONObject(envelope)
        tampered.getJSONObject("payload").put("title", "Season 4 starts")
        assertTrue(!Lxa.verifyEventSig(tampered))
    }

    @Test
    fun serverGiftEnvelopeSigMatches() {
        // payload exactly as LuServer.Core builds it (fixed key order)
        val payload =
            "{\"itemId\":\"neon-board\",\"name\":\"Neon Board\",\"type\":\"board_theme\",\"version\":2," +
                "\"hotApply\":true,\"desc\":\"Neon glow skin v2\"," +
                "\"objUrl\":\"\\/premium\\/neon-board\\/item.obj\",\"iconUrl\":\"\\/premium\\/neon-board\\/icon.png\"}"
        assertEquals(
            "d321292d240cd16727b85a7d835678803faa7e05a54913bc1b5426d3fb413ed7",
            Lxa.eventSig("8", dev, "gift", payload)
        )
        // and org.json re-serialization of the parsed payload is byte-identical
        // (insertion order + AOSP escaping rules)
        val reparsed = JSONObject(payload).toString()
        assertEquals(payload, reparsed)
    }

    @Test
    fun orgJsonEscapingRulesHold() {
        // AOSP org.json: '/' is escaped, non-ASCII passes raw, compact output
        assertEquals("""{"a":"x\/y","b":"q\"q","c":"\\""" + "\"}", JSONObject().put("a", "x/y").put("b", "q\"q").put("c", "\\").toString())
        assertEquals("""{"u":"星 ★"}""", JSONObject().put("u", "星 ★").toString())
    }
}

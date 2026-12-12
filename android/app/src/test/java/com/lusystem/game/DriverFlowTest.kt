package com.lusystem.game

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lusystem.game.game.Engine
import com.lusystem.game.game.GEvent
import com.lusystem.game.game.LegalMove
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RuleOptions
import com.lusystem.game.net.HostSession
import com.lusystem.game.net.MatchDriver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression tests for the match-start input race (v1.0.1 hot-fix).
 *
 * Bug: HostSession.startMatch() posts onMatchStarted (which starts GameActivity
 * asynchronously) and then MatchDriver.start() posts pumpUiState() on the SAME
 * main queue. pumpUiState ran while session.ui was still the LobbyActivity stub
 * whose onNeedRoll/onNeedMove were no-ops, so the first roll prompt was lost and
 * every match froze at "Starting match...". Fix: MatchDriver.promptNow() +
 * GameActivity re-requests the prompt once it attaches.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class DriverFlowTest {

    private fun idleMain() {
        shadowOf(
            (ApplicationProvider.getApplicationContext<Application>()).mainLooper
        ).idle()
    }

    /** A UI that records every callback (the "late-attaching" GameActivity). */
    private class RecordingUi : MatchDriver.Ui {
        val events = ArrayList<GEvent>()
        @Volatile var needRollSeat = -1
        @Volatile var needMoveSeat = -1
        @Volatile var matchOver: List<Int>? = null
        override fun onEvents(events: List<GEvent>) { synchronized(this.events) { this.events.addAll(events) } }
        override fun onNeedRoll(seat: Int) { needRollSeat = seat }
        override fun onNeedMove(seat: Int, legal: List<LegalMove>) { needMoveSeat = seat }
        override fun onMatchOver(placements: List<Int>) { matchOver = placements }
    }

    private class RecordingHostUi(rec: RecordingUi) : HostSession.HostUi {
        val r = rec
        override fun onLobbyChanged(seats: List<PlayerSpec>, statuses: Map<Int, String>) {}
        override fun onEvents(events: List<GEvent>) = r.onEvents(events)
        override fun onMatchStarted(specs: List<PlayerSpec>, rules: RuleOptions) {}
        override fun onNeedRoll(seat: Int) = r.onNeedRoll(seat)
        override fun onNeedMove(seat: Int, legal: List<LegalMove>) = r.onNeedMove(seat, legal)
        override fun onMatchOver(placements: List<Int>) = r.onMatchOver(placements)
        override fun onPlayerStatus(seat: Int, status: String) {}
    }

    /**
     * THE regression: after startMatch() has already fired its pump with the old
     * stub UI (simulating GameActivity not being created yet), attaching a new
     * UI and calling promptNow() must deliver the pending roll prompt.
     */
    @Test
    fun lateUiAttachRecoversRollPrompt() {
        val stub = RecordingUi() // LobbyActivity's no-op-ish ui
        val session = HostSession("Host", RuleOptions(), RecordingHostUi(stub))
        session.addAiSeat("AI Nova", 2)
        assertTrue(session.activeSeatCount() == 2)

        assertTrue(session.startMatch())
        idleMain() // onMatchStarted + first pumpUiState run against the stub ui

        // The first prompt went out while the stub was attached — GameActivity
        // only exists after this point. Attach the "real" UI and re-prompt:
        val gameUi = RecordingUi()
        session.ui = RecordingHostUi(gameUi)
        assertEquals("prompt was lost before the fix: stub must not have gotten a move request",
            -1, stub.needMoveSeat) // stub never got a MOVE; roll went to stub
        session.promptNow()
        idleMain()

        assertEquals("GameActivity must receive the roll prompt after promptNow()",
            0, gameUi.needRollSeat)
        // and the driver must be waiting for the host's roll, not mid-move
        assertEquals(0, session.engine!!.turn)
        assertEquals(0, session.engine!!.dice)
        session.shutdown()
    }

    /**
     * End-to-end: an all-AI match driven purely by MatchDriver must terminate
     * with placements and a match_over callback (no deadlock).
     */
    @Test
    fun fullAiMatchCompletesThroughDriver() {
        val rec = RecordingUi()
        val engine = Engine(
            listOf(
                PlayerSpec(0, PlayerKind.AI, "A", 1),
                PlayerSpec(1, PlayerKind.AI, "B", 1),
                PlayerSpec(2, PlayerKind.AI, "C", 2),
                PlayerSpec(3, PlayerKind.AI, "D", 0)
            ),
            RuleOptions(), 1234567L
        )
        engine.matchStartEvent()
        val done = CountDownLatch(1)
        val driver = MatchDriver(engine, object : MatchDriver.Ui {
            override fun onEvents(events: List<GEvent>) = rec.onEvents(events)
            override fun onNeedRoll(seat: Int) {}
            override fun onNeedMove(seat: Int, legal: List<LegalMove>) {}
            override fun onMatchOver(placements: List<Int>) {
                rec.onMatchOver(placements); done.countDown()
            }
        }, remoteTimeoutMs = 60_000L, aiDelayMs = 15L)
        driver.start()

        val deadline = System.currentTimeMillis() + 180_000
        while (!engine.gameOver && System.currentTimeMillis() < deadline) {
            idleMain()
            if (engine.gameOver) break
            done.await(150, TimeUnit.MILLISECONDS)
        }
        // gameOver set on the driver thread; the match-over callback is posted
        // to the (paused) main looper — drain it before asserting.
        idleMain()
        driver.shutdown()
        assertTrue("match must finish within 180s", engine.gameOver)
        assertTrue("at least one player must have finished", engine.finished.isNotEmpty())
        val over = rec.matchOver
        assertTrue("onMatchOver must fire with placements", over != null && over.isNotEmpty())
        assertEquals("placements must match the engine's finishers", engine.finished, over)
    }

    /**
     * Mass simulation: many all-AI matches through the raw engine to prove the
     * rules never deadlock and always produce a winner (subset of the 10k run
     * from the release checklist; keeps unit-test time reasonable).
     */
    @Test
    fun thousandAiMatchesAllFinish() {
        var totalMoves = 0L
        val t0 = System.currentTimeMillis()
        val simCount = System.getProperty("lusystem.sim.count")?.toLongOrNull() ?: 1000L
        for (seed in 1L..simCount) {
            val e = Engine(
                listOf(
                    PlayerSpec(0, PlayerKind.AI, "A", 2),
                    PlayerSpec(1, PlayerKind.AI, "B", 2),
                    PlayerSpec(2, PlayerKind.AI, "C", 1),
                    PlayerSpec(3, PlayerKind.AI, "D", 0)
                ),
                RuleOptions(), seed
            )
            e.matchStartEvent()
            var guard = 0
            while (!e.gameOver && guard++ < 5000) {
                if (e.dice == 0) {
                    e.roll()
                } else {
                    val legal = e.legalMoves()
                    if (legal.isNotEmpty()) {
                        e.applyMove(com.lusystem.game.game.Ai.choose(e, 2).token)
                    } else {
                        // defensive: should not happen (engine auto-passes)
                        break
                    }
                }
            }
            assertTrue("game seed=$seed must end (guard=$guard)", e.gameOver)
            assertTrue("game seed=$seed must have a winner", e.finished.isNotEmpty())
            totalMoves += guard
        }
        val ms = System.currentTimeMillis() - t0
        println("$simCount AI matches finished in $ms ms (~${totalMoves / 1000} actions each)")
        assertTrue(ms < 120_000)
    }
}

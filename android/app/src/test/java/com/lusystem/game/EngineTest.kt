package com.lusystem.game

import com.lusystem.game.game.Board
import com.lusystem.game.game.Engine
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RuleOptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Rules engine tests: board geometry, legal moves, captures, safe cells,
 * turn flow, event protocol round-trip.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTest {

    private fun players(vararg seats: Int) = seats.map { PlayerSpec(it, PlayerKind.LOCAL, "P$it") }

    // ------------------------------------------------------------------
    // Board geometry
    // ------------------------------------------------------------------

    @Test
    fun trackHas52UniqueCells() {
        assertEquals(52, Board.track.size)
        assertEquals(52, Board.track.toSet().size)
    }

    @Test
    fun startsAre13Apart() {
        assertEquals(0, Board.startIdx[0])
        assertEquals(13, Board.startIdx[1])
        assertEquals(26, Board.startIdx[2])
        assertEquals(39, Board.startIdx[3])
    }

    @Test
    fun safeCellsAreThe8Classics() {
        assertEquals(setOf(0, 8, 13, 21, 26, 34, 39, 47), Board.safeTrack)
        // each player's start is safe for them
        for (p in 0 until 4) assertTrue(Board.isSafeStep(p, 0))
        // step 51+ is the private home column
        assertTrue(Board.isSafeStep(1, 51))
    }

    @Test
    fun homeColumnCellsArePrivate() {
        for (p in 0 until 4) {
            for (s in 51..55) {
                val cell = Board.cellFor(p, s)
                assertTrue("home column cell must be in the center cross", cell.first in 1..13 && cell.second in 1..13)
            }
        }
    }

    // ------------------------------------------------------------------
    // Legal moves & entry rules
    // ------------------------------------------------------------------

    @Test
    fun tokenEntersOnlyOnSix() {
        val e = Engine(players(0), RuleOptions(), 42L)
        e.matchStartEvent()
        e.turnEventForCurrent()
        // burn rolls until we get a 6 — engine passes automatically when no move
        var rolled = 0
        while (e.dice == 0 && rolled < 30) {
            e.roll()
            rolled++
            if (e.dice != 0) break
            // auto-pass happened; if it's not our turn anymore the loop advanced —
            // with a single player the turn always comes back
        }
        if (e.dice != 0) {
            assertEquals(6, e.dice)
            val legal = e.legalMoves()
            assertTrue(legal.isNotEmpty())
            assertTrue(legal.all { it.from == -1 && it.to == 0 })
        }
    }

    @Test
    fun enterOnOneRuleAllowsOne() {
        val e = Engine(players(0), RuleOptions(enterOnOne = true), 7L)
        e.matchStartEvent()
        e.turnEventForCurrent()
        var foundOne = false
        for (i in 0 until 40) {
            val ev = e.roll()
            if (ev.value == 1) { foundOne = true; break }
            if (e.dice != 0) e.applyMove(e.legalMoves().first().token)
        }
        assertTrue("must roll a 1 within 40 rolls", foundOne)
        // if the 1 left dice pending with an entry move, it must be legal
        if (e.dice == 1) {
            val legal = e.legalMoves()
            assertTrue(legal.any { it.from == -1 })
        }
    }

    @Test
    fun exactFinishRequired() {
        val e = Engine(players(0), RuleOptions(), 3L)
        e.matchStartEvent()
        // force a token to step 55 (last home column cell)
        e.tokens[0][0] = 55
        e.dice = 3
        val legal = e.legalMoves()
        // 55 + 3 = 58 > 56 → not legal
        assertTrue(legal.none { it.token == 0 })
        e.dice = 1
        val legal2 = e.legalMoves()
        assertTrue(legal2.any { it.token == 0 && it.to == 56 })
    }

    // ------------------------------------------------------------------
    // Captures
    // ------------------------------------------------------------------

    @Test
    fun captureSendsVictimHomeAndGrantsExtra() {
        val e = Engine(players(0, 1), RuleOptions(), 11L)
        e.matchStartEvent()
        // red token at its start cell (track idx 0), green token on track idx 6
        e.tokens[0][0] = 0
        e.tokens[1][0] = 6 // green step 6 → track idx (13+6)%52 = 19? no: 13+6=19 — that's not 0.
        // put green where red's +6 lands: red step0 → track0; we need green on track 6.
        // green step s: track (13+s)%52 == 6 → s = 45
        e.tokens[1][0] = 45
        assertEquals(6, Board.trackIndexOf(1, 45))

        e.turn = 0
        e.dice = 6
        val legal = e.legalMoves()
        val mv = legal.first { it.token == 0 }
        val events = e.applyMove(0)
        assertEquals(6, mv.to)
        val move = events.filterIsInstance<com.lusystem.game.game.MoveEvent>().first()
        assertTrue(move.captures.isNotEmpty())
        assertEquals(1, move.captures[0].victim)
        // victim back at base
        assertEquals(-1, e.tokens[1][0])
        // extra roll granted (capture rule on)
        val extra = events.filterIsInstance<com.lusystem.game.game.ExtraEvent>()
        assertTrue(extra.isNotEmpty())
        assertEquals(0, e.turn)
    }

    @Test
    fun safeCellProtectsFromCapture() {
        val e = Engine(players(0, 1), RuleOptions(), 5L)
        e.matchStartEvent()
        // green sits exactly on a SAFE track cell (idx 8 star)
        e.tokens[1][0] = 47 // green step 47 → track (13+47)%52 = 8 → safe
        assertEquals(8, Board.trackIndexOf(1, 47))
        assertTrue(Board.safeTrack.contains(Board.trackIndexOf(1, 47)))

        e.turn = 0
        e.tokens[0][0] = 2
        e.dice = 6 // red 2+6=8 → lands on green
        val events = e.applyMove(0)
        val move = events.filterIsInstance<com.lusystem.game.game.MoveEvent>().first()
        assertTrue("safe cell must prevent capture", move.captures.isEmpty())
        // no extra roll for capture
        assertTrue(events.filterIsInstance<com.lusystem.game.game.ExtraEvent>().none { it.reason.contains("captur") })
    }

    // ------------------------------------------------------------------
    // Turn flow
    // ------------------------------------------------------------------

    @Test
    fun threeSixesForfeitTurn() {
        // Find a seed whose very first roll is a six, then verify the deterministic
        // rule: streak already at 2 + third six => skip, turn passes on.
        for (seed in 1L..500L) {
            val probe = Engine(players(0, 1), RuleOptions(tripleSixSkips = true), seed)
            probe.matchStartEvent()
            if (probe.roll().value != 6) continue

            val e = Engine(players(0, 1), RuleOptions(tripleSixSkips = true), seed)
            e.matchStartEvent()
            e.turn = 0
            e.sixStreak = 2
            val before = e.turn
            val ev = e.roll()
            assertEquals("primed streak must still roll a six", 6, ev.value)
            assertTrue(
                "three consecutive sixes must skip",
                e.events.any { it is com.lusystem.game.game.SkipEvent && it.player == before && it.reason == "three sixes" }
            )
            assertEquals("turn must pass to the next player", 1, e.turn)
            assertEquals("no move may be pending after the forfeit", 0, e.dice)
            assertEquals("streak must reset", 0, e.sixStreak)
            return
        }
        org.junit.Assert.fail("no seed produced a first-roll six in 500 tries")
    }

    @Test
    fun sixGrantsExtraRoll() {
        val e = Engine(players(0, 1), RuleOptions(), 13L)
        e.matchStartEvent()
        e.turn = 0
        e.tokens[0][0] = 10
        e.dice = 6
        val events = e.applyMove(0)
        assertTrue(events.any { it is com.lusystem.game.game.ExtraEvent })
        assertEquals(0, e.turn)
    }

    // ------------------------------------------------------------------
    // Protocol round-trip
    // ------------------------------------------------------------------

    @Test
    fun eventsRoundTripThroughJson() {
        val e = Engine(players(0, 1), RuleOptions(), 21L)
        e.matchStartEvent()
        e.turnEventForCurrent()
        val snapshot = e.snapshotJson(0)
        val replayed = snapshot.getJSONArray("events").let { a -> (0 until a.length()).map { com.lusystem.game.game.GEvent.fromJson(a.getJSONObject(it)) } }
        assertEquals(e.events.size, replayed.size)
        assertTrue(replayed[0] is com.lusystem.game.game.MatchStartEvent)
        assertEquals((replayed[0] as com.lusystem.game.game.MatchStartEvent).seed, 21L)
    }

    @Test
    fun ruleOptionsRoundTrip() {
        val r = RuleOptions(enterOnOne = true, tripleSixSkips = false, stackSafe = false,
            extraOnCapture = false, extraOnHome = false, continueAfterWin = false, turnTimerSec = 30)
        val json = r.toJson()
        assertEquals(r, RuleOptions.fromJson(JSONObject(json.toString())))
    }
}

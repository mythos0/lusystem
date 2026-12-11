package com.lusystem.game

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.lusystem.game.game.Engine
import com.lusystem.game.game.PlayerKind
import com.lusystem.game.game.PlayerSpec
import com.lusystem.game.game.RuleOptions
import com.lusystem.game.net.NotifyCenter
import com.lusystem.game.ui.BoardView
import com.lusystem.game.ui.GameActivity
import com.lusystem.game.ui.LobbyActivity
import com.lusystem.game.ui.MainActivity
import com.lusystem.game.ui.PremiumActivity
import com.lusystem.game.ui.SettingsActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

/**
 * Render smoke tests with REAL graphics (Robolectric native graphics):
 * boots each screen, draws it into a bitmap, saves PNGs under
 * build/robolectric-screenshots/ for visual review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class RenderTest {

    private val outDir: File
        get() {
            val f = File("build/robolectric-screenshots")
            f.mkdirs()
            return f
        }

    private fun screenshot(activity: Activity, name: String) {
        // let layout pass
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root!!.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 1080, 1920)
        val bmp = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        root.draw(canvas)
        val file = File(outDir, "$name.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("screenshot saved: ${file.absolutePath} (${file.length()} bytes)")
        check(file.length() > 10_000) { "$name.png looks empty (${file.length()} bytes)" }
    }

    @Test
    fun renderHome() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { a ->
                NotifyCenter.bannerListener = null
                screenshot(a, "01-home")
            }
        }
    }

    @Test
    fun renderLobbyHost() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch<LobbyActivity>(
            Intent(ctx, LobbyActivity::class.java).putExtra("mode", "host")
        ).use { sc ->
            sc.onActivity { a -> screenshot(a, "02-lobby-host") }
        }
    }

    @Test
    fun renderLobbyAi() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch<LobbyActivity>(
            Intent(ctx, LobbyActivity::class.java).putExtra("mode", "ai")
        ).use { sc ->
            sc.onActivity { a -> screenshot(a, "03-lobby-ai") }
        }
    }

    @Test
    fun renderGameLocal() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.lusystem.game.ui.MatchSetup.localSpecs = listOf(
            PlayerSpec(0, PlayerKind.LOCAL, "Ada"),
            PlayerSpec(1, PlayerKind.AI, "Robo", 2)
        )
        com.lusystem.game.ui.MatchSetup.localRules = RuleOptions()
        ActivityScenario.launch<GameActivity>(
            Intent(ctx, GameActivity::class.java).putExtra("mode", GameActivity.MODE_LOCAL)
        ).use { sc ->
            sc.onActivity { a -> screenshot(a, "04-game-local") }
        }
        com.lusystem.game.ui.MatchSetup.localSpecs = null
    }

    @Test
    fun renderBoardMidMatch() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { a ->
                // exercise the board renderer directly with a mid-match state
                val board = BoardView(a)
                val eng = Engine(
                    listOf(PlayerSpec(0, PlayerKind.LOCAL, "Ada"), PlayerSpec(1, PlayerKind.AI, "Robo", 2)),
                    RuleOptions(), 77L
                )
                eng.matchStartEvent()
                eng.tokens[0][0] = 12; eng.tokens[0][1] = 30; eng.tokens[0][2] = 51; eng.tokens[0][3] = -1
                eng.tokens[1][0] = 5;  eng.tokens[1][1] = 44; eng.tokens[1][2] = -1; eng.tokens[1][3] = -1
                board.players = eng.players
                board.updateTokens(eng.tokens)
                board.turnSeat = 0
                board.legalTokens = setOf(0, 1)
                val wrap = android.widget.FrameLayout(a)
                wrap.addView(board, ViewGroup.LayoutParams(1080, 1080))
                wrap.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
                )
                wrap.layout(0, 0, 1080, 1080)
                val bmp = Bitmap.createBitmap(1080, 1080, Bitmap.Config.ARGB_8888)
                wrap.draw(Canvas(bmp))
                val f = File(outDir, "05-board-midmatch.png")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                println("screenshot saved: ${f.absolutePath} (${f.length()} bytes)")
                check(f.length() > 10_000)
            }
        }
    }

    @Test
    fun renderPremiumShop() {
        ActivityScenario.launch(PremiumActivity::class.java).use { sc ->
            sc.onActivity { a -> screenshot(a, "06-premium-shop") }
        }
    }

    @Test
    fun renderSettings() {
        ActivityScenario.launch(SettingsActivity::class.java).use { sc ->
            sc.onActivity { a -> screenshot(a, "07-settings") }
        }
    }
}

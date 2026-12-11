package com.lusystem.game.util

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.lusystem.game.R
import com.lusystem.game.premium.ItemStore
import com.lusystem.game.premium.ThemeManager
import java.io.File

/** Sound effects; supports a premium sound pack installed in the obj dir. */
object Sounds {

    @Volatile var enabled = true

    private val pool: SoundPool = SoundPool.Builder()
        .setMaxStreams(6)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()

    private val ids = HashMap<String, Int>()
    @Volatile private var loaded = false

    fun init(context: Context) {
        val prefs = context.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
        enabled = prefs.getBoolean("sound", true)

        // premium sound pack (restart-needed type) takes priority if applied
        val packId = ThemeManager.current.slots["sound_pack"]
        val pack = packId?.let { ItemStore.byId(it) }
        if (pack != null) {
            loadFromDir(pack.dir)
        }
        if (ids.isEmpty()) {
            loadDefault(context)
        }
        loaded = true
    }

    private fun loadDefault(context: Context) {
        fun put(name: String, resId: Int) { ids[name] = pool.load(context, resId, 1) }
        try { put("dice", R.raw.sfx_dice) } catch (_: Exception) {}
        try { put("move", R.raw.sfx_move) } catch (_: Exception) {}
        try { put("capture", R.raw.sfx_capture) } catch (_: Exception) {}
        try { put("home", R.raw.sfx_home) } catch (_: Exception) {}
        try { put("win", R.raw.sfx_win) } catch (_: Exception) {}
        try { put("notify", R.raw.sfx_notify) } catch (_: Exception) {}
    }

    private fun loadFromDir(dir: File) {
        val map = mapOf(
            "dice" to "dice", "move" to "move", "capture" to "capture",
            "home" to "home", "win" to "win", "notify" to "notify"
        )
        for ((name, file) in map) {
            val f = File(dir, "$file.wav")
            if (!f.exists()) f.let { File(dir, "$file.mp3") }
            val cand = if (f.exists()) f else File(dir, "$file.mp3")
            if (cand.exists()) ids[name] = pool.load(cand.absolutePath, 1)
        }
    }

    fun play(name: String, volume: Float = 1f) {
        if (!enabled) return
        val id = ids[name] ?: return
        try { pool.play(id, volume, volume, 1, 0, 1f) } catch (_: Exception) {}
    }
}

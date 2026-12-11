package com.lusystem.game.premium

import android.content.Context
import android.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Premium item = obj package stored in the app's game obj memory dir:
 *   filesDir/premium/<itemId>/{item.obj, icon.png, meta.json}
 *
 * hotApply item types are merged into the live theme immediately (no restart).
 * sound_pack requires a restart (SoundPool loads once at app start).
 */
data class PremiumItem(
    val id: String,
    val name: String,
    val type: String,          // board_theme | token_skin | dice_skin | effect_pack | sound_pack
    val version: Int,
    val hotApply: Boolean,
    val desc: String,
    val dir: File,
    val pendingRestart: Boolean = false
) {
    val objFile: File get() = File(dir, "item.obj")
    val iconFile: File get() = File(dir, "icon.png")
    val metaFile: File get() = File(dir, "meta.json")

    fun objJson(): JSONObject? = try {
        if (type == "sound_pack") null else JSONObject(String(objFile.readBytes(), Charsets.UTF_8))
    } catch (e: Exception) { null }
}

object ItemStore {

    val items = MutableStateFlow<List<PremiumItem>>(emptyList())
    val itemListeners = ArrayList<(PremiumItem) -> Unit>()

    private lateinit var appCtx: Context
    val rootDir: File get() = File(appCtx.filesDir, "premium")

    fun init(context: Context) {
        appCtx = context.applicationContext
        reload()
    }

    fun reload() {
        val list = ArrayList<PremiumItem>()
        val root = rootDir
        if (root.isDirectory) {
            root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                try {
                    val meta = File(dir, "meta.json")
                    if (!meta.exists()) return@forEach
                    val m = JSONObject(String(meta.readBytes(), Charsets.UTF_8))
                    val item = PremiumItem(
                        id = m.getString("id"),
                        name = m.getString("name"),
                        type = m.getString("type"),
                        version = m.optInt("version", 1),
                        hotApply = m.optBoolean("hotApply", true),
                        desc = m.optString("desc", ""),
                        dir = dir,
                        pendingRestart = m.optBoolean("pendingRestart", false)
                    )
                    if (item.objFile.exists()) list.add(item)
                } catch (_: Exception) {
                }
            }
        }
        items.value = list.sortedBy { it.name }
    }

    fun byId(id: String): PremiumItem? = items.value.firstOrNull { it.id == id }

    /**
     * Install an item pushed by the server (gift / approved request).
     * Envelope: {eventId, deviceId?, type:"gift"|"grant", payload:{...}, sig}
     * Returns the installed item, or null on verification/IO failure.
     */
    fun installFromServer(envelope: JSONObject, fetch: (url: String, dest: File) -> Unit): PremiumItem? {
        return try {
            val p = envelope.getJSONObject("payload")
            val id = p.getString("itemId")
            val version = p.optInt("version", 1)
            val existing = byId(id)
            if (existing != null && existing.version >= version) return existing

            val dir = File(rootDir, id)
            dir.mkdirs()
            fetch(p.getString("objUrl"), File(dir, "item.obj"))
            if (p.has("iconUrl") && !p.isNull("iconUrl")) {
                try { fetch(p.getString("iconUrl"), File(dir, "icon.png")) } catch (_: Exception) {}
            }
            val meta = JSONObject()
                .put("id", id)
                .put("name", p.optString("name", id))
                .put("type", p.optString("type", "board_theme"))
                .put("version", version)
                .put("hotApply", p.optBoolean("hotApply", true))
                .put("desc", p.optString("desc", ""))
                .put("pendingRestart", !p.optBoolean("hotApply", true))
            File(dir, "meta.json").writeText(meta.toString())

            reload()
            val item = byId(id) ?: return null
            itemListeners.forEach { it(item) }
            item
        } catch (e: Exception) {
            null
        }
    }

    fun markRestartDone(id: String) {
        val item = byId(id) ?: return
        try {
            val m = JSONObject(String(item.metaFile.readBytes(), Charsets.UTF_8))
            m.put("pendingRestart", false)
            item.metaFile.writeText(m.toString())
            reload()
        } catch (_: Exception) {}
    }
}

// ---------------------------------------------------------------------------
// Live theme manager — premium skins apply mid-match without restart
// ---------------------------------------------------------------------------

data class ThemeSpec(
    val boardBg: Int = Color.rgb(24, 26, 34),
    val boardBorder: Int = Color.rgb(70, 74, 96),
    val cellBase: Int = Color.rgb(250, 250, 252),
    val cellBorder: Int = Color.rgb(190, 194, 210),
    val pathCell: Int = Color.rgb(235, 238, 246),
    val safeCell: Int = Color.rgb(255, 244, 214),
    val homeGlow: Int = Color.rgb(255, 215, 64),
    val playerColors: IntArray = intArrayOf(
        Color.rgb(228, 58, 62), Color.rgb(46, 160, 78),
        Color.rgb(240, 180, 41), Color.rgb(42, 108, 210)
    ),
    val tokenShape: String = "circle",   // circle | hex | star
    val tokenGlow: Boolean = false,
    val tokenColors: IntArray? = null,   // optional per-player token override
    val diceFace: Int = Color.rgb(252, 252, 255),
    val dicePip: Int = Color.rgb(30, 32, 40),
    val diceBorder: Int = Color.rgb(120, 126, 150),
    val captureEffect: String = "flash", // flash | burst | ring
    val homeEffect: String = "sparkle",
    val winEffect: String = "confetti",
    val slots: Map<String, String> = emptyMap()
)

object ThemeManager {

    private val _theme = MutableStateFlow(ThemeSpec())
    val theme: StateFlow<ThemeSpec> get() = _theme

    private lateinit var appCtx: Context
    var current = ThemeSpec()
        private set

    fun init(context: Context) {
        appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
        val slots = HashMap<String, String>()
        for (slot in listOf("board_theme", "token_skin", "dice_skin", "effect_pack", "sound_pack")) {
            val id = prefs.getString("slot_$slot", null)
            if (id != null && ItemStore.byId(id) != null) slots[slot] = id
        }
        recompute(slots)
    }

    fun apply(item: PremiumItem) {
        val slots = HashMap(current.slots)
        slots[item.type] = item.id
        appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
            .edit().putString("slot_" + item.type, item.id).apply()
        recompute(slots)
    }

    fun clearSlot(type: String) {
        val slots = HashMap(current.slots)
        slots.remove(type)
        appCtx.getSharedPreferences("lusystem", Context.MODE_PRIVATE)
            .edit().remove("slot_" + type).apply()
        recompute(slots)
    }

    private fun recompute(slots: Map<String, String>) {
        var spec = ThemeSpec(slots = slots)
        for ((type, id) in slots) {
            val item = ItemStore.byId(id) ?: continue
            val obj = item.objJson() ?: continue
            spec = merge(spec, obj)
        }
        current = spec
        _theme.value = spec
    }

    private fun merge(base: ThemeSpec, o: JSONObject): ThemeSpec {
        var s = base
        if (o.has("boardBg")) s = s.copy(boardBg = color(o, "boardBg", s.boardBg))
        if (o.has("boardBorder")) s = s.copy(boardBorder = color(o, "boardBorder", s.boardBorder))
        if (o.has("cellBase")) s = s.copy(cellBase = color(o, "cellBase", s.cellBase))
        if (o.has("cellBorder")) s = s.copy(cellBorder = color(o, "cellBorder", s.cellBorder))
        if (o.has("pathCell")) s = s.copy(pathCell = color(o, "pathCell", s.pathCell))
        if (o.has("safeCell")) s = s.copy(safeCell = color(o, "safeCell", s.safeCell))
        if (o.has("homeGlow")) s = s.copy(homeGlow = color(o, "homeGlow", s.homeGlow))
        if (o.has("playerColors")) {
            val arr = o.optJSONArray("playerColors")
            if (arr != null && arr.length() == 4) {
                val pc = IntArray(4) { i -> parseColor(arr.optString(i), s.playerColors[i]) }
                s = s.copy(playerColors = pc)
            }
        }
        if (o.has("tokenShape")) s = s.copy(tokenShape = o.optString("tokenShape", s.tokenShape))
        if (o.has("tokenGlow")) s = s.copy(tokenGlow = o.optBoolean("tokenGlow", s.tokenGlow))
        if (o.has("tokenColors")) {
            val arr = o.optJSONArray("tokenColors")
            if (arr != null && arr.length() == 4) {
                s = s.copy(tokenColors = IntArray(4) { i -> parseColor(arr.optString(i), s.playerColors[i]) })
            }
        }
        if (o.has("diceFace")) s = s.copy(diceFace = color(o, "diceFace", s.diceFace))
        if (o.has("dicePip")) s = s.copy(dicePip = color(o, "dicePip", s.dicePip))
        if (o.has("diceBorder")) s = s.copy(diceBorder = color(o, "diceBorder", s.diceBorder))
        if (o.has("captureEffect")) s = s.copy(captureEffect = o.optString("captureEffect", s.captureEffect))
        if (o.has("homeEffect")) s = s.copy(homeEffect = o.optString("homeEffect", s.homeEffect))
        if (o.has("winEffect")) s = s.copy(winEffect = o.optString("winEffect", s.winEffect))
        return s
    }

    private fun color(o: JSONObject, key: String, def: Int) = parseColor(o.optString(key), def)

    private fun parseColor(c: String?, def: Int): Int = try {
        if (c.isNullOrBlank()) def else Color.parseColor(c.trim())
    } catch (e: Exception) {
        def
    }
}

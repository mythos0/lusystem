package com.lusystem.game.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local player history (feature 10): every game, coin transaction, server
 * notification and received premium item is recorded here and persisted to
 * filesDir/history.json (atomic write). Records marked unsynced are pushed to
 * the LuSystem server on the next successful connection.
 */
data class GameRecord(
    val id: String,
    val ts: Long,
    val mode: String,            // ai | pass | host | guest | online-host | online-guest | online-offline
    val stake: Long,
    val playerCount: Int,
    val mySeat: Int,
    val myPlace: Int,            // 1..4, 0 = left / unknown
    val placements: List<Int>,   // seats in finishing order
    val playerNames: List<String>,
    val coinsDelta: Long,
    val moves: Int,
    val durationMs: Long,
    var synced: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("ts", ts).put("mode", mode).put("stake", stake)
        .put("playerCount", playerCount).put("mySeat", mySeat).put("myPlace", myPlace)
        .put("placements", JSONArray(placements)).put("playerNames", JSONArray(playerNames))
        .put("coinsDelta", coinsDelta).put("moves", moves).put("durationMs", durationMs)
        .put("synced", synced)

    companion object {
        fun fromJson(o: JSONObject) = GameRecord(
            o.optString("id"), o.optLong("ts", 0), o.optString("mode", "ai"),
            o.optLong("stake", 0), o.optInt("playerCount", 2), o.optInt("mySeat", 0),
            o.optInt("myPlace", 0),
            o.optJSONArray("placements")?.let { a -> List(a.length()) { a.optInt(it) } } ?: emptyList(),
            o.optJSONArray("playerNames")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList(),
            o.optLong("coinsDelta", 0), o.optInt("moves", 0), o.optLong("durationMs", 0),
            o.optBoolean("synced", false)
        )
    }
}

data class CoinTx(val id: String, val ts: Long, val amount: Long, val reason: String, var pendingSync: Boolean)
data class NotifRecord(val id: String, val ts: Long, val title: String, val body: String, val hasImage: Boolean)
data class ItemRecord(val id: String, val ts: Long, val itemId: String, val itemName: String, val how: String)

object HistoryStore {

    @Volatile var games: List<GameRecord> = emptyList()
        private set
    @Volatile var coinTxs: List<CoinTx> = emptyList()
        private set
    @Volatile var notifs: List<NotifRecord> = emptyList()
        private set
    @Volatile var items: List<ItemRecord> = emptyList()
        private set

    private lateinit var appCtx: Context
    private val file: File get() = File(appCtx.filesDir, "history.json")

    fun init(context: Context) {
        appCtx = context.applicationContext
        load()
    }

    // ------------------------------------------------------------------
    // Writers
    // ------------------------------------------------------------------

    @Synchronized
    fun addGame(
        mode: String, stake: Long, playerCount: Int, mySeat: Int, myPlace: Int,
        placements: List<Int>, playerNames: List<String>, coinsDelta: Long,
        moves: Int, durationMs: Long
    ): GameRecord {
        val r = GameRecord(
            id = "g${System.currentTimeMillis()}-${(0..999).random()}",
            ts = System.currentTimeMillis(), mode = mode, stake = stake,
            playerCount = playerCount, mySeat = mySeat, myPlace = myPlace,
            placements = placements, playerNames = playerNames, coinsDelta = coinsDelta,
            moves = moves, durationMs = durationMs, synced = false
        )
        games = (listOf(r) + games).take(300)
        persist()
        return r
    }

    @Synchronized
    fun markGameSynced(id: String) {
        games = games.map { if (it.id == id) it.copy(synced = true) else it }
        persist()
    }

    fun unsyncedGames(): List<GameRecord> = games.filter { !it.synced }

    @Synchronized
    fun addCoinTx(amount: Long, reason: String): CoinTx {
        val t = CoinTx("c${System.currentTimeMillis()}-${(0..999).random()}", System.currentTimeMillis(), amount, reason, true)
        coinTxs = (listOf(t) + coinTxs).take(300)
        persist()
        return t
    }

    @Synchronized
    fun markCoinTxSynced(id: String) {
        coinTxs = coinTxs.map { if (it.id == id) it.copy(pendingSync = false) else it }
        persist()
    }

    fun unsyncedCoinTxs(): List<CoinTx> = coinTxs.filter { it.pendingSync }

    @Synchronized
    fun addNotif(title: String, body: String, hasImage: Boolean) {
        notifs = (listOf(NotifRecord("n${System.currentTimeMillis()}", System.currentTimeMillis(), title, body, hasImage)) + notifs).take(100)
        persist()
    }

    @Synchronized
    fun addItem(itemId: String, itemName: String, how: String) {
        items = (listOf(ItemRecord("i${System.currentTimeMillis()}", System.currentTimeMillis(), itemId, itemName, how)) + items).take(100)
        persist()
    }

    // ------------------------------------------------------------------
    // Stats
    // ------------------------------------------------------------------

    fun totalGames(): Int = games.size
    fun wins(): Int = games.count { it.myPlace == 1 }
    fun winRate(): Int = if (games.isEmpty()) 0 else (wins() * 100 / games.size)
    fun coinsWon(): Long = coinTxs.filter { it.amount > 0 }.sumOf { it.amount }
    fun coinsLost(): Long = -coinTxs.filter { it.amount < 0 }.sumOf { it.amount }
    fun playedLately(): Boolean = games.isNotEmpty() && System.currentTimeMillis() - games.first().ts < 30 * 60_000L

    // ------------------------------------------------------------------
    // Persistence (atomic: tmp file + rename)
    // ------------------------------------------------------------------

    private fun load() {
        try {
            val f = file
            if (!f.exists()) return
            val o = JSONObject(String(f.readBytes(), Charsets.UTF_8))
            fun <T> arr(name: String, map: (JSONObject) -> T): List<T> {
                val a = o.optJSONArray(name) ?: return emptyList()
                val out = ArrayList<T>(a.length())
                for (i in 0 until a.length()) {
                    try { out.add(map(a.getJSONObject(i))) } catch (_: Exception) {}
                }
                return out
            }
            games = arr("games") { GameRecord.fromJson(it) }
            coinTxs = arr("coins") { c ->
                CoinTx(c.optString("id"), c.optLong("ts"), c.optLong("amount"), c.optString("reason", ""), c.optBoolean("pendingSync", false))
            }
            notifs = arr("notifs") { c ->
                NotifRecord(c.optString("id"), c.optLong("ts"), c.optString("title"), c.optString("body"), c.optBoolean("hasImage"))
            }
            items = arr("items") { c ->
                ItemRecord(c.optString("id"), c.optLong("ts"), c.optString("itemId"), c.optString("itemName"), c.optString("how"))
            }
        } catch (_: Exception) {
            // corrupt history: keep empty; file will be rewritten on next write
        }
    }

    private fun persist() {
        try {
            val o = JSONObject()
                .put("v", 1)
                .put("games", JSONArray(games.map { it.toJson() }))
                .put("coins", JSONArray(coinTxs.map {
                    JSONObject().put("id", it.id).put("ts", it.ts).put("amount", it.amount)
                        .put("reason", it.reason).put("pendingSync", it.pendingSync)
                }))
                .put("notifs", JSONArray(notifs.map {
                    JSONObject().put("id", it.id).put("ts", it.ts).put("title", it.title)
                        .put("body", it.body).put("hasImage", it.hasImage)
                }))
                .put("items", JSONArray(items.map {
                    JSONObject().put("id", it.id).put("ts", it.ts).put("itemId", it.itemId)
                        .put("itemName", it.itemName).put("how", it.how)
                }))
            val tmp = File(appCtx.filesDir, "history.json.tmp")
            tmp.writeText(o.toString())
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }
}

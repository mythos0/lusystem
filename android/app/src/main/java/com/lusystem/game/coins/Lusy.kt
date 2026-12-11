package com.lusystem.game.coins

import android.content.Context
import com.lusystem.game.auth.Lxa
import com.lusystem.game.data.HistoryStore
import com.lusystem.game.net.Http
import com.lusystem.game.net.HttpResult
import com.lusystem.game.net.NotifyCenter
import com.lusystem.game.net.ServerLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * Lusy coin wallet (feature 9).
 *
 * Model: the server is the single source of truth while online; the local
 * wallet mirrors it and additionally tracks offline deltas which are pushed
 * to the server (and reconciled) on the next connection.
 *
 * - Users REQUEST coins from the server owner (dashboard approves).
 * - The owner can RECHARGE any player's coins at any time (live push event).
 * - Offline / local matches: stake is escrowed locally at match start; the
 *   winner receives the full pot (losers' stakes included).
 * - Online matches: the server escrows + settles stakes authoritatively.
 */
object LusyWallet {

    const val COIN_NAME = "LUSY"
    const val STARTER_GRANT = 100L

    private val _balance = MutableStateFlow(0L)
    val balance: StateFlow<Long> get() = _balance

    @Volatile var busy = false
        private set

    private lateinit var appCtx: Context
    private val file: File get() = File(appCtx.filesDir, "lusy_wallet.json")

    fun init(context: Context) {
        appCtx = context.applicationContext
        load()
    }

    fun canAfford(amount: Long): Boolean = _balance.value >= amount && amount >= 0

    @Synchronized
    fun credit(amount: Long, reason: String, pendingSync: Boolean = true) {
        if (amount == 0L) return
        _balance.value = _balance.value + amount
        HistoryStore.addCoinTx(amount, reason)
        persist()
        if (!pendingSync) HistoryStore.markCoinTxSynced(HistoryStore.coinTxs.firstOrNull()?.id ?: "")
    }

    @Synchronized
    fun debit(amount: Long, reason: String): Boolean {
        if (amount <= 0 || _balance.value < amount) return false
        _balance.value = _balance.value - amount
        HistoryStore.addCoinTx(-amount, reason)
        persist()
        return true
    }

    /** Escrow the stake for an offline/local match at match start. */
    fun escrowForLocalMatch(stake: Long): Boolean {
        if (stake <= 0) return true
        return debit(stake, "Match stake ($stake $COIN_NAME)")
    }

    /**
     * Settle an offline/local match. Stake was already escrowed at start;
     * the winner receives the full pot. Returns my net delta.
     */
    fun settleLocalMatch(won: Boolean, stake: Long, playerCount: Int): Long {
        if (stake <= 0) return 0
        return if (won) {
            val pot = stake * playerCount
            _balance.value = _balance.value + pot
            HistoryStore.addCoinTx(pot, "Match winnings")
            persist()
            pot - stake
        } else -stake
    }

    /** Server-side recharge push event (dashboard action). */
    fun onServerRecharge(amount: Long, reason: String) {
        if (amount <= 0) return
        _balance.value = _balance.value + amount
        HistoryStore.addCoinTx(amount, "Recharge: $reason")
        HistoryStore.markCoinTxSynced(HistoryStore.coinTxs.firstOrNull()?.id ?: "")
        persist()
        NotifyCenter.banner(appCtx, "+$amount $COIN_NAME received — $reason")
    }

    /** Server-side online match settlement push event. */
    fun onServerSettled(delta: Long, standings: String) {
        if (delta > 0) {
            _balance.value = _balance.value + delta
            HistoryStore.addCoinTx(delta, "Online match winnings")
            HistoryStore.markCoinTxSynced(HistoryStore.coinTxs.firstOrNull()?.id ?: "")
            persist()
            NotifyCenter.banner(appCtx, "You won $delta $COIN_NAME! ($standings)")
        } else {
            NotifyCenter.banner(appCtx, if (delta < 0) "You lost ${-delta} $COIN_NAME" else "Match settled")
        }
    }

    // ------------------------------------------------------------------
    // Server API
    // ------------------------------------------------------------------

    /** Ask the server owner for coins (appears on the dashboard). */
    fun requestFromServer(amount: Long, note: String, cb: ((Boolean, String?) -> Unit)? = null) {
        thread(isDaemon = true) {
            var ok = false
            var err: String? = "server offline"
            try {
                if (ServerLink.ensureSession()) {
                    val r = ServerLink.apiPost(
                        "/api/coins/request",
                        JSONObject().put("deviceId", ServerLink.deviceId)
                            .put("playerName", ServerLink.playerName)
                            .put("amount", amount).put("note", note.take(200))
                    )
                    if (r != null && r.status == 200 && r.json().optBoolean("ok")) {
                        ok = true
                    } else {
                        err = r?.json()?.optString("error", "request failed") ?: "request failed"
                    }
                }
            } catch (e: Exception) {
                err = e.message
            }
            val msg = err
            cb?.invoke(ok, if (ok) null else msg)
        }
    }

    /** Push unsynced offline transactions, then adopt the server balance. */
    fun syncAndRefresh(cb: (() -> Unit)? = null) {
        if (busy) { cb?.invoke(); return }
        busy = true
        thread(isDaemon = true) {
            try {
                if (!ServerLink.ensureSession()) return@thread
                val unsynced = HistoryStore.unsyncedCoinTxs()
                if (unsynced.isNotEmpty()) {
                    val arr = JSONArray()
                    unsynced.forEach {
                        arr.put(JSONObject().put("id", it.id).put("ts", it.ts)
                            .put("amount", it.amount).put("reason", it.reason))
                    }
                    val r = ServerLink.apiPost(
                        "/api/coins/sync",
                        JSONObject().put("deviceId", ServerLink.deviceId).put("txs", arr)
                    )
                    if (r != null && r.status == 200 && r.json().optBoolean("ok")) {
                        unsynced.forEach { HistoryStore.markCoinTxSynced(it.id) }
                    }
                }
                val b = ServerLink.apiGet("/api/coins/balance?deviceId=" +
                    java.net.URLEncoder.encode(ServerLink.deviceId, "UTF-8"))
                if (b != null && b.status == 200 && b.json().optBoolean("ok")) {
                    val serverBalance = b.json().optLong("balance", _balance.value)
                    if (serverBalance != _balance.value) {
                        _balance.value = serverBalance
                        persist()
                    }
                }
            } catch (_: Exception) {
            } finally {
                busy = false
                cb?.invoke()
            }
        }
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    private fun load() {
        try {
            if (file.exists()) {
                val o = JSONObject(String(file.readBytes(), Charsets.UTF_8))
                _balance.value = o.optLong("balance", 0)
                val hadTx = o.optBoolean("initialized", false)
                if (!hadTx && _balance.value == 0L) {
                    // first ever launch: starter grant so offline coin play works
                    _balance.value = STARTER_GRANT
                    HistoryStore.addCoinTx(STARTER_GRANT, "Starter grant")
                    persist()
                }
            } else {
                _balance.value = STARTER_GRANT
                HistoryStore.addCoinTx(STARTER_GRANT, "Starter grant")
                persist()
            }
        } catch (_: Exception) {
            if (_balance.value == 0L) _balance.value = STARTER_GRANT
        }
    }

    private fun persist() {
        try {
            val tmp = File(appCtx.filesDir, "lusy_wallet.tmp")
            tmp.writeText(JSONObject().put("v", 1).put("balance", _balance.value).put("initialized", true).toString())
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }
}

package com.lusystem.game.ui

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lusystem.game.net.ServerLink
import com.lusystem.game.premium.ItemStore
import com.lusystem.game.premium.PremiumItem
import com.lusystem.game.premium.ThemeManager
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Premium shop: catalog from the owner's server (request items), inventory
 * (owned obj items with live apply / restart-needed states).
 */
class PremiumActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        refresh()
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(34, 50, 34, 40)
        }
        root.addView(TextView(this).apply {
            text = "Premium Shop"; setTextColor(Color.WHITE); textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, 16)
        })
        statusText = TextView(this).apply {
            setTextColor(Color.rgb(170, 176, 196)); textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        root.addView(statusText)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun refresh() {
        statusText.text = "Loading catalog from server..."
        thread(isDaemon = true) {
            val items: JSONArray? = ServerLink.catalog()
            runOnUiThread {
                list.removeAllViews()
                if (items == null) {
                    statusText.text = "Server offline — premium shop unavailable right now.\n" +
                        "The owner's LuSystem server publishes its link in the GitHub repo; it will reconnect automatically."
                    addRetryButton()
                } else {
                    statusText.text = "Catalog from LuSystem Server — request an item and the owner approves or gifts it to you instantly."
                    for (i in 0 until items.length()) addCatalogRow(items.getJSONObject(i))
                }
                addInventorySection()
            }
        }
    }

    private fun addRetryButton() {
        val b = Button(this).apply {
            text = "Retry"
            setOnClickListener {
                thread(isDaemon = true) {
                    ServerLink.discover()
                    runOnUiThread { refresh() }
                }
            }
        }
        list.addView(b)
    }

    private fun addCatalogRow(item: JSONObject) {
        val id = item.optString("itemId")
        val owned = ItemStore.byId(id) != null || item.optBoolean("owned")
        val requested = item.optBoolean("requested")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(Color.argb(30, 255, 255, 255))
        }
        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_gallery)
            layoutParams = LinearLayout.LayoutParams(110, 110)
        }
        // try loading owned icon
        ItemStore.byId(id)?.let {
            try { icon.setImageBitmap(BitmapFactory.decodeFile(it.iconFile.absolutePath)) } catch (_: Exception) {}
        }
        card.addView(icon)
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(TextView(this).apply {
            text = item.optString("name", id); setTextColor(Color.WHITE); textSize = 17f
        })
        mid.addView(TextView(this).apply {
            text = typeLabel(item.optString("type")) + "  •  " + item.optString("desc", "")
            setTextColor(Color.rgb(170, 176, 196)); textSize = 12f
        })
        card.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        when {
            owned -> card.addView(TextView(this).apply {
                text = "OWNED"; setTextColor(Color.rgb(120, 220, 160)); textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
            })
            requested -> card.addView(TextView(this).apply {
                text = "REQUESTED"; setTextColor(Color.rgb(255, 215, 64)); textSize = 13f
            })
            else -> card.addView(Button(this).apply {
                text = "Request"; textSize = 12f
                setOnClickListener {
                    isEnabled = false
                    thread(isDaemon = true) {
                        val ok = ServerLink.requestItem(id)
                        runOnUiThread {
                            text = if (ok) "REQUESTED" else "FAILED"
                            isEnabled = !ok
                        }
                    }
                }
            })
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = 12
        list.addView(card, lp)
    }

    private fun addInventorySection() {
        list.addView(TextView(this).apply {
            text = "My items"; setTextColor(Color.WHITE); textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 26, 0, 12)
        })
        val owned = ItemStore.items.value
        if (owned.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No premium items yet — received items appear here instantly."
                setTextColor(Color.rgb(170, 176, 196)); textSize = 13f
            })
            return
        }
        for (item in owned) addInventoryRow(item)
    }

    private fun addInventoryRow(item: PremiumItem) {
        val active = ThemeManager.current.slots[item.type] == item.id
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 14, 16, 14)
            setBackgroundColor(Color.argb(30, 255, 255, 255))
        }
        card.addView(ImageView(this).apply {
            try { setImageBitmap(BitmapFactory.decodeFile(item.iconFile.absolutePath)) } catch (_: Exception) {}
            layoutParams = LinearLayout.LayoutParams(96, 96)
        })
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(TextView(this).apply {
            text = item.name + if (item.pendingRestart) "  (restart needed)" else ""
            setTextColor(Color.WHITE); textSize = 15f
        })
        mid.addView(TextView(this).apply {
            text = typeLabel(item.type) + "  •  v${item.version}"
            setTextColor(Color.rgb(170, 176, 196)); textSize = 12f
        })
        card.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(Button(this).apply {
            text = if (active) "Active" else "Apply"
            textSize = 12f
            isEnabled = !active && item.hotApply
            setOnClickListener {
                ThemeManager.apply(item)
                refresh()
            }
        })
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = 10
        list.addView(card, lp)
    }

    private fun typeLabel(t: String) = when (t) {
        "board_theme" -> "Board theme"
        "token_skin" -> "Token skin"
        "dice_skin" -> "Dice skin"
        "effect_pack" -> "Effect pack"
        "sound_pack" -> "Sound pack"
        else -> t
    }
}

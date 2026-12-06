package com.wingdeck

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/** One roadmap line with how far along it is (0..1) and an optional live note. */
data class ProgressItem(val phase: String, val title: String, val fraction: Float, val status: String, val note: String)

object ProjectProgress {
    /** Reads assets/roadmap.json and fills in the live items from what's on this phone. */
    fun items(ctx: Context, cfg: Config): List<ProgressItem> {
        val json = runCatching { ctx.assets.open("roadmap.json").bufferedReader().readText() }.getOrNull()
            ?: return emptyList()
        val out = mutableListOf<ProgressItem>()
        val phases = JSONObject(json).getJSONArray("phases")
        for (i in 0 until phases.length()) {
            val ph = phases.getJSONObject(i)
            val name = ph.getString("name")
            val list = ph.getJSONArray("items")
            for (j in 0 until list.length()) {
                val it = list.getJSONObject(j)
                val title = it.getString("title")
                when (it.optString("auto")) {
                    "probe" -> {
                        val v = cfg.str("probeVerdict")
                        val note = when (v) {
                            "A" -> "Pass — own screen works over other apps"
                            "B" -> "Partial — overlay panel works (used for Launcher v2)"
                            "C" -> "Limited — small screen only while WingDeck is open"
                            "D" -> "Blocked"
                            else -> "Not recorded yet (run it from the PC window)"
                        }
                        out += ProgressItem(name, title, if (v.isNotEmpty()) 1f else 0f, if (v.isNotEmpty()) "done" else "next", note)
                    }
                    "calibration" -> {
                        val n = Posture.SWIVEL.count { cfg.isCalibrated(it) }
                        out += ProgressItem(name, title, n / 5f, if (n == 5) "done" else "active", "$n of 5 angles")
                    }
                    "coach" -> {
                        val n = cfg.coachDoneCount()
                        out += ProgressItem(name, title, n / 7f, if (n == 7) "done" else "active",
                            "$n of 7 · " + Posture.entries.joinToString(" ") { p -> (if (cfg.coachOk(p)) "✓" else "·") + p.symbol })
                    }
                    "learning" -> {
                        val n = cfg.totalLaunches()
                        out += ProgressItem(name, title, if (n >= 20) 1f else n / 20f, if (n >= 20) "done" else "active",
                            "$n app launches seen")
                    }
                    else -> {
                        val st = it.optString("status", "later")
                        out += ProgressItem(name, title, if (st == "done") 1f else if (st == "active") 0.5f else 0f, st, "")
                    }
                }
            }
        }
        return out
    }

    fun percent(items: List<ProgressItem>): Int =
        if (items.isEmpty()) 0 else (items.sumOf { it.fraction.toDouble() } * 100 / items.size).toInt()

    fun nextUp(items: List<ProgressItem>): ProgressItem? =
        items.firstOrNull { it.status == "active" || it.status == "next" }
}

/** Phone screen: overall progress, what's next, each roadmap item, and your saved likings. */
class ProgressActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val cfg = Config(this)
        val items = ProjectProgress.items(this, cfg)
        val pct = ProjectProgress.percent(items)
        val accent = Ui.accent(cfg)
        val pad = Ui.dp(this, 20)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.BLACK)
        }
        col.addView(Ui.text(this, "WingDeck project", 26f, Color.WHITE, bold = true))
        col.addView(Ui.text(this, "$pct% complete", 18f, accent, bold = true).apply { setPadding(0, Ui.dp(context, 6), 0, 0) })
        col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = pct
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 18)))
        ProjectProgress.nextUp(items)?.let {
            col.addView(Ui.text(this, "Next up: ${it.title}", 15f, 0xFFF2C94C.toInt()).apply {
                isSingleLine = false; setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
            })
        }

        var lastPhase = ""
        for (it in items) {
            if (it.phase != lastPhase) {
                lastPhase = it.phase
                col.addView(Ui.text(this, it.phase.uppercase(), 12f, 0xFF8B98A5.toInt(), bold = true).apply {
                    setPadding(0, Ui.dp(context, 18), 0, Ui.dp(context, 6))
                })
            }
            col.addView(row(it))
        }

        col.addView(Ui.text(this, "WHAT WINGDECK HAS LEARNED", 12f, 0xFF8B98A5.toInt(), bold = true).apply {
            setPadding(0, Ui.dp(context, 18), 0, Ui.dp(context, 6))
        })
        col.addView(TextView(this).apply {
            text = Coach.likings(cfg) + "\n\nRatings & tweaks saved on the phone: ${Feedback.all(context).size}"
            setTextColor(Color.LTGRAY); textSize = 15f
        })
        col.addView(Ui.text(this, "Close", 16f, accent, bold = true).apply {
            gravity = Gravity.CENTER
            val p = Ui.dp(context, 14); setPadding(p, p, p, p)
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14).toFloat(); setColor(0xFF1D2B38.toInt()) }
            isClickable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@ProgressActivity, 20)
        })
        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun row(it: ProgressItem): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 6))
        val (icon, color) = when {
            it.fraction >= 1f -> "✅" to Color.WHITE
            it.status == "active" -> "🟡" to Color.WHITE
            it.status == "next" -> "⏭" to Color.WHITE
            else -> "○" to 0xFF8B98A5.toInt()
        }
        addView(Ui.text(context, icon, 18f, color), LinearLayout.LayoutParams(Ui.dp(context, 36), LinearLayout.LayoutParams.WRAP_CONTENT))
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(context).apply { text = it.title; setTextColor(color); textSize = 16f })
        if (it.note.isNotEmpty()) texts.addView(TextView(context).apply {
            text = it.note; setTextColor(0xFF8B98A5.toInt()); textSize = 13f
        })
        addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
}

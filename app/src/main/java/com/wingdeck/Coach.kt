package com.wingdeck

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** What the coach needs from the home screen. */
interface CoachHost {
    fun rerender()
    fun currentPosture(): Posture
    fun recordAngle(p: Posture): Boolean
    fun openProgress()
}

/**
 * On-phone guide: walks through all 7 states, waits until the phone is actually held that way,
 * then asks 👍 / 👎. 👎 opens tap-to-tweak chips that change the layout live. Every answer is
 * saved (Feedback) and the settings you pick become the new defaults: that's the "learning".
 */
class Coach(private val ctx: Context, private val cfg: Config, private val host: CoachHost) {

    private enum class Phase { WAITING, RATING, TWEAKING, DONE }

    var visible = false
        private set
    private var step: Posture = Posture.CLOSED
    private var phase = Phase.WAITING
    private val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(ctx, 14)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(ctx, 18).toFloat()
            setColor(0xF2161A1F.toInt())
            setStroke(Ui.dp(ctx, 1), 0xFF2E3B47.toInt())
        }
        elevation = Ui.dp(ctx, 8).toFloat()
        isClickable = true // don't let taps fall through to the app grid
    }
    private val scroller = ScrollView(ctx).apply { addView(card); isFillViewport = false }

    fun start(fromStart: Boolean = false) {
        if (fromStart) cfg.resetCoach()
        visible = true
        step = Posture.entries.firstOrNull { !cfg.coachOk(it) } ?: Posture.CLOSED
        phase = if (cfg.coachDoneCount() >= Posture.entries.size && !fromStart) Phase.DONE else Phase.WAITING
        Feedback.log(ctx, "coach_start", null, "fromStart" to fromStart)
        if (phase == Phase.WAITING && host.currentPosture() == step) phase = Phase.RATING
        build()
    }

    fun close() {
        visible = false
        (scroller.parent as? ViewGroup)?.removeView(scroller)
        Feedback.log(ctx, "coach_close", step)
        host.rerender()
    }

    /** Re-attach the card on top of a freshly built home layout. */
    fun attach(frame: FrameLayout) {
        (scroller.parent as? ViewGroup)?.removeView(scroller)
        if (!visible) return
        val m = Ui.dp(ctx, 10)
        frame.addView(scroller, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ).apply { setMargins(m, m, m, m) })
    }

    fun onPosture(p: Posture) {
        if (!visible) return
        if (phase == Phase.WAITING && p == step) {
            card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Feedback.log(ctx, "reached", p)
            phase = Phase.RATING
        }
        build()
    }

    // ------------------------------------------------------------------ UI

    private fun build() {
        card.removeAllViews()
        val accent = Ui.accent(cfg)
        val n = Posture.entries.indexOf(step) + 1
        val done = cfg.coachDoneCount()
        if (phase != Phase.DONE) {
            card.addView(Ui.text(ctx, "COACH · step $n of 7 · $done signed off", 12f, 0xFF8B98A5.toInt(), bold = true))
            card.addView(Ui.text(ctx, "${step.symbol}  ${step.label}", 22f, accent, bold = true).apply {
                setPadding(0, Ui.dp(ctx, 2), 0, Ui.dp(ctx, 6))
            })
        }
        when (phase) {
            Phase.WAITING -> waiting()
            Phase.RATING -> rating()
            Phase.TWEAKING -> tweaking()
            Phase.DONE -> doneView()
        }
    }

    private fun waiting() {
        card.addView(body(HOW[step] ?: ""))
        val now = host.currentPosture()
        card.addView(Ui.text(ctx, "Right now: ${now.symbol}  ${now.label}", 14f, 0xFF8B98A5.toInt()).apply {
            setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 8))
        })
        card.addView(row(
            chip("Skip this one") { Feedback.log(ctx, "skip", step); next() },
            chip("Close coach") { close() },
        ))
    }

    private fun rating() {
        card.addView(body("This is the ${step.symbol} layout. How does it feel?"))
        card.addView(row(
            chip("👍  Love it", 0xFF1F3A2A.toInt(), 0xFF5FD38D.toInt()) {
                Feedback.log(ctx, "rating", step, "value" to "good")
                cfg.setCoachOk(step, true)
                next()
            },
            chip("👎  Change something", 0xFF3A1F22.toInt(), 0xFFFF8A8A.toInt()) {
                Feedback.log(ctx, "rating", step, "value" to "bad")
                phase = Phase.TWEAKING
                build()
            },
        ))
    }

    private fun tweaking() {
        card.addView(body("Tap to change it — the screen updates instantly. Tap 👍 when it's right."))
        val chips = mutableListOf<View>()
        chips += chip("Bigger text") { bump("textSize", +2, 12, 36) }
        chips += chip("Smaller text") { bump("textSize", -2, 12, 36) }
        chips += chip("More space") { bump("padding", +6, 0, 48) }
        chips += chip("Less space") { bump("padding", -6, 0, 48) }
        if (step != Posture.CLOSED) {
            chips += chip("More columns") { bump("columns", +1, 1, 8) }
            chips += chip("Fewer columns") { bump("columns", -1, 1, 8) }
        }
        if (step.swivelled) {
            chips += chip("Next small-screen panel") { cyclePanel() }
            chips += chip("Bigger small-screen buttons") { bump("deckButton", +12, 40, 140) }
            chips += chip("Smaller small-screen buttons") { bump("deckButton", -12, 40, 140) }
            chips += chip("Re-record this angle") {
                val ok = host.recordAngle(step)
                Feedback.log(ctx, "record_angle", step, "ok" to ok)
                toast(if (ok) "Angle saved" else "Hold it ${step.symbol} and try again")
            }
        }
        if (step == Posture.LEFT || step == Posture.RIGHT) {
            chips += chip("Move clock strip") { cycle("strip_${step.name}", listOf("start", "end", "none")) }
        }
        if (!step.swivelled) {
            chips += chip("Go sideways sooner") { bumpF("wideThreshold", -0.05f, 0.5f, 0.9f) }
            chips += chip("Go sideways later") { bumpF("wideThreshold", +0.05f, 0.5f, 0.9f) }
        }
        val grid = GridLayout(ctx).apply { columnCount = 2 }
        chips.forEach { v ->
            grid.addView(v, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
                val g = Ui.dp(ctx, 3); setMargins(g, g, g, g)
            })
        }
        card.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(row(
            chip("👍  Better now", 0xFF1F3A2A.toInt(), 0xFF5FD38D.toInt()) {
                Feedback.log(ctx, "rating", step, "value" to "good_after_tweak")
                cfg.setCoachOk(step, true)
                next()
            },
            chip("Reset tweaks") {
                cfg.resetLayout(); Feedback.log(ctx, "reset_tweaks", step); host.rerender()
            },
        ))
    }

    private fun doneView() {
        card.addView(Ui.text(ctx, "🎉  All 7 states signed off", 22f, 0xFF5FD38D.toInt(), bold = true))
        card.addView(body(likings()))
        card.addView(row(
            chip("Project progress") { host.openProgress() },
            chip("Start over") { start(fromStart = true) },
            chip("Close") { close() },
        ))
    }

    fun likings(): String = likings(cfg)

    private fun next() {
        val nextStep = Posture.entries.drop(Posture.entries.indexOf(step) + 1).firstOrNull { !cfg.coachOk(it) }
            ?: Posture.entries.firstOrNull { !cfg.coachOk(it) }
        if (nextStep == null) {
            phase = Phase.DONE
            Feedback.log(ctx, "coach_done", null, "likings" to likings())
        } else {
            step = nextStep
            phase = if (host.currentPosture() == step) Phase.RATING else Phase.WAITING
        }
        build()
    }

    // ------------------------------------------------------------------ tweaks

    private fun bump(key: String, delta: Int, min: Int, max: Int) {
        val from = cfg.int(key)
        val to = (from + delta).coerceIn(min, max)
        apply(key, from.toString(), to.toString())
    }

    private fun bumpF(key: String, delta: Float, min: Float, max: Float) {
        val from = cfg.float(key)
        val to = (from + delta).coerceIn(min, max)
        apply(key, from.toString(), String.format(java.util.Locale.US, "%.2f", to))
    }

    private fun cycle(key: String, options: List<String>) {
        val from = cfg.str(key)
        val to = options[(options.indexOf(from) + 1).mod(options.size)]
        apply(key, from, to)
    }

    private fun cyclePanel() {
        cycle("panel_${step.name}", PANELS)
        toast("Small screen: ${cfg.str("panel_${step.name}")}")
    }

    private fun apply(key: String, from: String, to: String) {
        if (from == to) { toast("That's the limit"); return }
        cfg.set(key, to)
        Feedback.log(ctx, "tweak", step, "key" to key, "from" to from, "to" to to)
        host.rerender()
    }

    // ------------------------------------------------------------------ widgets

    private fun body(s: String) = TextView(ctx).apply {
        text = s
        setTextColor(Color.WHITE)
        textSize = 16f
        setPadding(0, 0, 0, Ui.dp(ctx, 6))
    }

    private fun chip(label: String, bg: Int = 0xFF22272E.toInt(), fg: Int = Color.WHITE, onClick: () -> Unit) =
        TextView(ctx).apply {
            text = label
            setTextColor(fg)
            textSize = 15f
            gravity = Gravity.CENTER
            val ph = Ui.dp(ctx, 12); val pv = Ui.dp(ctx, 12)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply { cornerRadius = Ui.dp(ctx, 12).toFloat(); setColor(bg) }
            isClickable = true
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun row(vararg views: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, Ui.dp(ctx, 4), 0, 0)
        views.forEach { v ->
            addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                val g = Ui.dp(ctx, 3); setMargins(g, g, g, g)
            })
        }
    }

    private fun toast(msg: String) = android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()

    companion object {
        /** Plain-English summary of what you've chosen — what WingDeck has "learned". */
        fun likings(cfg: Config): String {
            val lines = mutableListOf<String>()
            lines += "Text size ${cfg.int("textSize")} · ${cfg.int("columns")} columns · spacing ${cfg.int("padding")}"
            lines += "Small screen: " + Posture.SWIVEL.joinToString("  ") { "${it.symbol} ${cfg.str("panel_${it.name}")}" }
            val total = cfg.totalLaunches()
            lines += if (total > 0) "Deck favourites learned from $total app launches"
                else "Deck favourites: will learn from the apps you open"
            return lines.joinToString("\n")
        }

        val PANELS = listOf("deck", "media", "nav", "toggles", "clock", "apps")
        val HOW = mapOf(
            Posture.CLOSED to "Close the phone and hold it upright, like a normal phone.",
            Posture.WIDE to "Keep it closed and turn it sideways, like you're watching a video.",
            Posture.T to "Swivel the screen open. Hold it upright: big screen on top, small one below.",
            Posture.INVERTED to "Still open — turn the whole phone upside down.",
            Posture.LEFT to "From T, rotate the whole phone a quarter turn to the LEFT.",
            Posture.RIGHT to "From T, rotate the whole phone a quarter turn to the RIGHT.",
            Posture.FLAT to "Lay the open phone flat on a table, screens facing up.",
        )
    }
}

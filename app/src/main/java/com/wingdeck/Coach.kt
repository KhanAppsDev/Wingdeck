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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** What the coach needs from the home screen. */
interface CoachHost {
    fun rerender()
    fun currentPosture(): Posture
    fun recordAngle(p: Posture): Boolean
    fun openProgress()
}

/**
 * On-phone guide through all 7 states. It waits until the phone is actually held that way,
 * then asks 👍 / 👎; 👎 opens tap-to-tweak chips that change the layout live.
 *
 * Two screens: when the phone is swivelled open, the whole coach lives on the 3.9" screen and
 * the big screen keeps only a one-line hint, so you judge the layout unobstructed. When closed,
 * it's a slim strip at the bottom with sideways-scrolling chips.
 */
class Coach(private val ctx: Context, private val cfg: Config, private val host: CoachHost) {

    private enum class Phase { WAITING, RATING, TWEAKING, DONE }

    var visible = false
        private set
    private var step: Posture = Posture.CLOSED
    private var phase = Phase.WAITING
    private var secondaryRoot: LinearLayout? = null

    private val mainCard = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(ctx, 12)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(ctx, 18).toFloat()
            setColor(0xF2161A1F.toInt())
            setStroke(Ui.dp(ctx, 1), 0xFF2E3B47.toInt())
        }
        elevation = Ui.dp(ctx, 8).toFloat()
        isClickable = true // taps on the card never fall through to the icons
    }

    // ------------------------------------------------------------------ lifecycle

    /** Always begins at step 1 and walks all 7 states in order. */
    fun start(fromStart: Boolean = false) {
        if (fromStart) cfg.resetCoach()
        visible = true
        step = Posture.entries.first()
        phase = if (host.currentPosture() == step) Phase.RATING else Phase.WAITING
        Feedback.log(ctx, "coach_start", null, "fromStart" to fromStart)
        build()
    }

    fun close() {
        visible = false
        (mainCard.parent as? ViewGroup)?.removeView(mainCard)
        Feedback.log(ctx, "coach_close", step)
        host.rerender()
    }

    /** True when the small screen should show the coach instead of its normal panel. */
    fun wantsSecondary() = visible && host.currentPosture().swivelled

    fun bindSecondary(root: LinearLayout) { secondaryRoot = root; build() }
    fun unbindSecondary() { secondaryRoot = null }

    /** Re-attach the main-screen card on top of a freshly built home layout. */
    fun attach(frame: FrameLayout) {
        (mainCard.parent as? ViewGroup)?.removeView(mainCard)
        if (!visible) return
        val m = Ui.dp(ctx, 10)
        frame.addView(mainCard, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ).apply { setMargins(m, m, m, m) })
        build()
    }

    fun onPosture(p: Posture) {
        if (!visible) return
        if (phase == Phase.WAITING && p == step) {
            mainCard.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Feedback.log(ctx, "reached", p)
            phase = Phase.RATING
        }
        build()
    }

    // ------------------------------------------------------------------ rendering

    private fun build() {
        if (!visible) return
        val sec = secondaryRoot
        if (sec != null && host.currentPosture().swivelled) {
            render(sec, compact = false)
            hint(mainCard)
        } else {
            render(mainCard, compact = true)
        }
    }

    /** Big screen while the coach is on the small one: a single unobtrusive line. */
    private fun hint(target: LinearLayout) {
        target.removeAllViews()
        val n = Posture.entries.indexOf(step) + 1
        val what = when (phase) {
            Phase.WAITING -> "hold it ${step.symbol}"
            Phase.RATING -> "rate this layout"
            Phase.TWEAKING -> "tweaking ${step.symbol}"
            Phase.DONE -> "all done 🎉"
        }
        target.addView(text(target.context, "Coach · step $n/7 · $what  →  controls on the small screen", 14f,
            Ui.accent(cfg), bold = true))
    }

    private fun render(t: LinearLayout, compact: Boolean) {
        t.removeAllViews()
        val c = t.context
        val accent = Ui.accent(cfg)
        val n = Posture.entries.indexOf(step) + 1
        if (phase != Phase.DONE) {
            t.addView(text(c, "COACH · step $n of 7 · ${cfg.coachDoneCount()} signed off", 11f, 0xFF8B98A5.toInt(), bold = true))
            t.addView(text(c, "${step.symbol}  ${step.label}", if (compact) 18f else 22f, accent, bold = true))
        }
        when (phase) {
            Phase.WAITING -> {
                t.addView(body(c, HOW[step] ?: "", compact))
                val now = host.currentPosture()
                t.addView(text(c, "Right now: ${now.symbol}  ${now.label}", 13f, 0xFF8B98A5.toInt()))
                t.addView(row(c, chip(c, "Skip this one") { Feedback.log(ctx, "skip", step); next() },
                    chip(c, "✕  Stop coach", 0xFF2A2A2A.toInt(), 0xFFFFB4B4.toInt()) { close() }))
            }
            Phase.RATING -> {
                t.addView(body(c, "This is the ${step.symbol} layout. How does it feel?", compact))
                t.addView(row(c,
                    chip(c, "👍  Love it", 0xFF1F3A2A.toInt(), 0xFF5FD38D.toInt()) {
                        Feedback.log(ctx, "rating", step, "value" to "good")
                        cfg.setCoachOk(step, true); next()
                    },
                    chip(c, "👎  Change something", 0xFF3A1F22.toInt(), 0xFFFF8A8A.toInt()) {
                        Feedback.log(ctx, "rating", step, "value" to "bad")
                        phase = Phase.TWEAKING; build()
                    }))
                t.addView(row(c, chip(c, "Skip") { Feedback.log(ctx, "skip", step); next() }, chip(c, "✕  Stop coach", 0xFF2A2A2A.toInt(), 0xFFFFB4B4.toInt()) { close() }))
            }
            Phase.TWEAKING -> {
                if (!compact) t.addView(body(c, "Tap to change it — the big screen updates instantly.", false))
                val chips = tweakChips(c)
                if (compact) {
                    // Closed phone: one sideways-scrolling row so the card stays small.
                    val strip = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                    chips.forEach { v ->
                        strip.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT).apply { val g = Ui.dp(c, 3); setMargins(g, g, g, g) })
                    }
                    t.addView(HorizontalScrollView(c).apply {
                        isHorizontalScrollBarEnabled = false
                        addView(strip)
                    })
                } else {
                    val grid = GridLayout(c).apply { columnCount = 2 }
                    chips.forEach { v ->
                        grid.addView(v, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED),
                            GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                            width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
                            val g = Ui.dp(c, 3); setMargins(g, g, g, g)
                        })
                    }
                    t.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                t.addView(row(c,
                    chip(c, "👍  Better now", 0xFF1F3A2A.toInt(), 0xFF5FD38D.toInt()) {
                        Feedback.log(ctx, "rating", step, "value" to "good_after_tweak")
                        cfg.setCoachOk(step, true); next()
                    },
                    chip(c, "Reset tweaks") {
                        cfg.resetLayout(); Feedback.log(ctx, "reset_tweaks", step); host.rerender()
                    },
                    chip(c, "✕  Stop coach", 0xFF2A2A2A.toInt(), 0xFFFFB4B4.toInt()) { close() }))
            }
            Phase.DONE -> {
                t.addView(text(c, "🎉  All 7 states signed off", 20f, 0xFF5FD38D.toInt(), bold = true))
                t.addView(body(c, likings(cfg), compact))
                t.addView(row(c, chip(c, "Project progress") { host.openProgress() },
                    chip(c, "Start over") { start(fromStart = true); host.rerender() },
                    chip(c, "Close") { close() }))
            }
        }
    }

    private fun tweakChips(c: Context): List<View> {
        val chips = mutableListOf<View>()
        val landscape = c.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val colKey = if (step.swivelled || landscape) "columns" else "columnsPortrait"
        chips += chip(c, "Bigger icons") { bump("iconSize", +6, 32, 96) }
        chips += chip(c, "Smaller icons") { bump("iconSize", -6, 32, 96) }
        chips += chip(c, "More columns") { bump(colKey, +1, 3, 10) }
        chips += chip(c, "Fewer columns") { bump(colKey, -1, 3, 10) }
        chips += chip(c, if (cfg.str("labels") == "off") "Show app names" else "Hide app names") {
            cycle("labels", listOf("on", "off"))
        }
        chips += chip(c, "More space") { bump("padding", +6, 0, 48) }
        chips += chip(c, "Less space") { bump("padding", -6, 0, 48) }
        if (step.swivelled) {
            chips += chip(c, "Next small-screen panel") { cycle("panel_${step.name}", PANELS) }
            chips += chip(c, "Bigger small-screen buttons") { bump("deckButton", +12, 40, 140) }
            chips += chip(c, "Smaller small-screen buttons") { bump("deckButton", -12, 40, 140) }
            chips += chip(c, "Re-record this angle") {
                val ok = host.recordAngle(step)
                Feedback.log(ctx, "record_angle", step, "ok" to ok)
                toast(if (ok) "Angle saved" else "Hold it ${step.symbol} and try again")
            }
        }
        if (step == Posture.LEFT || step == Posture.RIGHT) {
            chips += chip(c, "Move clock strip") { cycle("strip_${step.name}", listOf("start", "end", "none")) }
        }
        if (!step.swivelled) {
            chips += chip(c, "Go sideways sooner") { bumpF("wideThreshold", -0.05f, 0.5f, 0.9f) }
            chips += chip(c, "Go sideways later") { bumpF("wideThreshold", +0.05f, 0.5f, 0.9f) }
        }
        return chips
    }

    fun likings(): String = likings(cfg)

    private fun next() {
        val i = Posture.entries.indexOf(step) + 1
        if (i >= Posture.entries.size) {
            phase = Phase.DONE
            Feedback.log(ctx, "coach_done", null, "likings" to likings())
        } else {
            step = Posture.entries[i]
            phase = if (host.currentPosture() == step) Phase.RATING else Phase.WAITING
        }
        build()
    }

    // ------------------------------------------------------------------ tweaks

    private fun bump(key: String, delta: Int, min: Int, max: Int) {
        val from = cfg.int(key)
        apply(key, from.toString(), (from + delta).coerceIn(min, max).toString())
    }

    private fun bumpF(key: String, delta: Float, min: Float, max: Float) {
        val from = cfg.float(key)
        apply(key, from.toString(), String.format(java.util.Locale.US, "%.2f", (from + delta).coerceIn(min, max)))
    }

    private fun cycle(key: String, options: List<String>) {
        val from = cfg.str(key)
        apply(key, from, options[(options.indexOf(from) + 1).mod(options.size)])
    }

    private fun apply(key: String, from: String, to: String) {
        if (from == to) { toast("That's the limit"); return }
        cfg.set(key, to)
        Feedback.log(ctx, "tweak", step, "key" to key, "from" to from, "to" to to)
        host.rerender()
        build()
    }

    // ------------------------------------------------------------------ widgets (built in the target screen's context)

    private fun text(c: Context, s: String, sp: Float, color: Int, bold: Boolean = false) =
        Ui.text(c, s, sp, color, bold).apply { setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 2)) }

    private fun body(c: Context, s: String, compact: Boolean) = TextView(c).apply {
        text = s
        setTextColor(Color.WHITE)
        textSize = if (compact) 15f else 17f
        setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 6))
    }

    private fun chip(c: Context, label: String, bg: Int = 0xFF22272E.toInt(), fg: Int = Color.WHITE, onClick: () -> Unit) =
        TextView(c).apply {
            text = label
            setTextColor(fg)
            textSize = 15f
            gravity = Gravity.CENTER
            val ph = Ui.dp(c, 14); val pv = Ui.dp(c, 11)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply { cornerRadius = Ui.dp(c, 12).toFloat(); setColor(bg) }
            isClickable = true
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun row(c: Context, vararg views: View) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, Ui.dp(c, 4), 0, 0)
        views.forEach { v ->
            addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                val g = Ui.dp(c, 3); setMargins(g, g, g, g)
            })
        }
    }

    private fun toast(msg: String) = android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()

    companion object {
        /** Plain-English summary of what you've chosen — what WingDeck has "learned". */
        fun likings(cfg: Config): String {
            val lines = mutableListOf<String>()
            lines += "Icons ${cfg.int("iconSize")}dp · ${cfg.int("columnsPortrait")} columns upright, " +
                "${cfg.int("columns")} sideways · names ${cfg.str("labels")} · spacing ${cfg.int("padding")}"
            lines += "Small screen: " + Posture.SWIVEL.joinToString("  ") { "${it.symbol} ${cfg.str("panel_${it.name}")}" }
            val total = cfg.totalLaunches()
            lines += if (total > 0) "Home & deck apps learned from $total app launches"
                else "Home & deck apps: will learn from the apps you open"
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

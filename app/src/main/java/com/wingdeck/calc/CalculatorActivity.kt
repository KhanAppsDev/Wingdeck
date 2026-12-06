package com.wingdeck.calc

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.wingdeck.Config
import com.wingdeck.Feedback
import com.wingdeck.Posture
import com.wingdeck.PostureEngine
import com.wingdeck.Ui

/** Draws a view on the 3.9" screen as an overlay (the method the second-screen test proved). */
class SecondScreen(private val owner: Context) {
    private var view: View? = null
    private var wm: WindowManager? = null

    fun show(display: Display, build: (Context) -> View): Boolean {
        dismiss()
        return try {
            val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            val c = owner.createDisplayContext(display).let {
                if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(type, null) else it
            }
            val m = c.getSystemService(WindowManager::class.java)
            val v = build(c)
            m.addView(v, WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
            view = v; wm = m
            true
        } catch (e: Exception) {
            Log.w(PostureEngine.TAG, "WDCALC second screen failed ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    fun dismiss() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null
    }
}

/**
 * WingCalc: the first app built on the 7 postures.
 *   |  closed upright   → display + standard keypad
 *   ▭  closed sideways  → display + scientific and standard keypads side by side
 *   T ⊥ -  open         → big screen: display + history · small screen: full keypad
 *   ⊢ ⊣  open, turned   → big screen: display + standard keypad · small screen: scientific keys + history
 */
class CalculatorActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var engine: PostureEngine
    private lateinit var second: SecondScreen
    private var posture = Posture.CLOSED
    private var started = false

    private var expr = ""
    private var deg = true
    private var justEvaluated = false
    private val history = ArrayList<Pair<String, String>>()

    private val exprViews = ArrayList<TextView>()
    private val resultViews = ArrayList<TextView>()
    private val historyBoxes = ArrayList<LinearLayout>()
    private val degKeys = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        second = SecondScreen(this)
        getSharedPreferences("wingcalc", MODE_PRIVATE).getString("history", "").orEmpty().lines().forEach { line ->
            val parts = line.split("\t")
            if (parts.size == 2) history.add(parts[0] to parts[1])
        }
        engine = PostureEngine(this, cfg) { p, _, _ ->
            posture = p
            Log.i(PostureEngine.TAG, "WDCALC posture=${p.name}")
            render()
        }
        engine.start()
        render()
    }

    override fun onStart() { super.onStart(); started = true; engine.setActive(true); render() }
    override fun onStop() { super.onStop(); started = false; engine.setActive(false); second.dismiss() }
    override fun onDestroy() { engine.stop(); second.dismiss(); super.onDestroy() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); render() }

    // ------------------------------------------------------------------ layout per posture

    private fun render() {
        exprViews.clear(); resultViews.clear(); historyBoxes.clear(); degKeys.clear()
        val sec = engine.secondaryDisplay()
        val two = started && posture.swivelled && sec != null && sec.state == Display.STATE_ON &&
            Settings.canDrawOverlays(this)
        val side = posture == Posture.LEFT || posture == Posture.RIGHT
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val pad = Ui.dp(this, 12)
        var where = ""

        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.BLACK)
        }
        if (two && sec != null && !side) {
            where = "keypad is on the small screen"
            main.addView(display(this, 56f), lp(0, 1.2f))
            main.addView(historyBox(this), lp(0, 1f))
            second.show(sec) { c ->
                column(c).apply {
                    addView(pad(c, SCI), lp(0, 3f))
                    addView(pad(c, STD), lp(0, 5f))
                }
            }
        } else if (two && sec != null) {
            where = "more keys and history on the small screen"
            main.addView(display(this, 44f), lp(0, 1f))
            main.addView(pad(this, STD), lp(0, 2.2f))
            second.show(sec) { c ->
                column(c).apply {
                    addView(pad(c, SCI), lp(0, 3f))
                    addView(historyBox(c), lp(0, 3f))
                }
            }
        } else {
            second.dismiss()
            if (landscape) {
                main.addView(display(this, 36f), lp(0, 1f))
                main.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(pad(context, SCI), LinearLayout.LayoutParams(0, MATCH, 1f))
                    addView(pad(context, STD), LinearLayout.LayoutParams(0, MATCH, 1.4f))
                }, lp(0, 2.4f))
            } else {
                main.addView(display(this, 48f), lp(0, 1.2f))
                main.addView(pad(this, SCI), lp(0, 1.1f))
                main.addView(pad(this, STD), lp(0, 2.6f))
            }
        }
        main.addView(Ui.text(this, "WingCalc · ${posture.symbol} ${posture.label}" + (if (where.isEmpty()) "" else " · $where"),
            12f, 0xFF8B98A5.toInt()), 0)
        setContentView(main)
        refresh()
    }

    private fun column(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(c, 8); setPadding(p, p, p, p)
        setBackgroundColor(Color.BLACK)
    }

    private fun lp(h: Int, weight: Float) = LinearLayout.LayoutParams(MATCH, h, weight)

    private fun display(c: Context, sp: Float): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.BOTTOM or Gravity.END
        val e = TextView(c).apply {
            setTextColor(Color.WHITE); textSize = sp; gravity = Gravity.END
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.START
        }
        val r = TextView(c).apply { setTextColor(Ui.accent(cfg)); textSize = sp * 0.5f; gravity = Gravity.END; maxLines = 1 }
        addView(e, LinearLayout.LayoutParams(MATCH, WRAP)); addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
        exprViews.add(e); resultViews.add(r)
    }

    private fun historyBox(c: Context): View {
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        historyBoxes.add(box)
        return ScrollView(c).apply { addView(box) }
    }

    private fun pad(c: Context, rows: List<List<String>>): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        for (row in rows) {
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                for (k in row) {
                    addView(keyView(c, k), LinearLayout.LayoutParams(0, MATCH, 1f).apply {
                        val g = Ui.dp(c, 3); setMargins(g, g, g, g)
                    })
                }
            }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
    }

    private fun keyView(c: Context, k: String): View {
        val accent = Ui.accent(cfg)
        val (bg, fg) = when {
            k == "=" -> accent to Color.BLACK
            k == "C" || k == "⌫" -> 0xFF3A1F22.toInt() to 0xFFFF8A8A.toInt()
            k in OPERATORS -> 0xFF1D2B38.toInt() to accent
            k.first().isDigit() || k == "." -> 0xFF22272E.toInt() to Color.WHITE
            else -> 0xFF171A1E.toInt() to 0xFFB8C4D0.toInt()
        }
        return TextView(c).apply {
            text = k
            setTextColor(fg)
            textSize = if (k.length > 1) 17f else 24f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = Ui.dp(c, 14).toFloat(); setColor(bg) }
            isClickable = true
            if (k == "DEG") degKeys.add(this)
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                key(k)
            }
        }
    }

    // ------------------------------------------------------------------ keys

    private fun key(k: String) {
        when (k) {
            "C" -> { expr = ""; justEvaluated = false }
            "⌫" -> {
                val fn = FUNCTIONS.firstOrNull { expr.endsWith("$it(") }
                expr = if (fn != null) expr.dropLast(fn.length + 1) else expr.dropLast(1)
                justEvaluated = false
            }
            "=" -> {
                if (expr.isEmpty()) return
                try {
                    val r = Calc.format(Calc.eval(expr, deg))
                    history.add(0, expr to r)
                    while (history.size > 30) history.removeAt(history.size - 1)
                    getSharedPreferences("wingcalc", MODE_PRIVATE).edit()
                        .putString("history", history.joinToString("\n") { "${it.first}\t${it.second}" }).apply()
                    Feedback.log(this, "calc", posture, "expr" to expr, "result" to r)
                    expr = r
                    justEvaluated = true
                } catch (e: Exception) {
                    Toast.makeText(this, "Can't work that out", Toast.LENGTH_SHORT).show()
                }
            }
            "DEG" -> deg = !deg
            "Ans" -> append(history.firstOrNull()?.second ?: "")
            in FUNCTIONS -> append("$k(")
            else -> append(k)
        }
        refresh()
    }

    private fun append(s: String) {
        if (s.isEmpty()) return
        // After "=", a number or function starts a new sum; an operator continues from the result.
        if (justEvaluated && s !in OPERATORS && s != "%") expr = ""
        justEvaluated = false
        expr += s
    }

    private fun refresh() {
        val preview = if (expr.isEmpty() || justEvaluated) "" else
            runCatching { "= " + Calc.format(Calc.eval(expr, deg)) }.getOrDefault("")
        exprViews.forEach { it.text = expr.ifEmpty { "0" } }
        resultViews.forEach { it.text = preview }
        degKeys.forEach { it.text = if (deg) "DEG" else "RAD" }
        historyBoxes.forEach { box ->
            box.removeAllViews()
            if (history.isEmpty()) box.addView(Ui.text(box.context, "History appears here", 14f, 0xFF5A6570.toInt()))
            for ((e, r) in history) {
                box.addView(TextView(box.context).apply {
                    text = "$e = $r"
                    setTextColor(0xFFB8C4D0.toInt()); textSize = 17f
                    val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                    isClickable = true
                    setOnClickListener { append(r); refresh() }
                })
            }
        }
    }

    companion object {
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        val FUNCTIONS = listOf("sin", "cos", "tan", "ln", "log", "√")
        val OPERATORS = listOf("+", "−", "×", "÷", "^")
        val STD = listOf(
            listOf("C", "(", ")", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"),
            listOf("1", "2", "3", "+"),
            listOf("0", ".", "⌫", "="),
        )
        val SCI = listOf(
            listOf("sin", "cos", "tan", "DEG"),
            listOf("ln", "log", "√", "^"),
            listOf("π", "e", "%", "Ans"),
        )
    }
}

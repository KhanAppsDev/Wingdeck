package com.wingdeck.probe

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The thing being tested: an independent WingDeck screen living on the 3.9" display.
 * Every lifecycle change and every tap is logged, so the PC runner can tell whether it
 * stayed visible and interactive while another app ran on the main screen.
 */
class DeckActivity : Activity() {

    private var taps = 0
    private val bornAt = SystemClock.elapsedRealtime()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") val d = windowManager.defaultDisplay
        log("created display=${d.displayId} name=${d.name.replace(' ', '_')}")

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.BLACK)
        }
        root.addView(text("WingDeck · second-screen test", 18f, 0xFF7FD1FF.toInt(), bold = true))
        status = text("", 15f, Color.LTGRAY)
        root.addView(status)
        root.addView(button("TAP ME", 0xFF1E3A4A.toInt()) {
            taps++
            log("tap count=$taps")
            refresh()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(140)).apply { topMargin = dp(16) })
        root.addView(button("Close test", 0xFF222222.toInt()) { log("closed_by_user"); finish() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(12) })
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        @Suppress("DEPRECATION") val d = windowManager.defaultDisplay
        val alive = (SystemClock.elapsedRealtime() - bornAt) / 1000
        status.text = "Display ${d.displayId} · taps: $taps · alive ${alive}s"
    }

    override fun onStart() { super.onStart(); log("lifecycle=start") }
    override fun onResume() { super.onResume(); log("lifecycle=resume"); refresh() }
    override fun onPause() { log("lifecycle=pause"); super.onPause() }
    override fun onStop() { log("lifecycle=stop"); super.onStop() }
    override fun onDestroy() { log("lifecycle=destroy"); super.onDestroy() }
    override fun onTopResumedActivityChanged(isTop: Boolean) {
        super.onTopResumedActivityChanged(isTop); log("top_resumed=$isTop")
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus); log("focus=$hasFocus")
    }

    @Deprecated("Keep the test screen up unless closed explicitly")
    override fun onBackPressed() { log("back_ignored") }

    private fun log(msg: String) = Log.i(ProbeActivity.TAG, "WDDECK $msg")

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(label: String, bg: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(bg) }
        isClickable = true
        setOnClickListener { v: View -> v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); onClick() }
    }
}

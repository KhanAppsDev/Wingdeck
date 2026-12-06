package com.wingdeck

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView

/** Tiny view helpers so the whole UI stays framework-only and allocation-light. */
object Ui {
    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun accent(cfg: Config): Int = try { Color.parseColor(cfg.str("accent")) } catch (e: Exception) { 0xFF7FD1FF.toInt() }

    fun text(ctx: Context, s: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

    fun clock(ctx: Context, sp: Float, color: Int = Color.WHITE): TextClock = TextClock(ctx).apply {
        format12Hour = "h:mm"
        format24Hour = "HH:mm"
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    fun date(ctx: Context, sp: Float, color: Int): TextClock = TextClock(ctx).apply {
        format12Hour = "EEE d MMM"
        format24Hour = "EEE d MMM"
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    fun button(ctx: Context, cfg: Config, label: String, onClick: () -> Unit): TextView =
        text(ctx, label, cfg.int("deckText").toFloat()).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 14).toFloat()
                setColor(0xFF1A1A1A.toInt())
                setStroke(dp(ctx, 1), 0xFF333333.toInt())
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    /** A row of equal-width buttons. */
    fun row(ctx: Context, cfg: Config, vararg items: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            val h = dp(ctx, cfg.int("deckButton"))
            val gap = dp(ctx, 6)
            items.forEach { (label, action) ->
                addView(button(ctx, cfg, label, action), LinearLayout.LayoutParams(0, h, 1f).apply {
                    setMargins(gap, gap, gap, gap)
                })
            }
        }

    fun vertical(ctx: Context, padding: Int = 0): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
    }

    /** Touch feedback for icon tiles: a soft white ripple in a rounded shape. */
    fun ripple(ctx: Context): android.graphics.drawable.Drawable = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
        GradientDrawable().apply { cornerRadius = dp(ctx, 16).toFloat(); setColor(Color.WHITE) })

    val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    fun View.gone() { visibility = View.GONE }
}

/** `"Label" does { ... }` — explicit Pair type so deck lambdas always coerce to () -> Unit. */
infix fun String.does(action: () -> Unit): Pair<String, () -> Unit> = Pair(this, action)

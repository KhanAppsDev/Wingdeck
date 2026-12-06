package com.wingdeck

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Callbacks from icons, the dock and the drawer back to the home screen. */
interface IconHost {
    fun launch(app: AppEntry)
    fun showAppMenu(anchor: View, app: AppEntry)
}

object Icons {
    /** One app tile: icon with an optional label underneath (shadowed so it reads on any wallpaper). */
    fun cell(ctx: Context, cfg: Config, app: AppEntry, host: IconHost, labelOverride: Boolean? = null): View {
        val size = Ui.dp(ctx, cfg.int("iconSize").coerceIn(32, 96))
        val showLabel = labelOverride ?: (cfg.str("labels") != "off")
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val p = Ui.dp(ctx, 6)
            setPadding(p, p, p, p)
            addView(ImageView(ctx).apply {
                setImageDrawable(app.icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
            }, LinearLayout.LayoutParams(size, size))
            if (showLabel) addView(TextView(ctx).apply {
                text = app.label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setShadowLayer(6f, 0f, 1.5f, 0xCC000000.toInt())
                setPadding(0, Ui.dp(ctx, 4), 0, 0)
            }, LinearLayout.LayoutParams(size + Ui.dp(ctx, 24), ViewGroup.LayoutParams.WRAP_CONTENT))
            isClickable = true
            isLongClickable = true
            background = Ui.ripple(ctx)
            setOnClickListener { host.launch(app) }
            setOnLongClickListener { v -> v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); host.showAppMenu(v, app); true }
        }
    }

    /** GridView adapter of icon tiles. */
    class Adapter(private val ctx: Context, private val cfg: Config, private val host: IconHost,
                  var items: List<AppEntry>) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            cell(ctx, cfg, items[position], host)
    }

    fun grid(ctx: Context, cfg: Config, host: IconHost, items: List<AppEntry>, columns: Int): GridView =
        GridView(ctx).apply {
            numColumns = columns
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = Ui.dp(ctx, 6)
            isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_NEVER
            adapter = Adapter(ctx, cfg, host, items)
        }

    /** Frosted dock bar holding up to 5 icons (no labels, Nova-style). */
    fun dock(ctx: Context, cfg: Config, host: IconHost, items: List<AppEntry>, vertical: Boolean = false): View =
        LinearLayout(ctx).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val p = Ui.dp(ctx, 6)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = Ui.dp(ctx, 26).toFloat()
                setColor(0x33FFFFFF)
            }
            items.take(5).forEach { app ->
                addView(cell(ctx, cfg, app, host, labelOverride = false),
                    if (vertical) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)
                    else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
}

/**
 * Root of the home screen. Watches every touch (without stealing it) for an upward fling,
 * which opens the app drawer, like swiping up in Nova.
 */
class HomeFrame(ctx: Context, private val onSwipeUp: () -> Unit, private val onSwipeDown: () -> Unit) : FrameLayout(ctx) {
    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val dy = e2.y - (e1?.y ?: e2.y)
            if (abs(vy) > 1200 && abs(dy) > abs(e2.x - (e1?.x ?: e2.x))) {
                if (dy < -Ui.dp(context, 60)) onSwipeUp() else if (dy > Ui.dp(context, 60)) onSwipeDown()
                return true
            }
            return false
        }
    })

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        detector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }
}

/** Full-screen app drawer: search box on top, every app below, slides up over the home screen. */
class AppDrawer(private val ctx: Context, private val cfg: Config, private val host: IconHost) {
    var isOpen = false
        private set
    private var all: List<AppEntry> = emptyList()
    private lateinit var adapter: Icons.Adapter
    private lateinit var search: EditText
    val view: FrameLayout = FrameLayout(ctx).apply {
        setBackgroundColor(0xE6101214.toInt())
        visibility = View.GONE
        isClickable = true
    }

    fun build(apps: List<AppEntry>, columns: Int) {
        all = apps
        view.removeAllViews()
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(ctx, 16)
            setPadding(p, Ui.dp(ctx, 28), p, p)
        }
        search = EditText(ctx).apply {
            hint = "Search apps"
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            isSingleLine = true
            val ph = Ui.dp(ctx, 18); val pv = Ui.dp(ctx, 12)
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply { cornerRadius = Ui.dp(ctx, 24).toFloat(); setColor(0x26FFFFFF) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter(s?.toString().orEmpty()) }
            })
            setOnEditorActionListener { _, _, _ ->
                adapter.items.firstOrNull()?.let { host.launch(it) }; true
            }
        }
        col.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val grid = Icons.grid(ctx, cfg, host, apps, columns)
        adapter = grid.adapter as Icons.Adapter
        col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = Ui.dp(ctx, 14)
        })
        view.addView(col)
    }

    private fun filter(q: String) {
        val t = q.trim().lowercase()
        adapter.items = if (t.isEmpty()) all else all.filter { it.label.lowercase().contains(t) }
            .sortedBy { if (it.label.lowercase().startsWith(t)) 0 else 1 }
        adapter.notifyDataSetChanged()
    }

    fun open(focusSearch: Boolean = false) {
        if (isOpen) return
        isOpen = true
        view.visibility = View.VISIBLE
        view.translationY = view.height.toFloat().coerceAtLeast(Ui.dp(ctx, 400).toFloat())
        view.alpha = 0.6f
        view.animate().translationY(0f).alpha(1f).setDuration(220).start()
        if (focusSearch) {
            search.requestFocus()
            ctx.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        ctx.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        search.setText("")
        view.animate().translationY(view.height.toFloat()).alpha(0.6f).setDuration(180)
            .withEndAction { view.visibility = View.GONE }.start()
    }
}

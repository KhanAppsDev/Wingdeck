package info.plateaukao.einkbro.wing

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import info.plateaukao.einkbro.browser.BrowserController

/**
 * WingDeck addition: when the LG Wing is swivelled open, the 3.9" second screen becomes a
 * browser control deck (navigation, tabs, paging, reading tools), so the big screen is all page.
 * Drawn as an overlay on the second display; needs the "display over other apps" permission.
 */
class WingPanel(private val activity: Activity, private val c: BrowserController) : DisplayManager.DisplayListener {

    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var wm: WindowManager? = null
    private var view: View? = null
    private var titleView: TextView? = null
    private var title = ""
    private var active = false

    fun start() {
        if (active) return
        active = true
        dm.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        if (!active) return
        active = false
        dm.unregisterDisplayListener(this)
        dismiss()
    }

    fun setTitle(t: String?) {
        title = t.orEmpty()
        titleView?.text = title
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()

    private fun update() {
        val second = dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON }
        if (!active || second == null || !Settings.canDrawOverlays(activity)) { dismiss(); return }
        if (view == null) show(second)
    }

    private fun dismiss() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null
        titleView = null
    }

    private fun show(display: Display) {
        try {
            val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            val ctx = activity.createDisplayContext(display).let {
                if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(type, null) else it
            }
            val m = ctx.getSystemService(WindowManager::class.java)
            val v = build(ctx)
            m.addView(v, WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
            wm = m
            view = v
        } catch (e: Exception) {
            Log.w("WingDeck", "WDBROWSER panel failed ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun dp(ctx: Context, v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun build(ctx: Context): View {
        val rows: List<List<Pair<String, () -> Unit>>> = listOf(
            listOf("◀ Back" to { c.handleBackKey() }, "Forward ▶" to { c.goForward() }, "⟳ Reload" to { c.refreshAction() }),
            listOf("◀ Tab" to { c.gotoLeftTab() }, "Tabs" to { c.showOverview() }, "Tab ▶" to { c.gotoRightTab() }),
            listOf("＋ New tab" to { c.newATab() }, "✕ Close tab" to { c.removeAlbum() }, "Address" to { c.focusOnInput() }),
            listOf("Page ▲" to { c.pageUp() }, "Top" to { c.jumpToTop() }, "Page ▼" to { c.pageDown() }),
            listOf("Find" to { c.showSearchPanel() }, "Reader" to { c.toggleReaderMode() }, "Full screen" to { c.toggleFullscreen() }),
            listOf("A −" to { c.decreaseFontSize() }, "A ＋" to { c.increaseFontSize() }, "Bookmarks" to { c.openBookmarkPage() }),
            listOf("★ Save" to { c.saveBookmark() }, "History" to { c.openHistoryPage() }, "Menu" to { c.showMenuDialog() }),
        )
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            val p = dp(ctx, 8); setPadding(p, p, p, p)
        }
        titleView = TextView(ctx).apply {
            text = title
            setTextColor(0xFF7FD1FF.toInt())
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            val p = dp(ctx, 6); setPadding(p, p, p, p)
        }
        root.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        for ((i, row) in rows.withIndex()) {
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((label, action) in row) {
                line.addView(TextView(ctx).apply {
                    text = label
                    setTextColor(if (i == 0) 0xFF7FD1FF.toInt() else Color.WHITE)
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(ctx, 14).toFloat()
                        setColor(if (i == 0) 0xFF1D2B38.toInt() else 0xFF22272E.toInt())
                    }
                    isClickable = true
                    setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        runCatching { action() }.onFailure { Log.w("WingDeck", "WDBROWSER action failed", it) }
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    val g = dp(ctx, 3); setMargins(g, g, g, g)
                })
            }
            root.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        return root
    }
}

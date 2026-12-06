package com.wingdeck

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** What the deck can ask the main activity to do. */
interface DeckActions {
    fun launch(app: AppEntry)
    fun mediaKey(code: Int)
    fun volume(up: Boolean)
    fun toggleTorch(): Boolean
    fun torchOn(): Boolean
    fun openPanel(action: String)
    fun goHome()
    fun toast(msg: String)
    fun hideDeck()
}

/**
 * Content for the 3.9" screen, drawn as a "display over other apps" window. (The Wing's second
 * display rejects Android's Presentation windows, but the second-screen test showed overlays work,
 * and they stay visible while another app runs on the big screen.)
 */
class SecondaryPresentation(
    owner: Context,
    private val targetDisplay: Display,
    private val panel: String,
    private val cfg: Config,
    private val apps: List<AppEntry>,
    private val actions: DeckActions,
    /** For panel "coach": the coach builds its controls into this screen. */
    private val coachBinder: ((LinearLayout) -> Unit)? = null,
) {
    private val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    val context: Context = owner.createDisplayContext(targetDisplay).let {
        if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(type, null) else it
    }
    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private var view: View? = null

    val panelName get() = panel
    val display get() = targetDisplay
    val isShowing get() = view != null

    fun show() {
        val pad = Ui.dp(context, cfg.int("padding"))
        val root = Ui.vertical(context, pad).apply { setBackgroundColor(Color.BLACK) }
        when (panel) {
            "coach" -> coachBinder?.invoke(root)
            "media" -> media(root)
            "nav" -> nav(root)
            "toggles" -> toggles(root)
            "clock" -> clock(root, withMedia = true)
            "clockOnly" -> clock(root, withMedia = false)
            "apps" -> appsGrid(root, rows = 4)
            else -> { media(root); appsGrid(root, rows = 2) } // "deck"
        }
        if (panel != "coach" && panel != "clockOnly") {
            root.addView(Ui.text(context, "Hide deck", 13f, 0xFF8B98A5.toInt()).apply {
                gravity = Gravity.CENTER
                val p = Ui.dp(context, 10); setPadding(p, p, p, p)
                isClickable = true
                setOnClickListener { actions.hideDeck() }
            }, Ui.lp())
        }
        val v = ScrollView(context).apply { isFillViewport = true; setBackgroundColor(Color.BLACK); addView(root) }
        wm.addView(v, WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
        view = v
    }

    fun dismiss() {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    private fun media(root: LinearLayout) {
        root.addView(Ui.row(context, cfg,
            "⏮" does { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
            "⏯" does { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
            "⏭" does { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) },
        ))
        root.addView(Ui.row(context, cfg,
            "Vol −" does { actions.volume(false) },
            "Vol +" does { actions.volume(true) },
        ))
    }

    private fun nav(root: LinearLayout) {
        fun global(action: Int, name: String) {
            if (!DeckAccessibilityService.global(action))
                actions.toast("Enable WingDeck in Accessibility settings for $name")
        }
        root.addView(Ui.row(context, cfg,
            "Back" does { global(AccessibilityService.GLOBAL_ACTION_BACK, "Back") },
            "Home" does { actions.goHome() },
            "Recents" does { global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents") },
        ))
        root.addView(Ui.row(context, cfg,
            "Notifs" does { global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications") },
            "⏯" does { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
        ))
        root.addView(Ui.row(context, cfg,
            "Vol −" does { actions.volume(false) },
            "Vol +" does { actions.volume(true) },
        ))
    }

    private fun toggles(root: LinearLayout) {
        lateinit var torchRow: LinearLayout
        fun torchLabel() = if (actions.torchOn()) "Torch ●" else "Torch ○"
        torchRow = Ui.row(context, cfg,
            torchLabel() does {
                actions.toggleTorch()
                (torchRow.getChildAt(0) as? android.widget.TextView)?.text = torchLabel()
            },
            "Wi-Fi" does { actions.openPanel(android.provider.Settings.Panel.ACTION_WIFI) },
        )
        root.addView(torchRow)
        root.addView(Ui.row(context, cfg,
            "Internet" does { actions.openPanel(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY) },
            "Volume" does { actions.openPanel(android.provider.Settings.Panel.ACTION_VOLUME) },
        ))
        root.addView(Ui.row(context, cfg,
            "⏯" does { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
            "Settings" does { actions.openPanel(android.provider.Settings.ACTION_SETTINGS) },
        ))
    }

    private fun clock(root: LinearLayout, withMedia: Boolean) {
        root.gravity = Gravity.CENTER
        root.addView(Ui.clock(context, 72f).apply { gravity = Gravity.CENTER }, Ui.lp())
        root.addView(Ui.date(context, 20f, Ui.accent(cfg)).apply { gravity = Gravity.CENTER }, Ui.lp())
        if (withMedia) media(root)
    }

    private fun appsGrid(root: LinearLayout, rows: Int) {
        val cols = 3
        val favs = AppRepository.favorites(apps, cfg, max = rows * cols)
        val grid = GridLayout(context).apply { columnCount = cols }
        val h = Ui.dp(context, cfg.int("deckButton"))
        val gap = Ui.dp(context, 6)
        favs.forEach { app ->
            grid.addView(Ui.button(context, cfg, app.label) { actions.launch(app) },
                GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; height = h; setMargins(gap, gap, gap, gap)
                })
        }
        root.addView(grid, Ui.lp())
    }
}

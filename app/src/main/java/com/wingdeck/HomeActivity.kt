package com.wingdeck

import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The launcher. Main display: wallpaper, clock, icon grid, dock, search pill and a swipe-up
 * drawer, arranged per posture. Secondary display: a [SecondaryPresentation] panel per posture
 * (or the Coach's controls while it's running).
 */
class HomeActivity : Activity(), DeckActions, CoachHost, IconHost {

    private lateinit var cfg: Config
    private lateinit var engine: PostureEngine
    private lateinit var coach: Coach
    private var apps: List<AppEntry> = emptyList()
    private var posture: Posture = Posture.CLOSED
    private var presentation: SecondaryPresentation? = null
    private lateinit var drawer: AppDrawer
    private var started = false
    private var deckHidden = false

    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val camera by lazy { getSystemService(CameraManager::class.java) }
    private var torchId: String? = null
    private var torchState = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) torchState = enabled
        }
    }

    // --- Lifecycle ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        coach = Coach(this, cfg, this)
        drawer = AppDrawer(this, cfg, this)
        engine = PostureEngine(this, cfg) { p, src, ms -> onPosture(p, src, ms) }

        registerReceiver(debugReceiver, IntentFilter().apply {
            addAction(ACTION_SIMULATE); addAction(ACTION_SET); addAction(ACTION_CALIBRATE); addAction(ACTION_DUMP)
        }, SHELL_ONLY_PERMISSION, null)
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        })
        setupTorch()
        loadApps()
        engine.start()
        if (intent?.getBooleanExtra("coach", false) == true) { coach.start(); rerender() }
        Log.i(TAG, "WDREADY version=${BuildConfig.VERSION_NAME} ${engine.debugState()}")
    }

    override fun onStart() {
        super.onStart()
        started = true
        engine.setActive(true)
        renderMain()            // pick up anything changed in Settings
        renderSecondary()
    }

    override fun onStop() {
        super.onStop()
        started = false
        engine.setActive(false)
        renderSecondary()       // keeps the deck over other apps if that's switched on
    }

    override fun onDestroy() {
        engine.stop()
        runCatching { unregisterReceiver(debugReceiver) }
        runCatching { unregisterReceiver(packageReceiver) }
        runCatching { camera.unregisterTorchCallback(torchCallback) }
        dismissSecondary()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        renderMain()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("coach", false)) { coach.start(); rerender(); return }
        drawer.close() // Home pressed while already home: back to the home page
    }

    @Deprecated("Launcher handles Back itself")
    override fun onBackPressed() {
        if (drawer.isOpen) drawer.close() // otherwise stay home
    }

    // --- Posture handling ----------------------------------------------------------------

    private fun onPosture(p: Posture, source: String, detectMs: Long) {
        if (p != posture) deckHidden = false
        posture = p
        val t0 = SystemClock.elapsedRealtime()
        renderMain()
        val secondary = renderSecondary()
        coach.onPosture(p)
        // Two vsyncs ≈ the moment the new layout is actually on screen.
        Choreographer.getInstance().postFrameCallback {
            Choreographer.getInstance().postFrameCallback {
                val renderMs = SystemClock.elapsedRealtime() - t0
                Log.i(TAG, "WDPOSTURE posture=${p.name} symbol=${p.symbol} source=$source " +
                    "detect_ms=$detectMs render_ms=$renderMs secondary=$secondary")
            }
        }
    }

    private fun renderMain() {
        val pad = Ui.dp(this, cfg.int("padding"))
        val accent = Ui.accent(cfg)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cols = if (landscape) cfg.int("columns").coerceIn(3, 10) else cfg.int("columnsPortrait").coerceIn(3, 7)
        val dockApps = AppRepository.dock(this, apps, cfg)
        val homeApps = AppRepository.home(apps, cfg, dockApps, cols * if (landscape) 2 else 4)
        val stripSide = when (posture) {
            Posture.LEFT, Posture.RIGHT -> cfg.str("strip_${posture.name}")
            else -> "none"
        }

        val content: View = if (stripSide == "start" || stripSide == "end") {
            // ⊢ / ⊣: clock + vertical dock on one side, icon grid on the other.
            val strip = Ui.vertical(this, pad).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(Ui.clock(context, 52f).apply { setShadowLayer(8f, 0f, 2f, 0x99000000.toInt()) }, Ui.lp(Ui.WRAP))
                addView(Ui.date(context, 16f, accent), Ui.lp(Ui.WRAP))
                addView(actions(accent), Ui.lp(Ui.WRAP))
                addView(Icons.dock(context, cfg, this@HomeActivity, dockApps, vertical = true), Ui.lp(Ui.WRAP, 0, 1f))
            }
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(pad, pad, pad, pad)
                val grid = Icons.grid(context, cfg, this@HomeActivity, homeApps, cols)
                if (stripSide == "start") {
                    addView(strip, Ui.lp(0, Ui.MATCH, 1f)); addView(grid, Ui.lp(0, Ui.MATCH, 3f))
                } else {
                    addView(grid, Ui.lp(0, Ui.MATCH, 3f)); addView(strip, Ui.lp(0, Ui.MATCH, 1f))
                }
            }
        } else {
            Ui.vertical(this, pad).apply {
                addView(header(accent, landscape), Ui.lp())
                addView(Icons.grid(context, cfg, this@HomeActivity, homeApps, cols), Ui.lp(Ui.MATCH, 0, 1f))
                if (landscape) {
                    // Landscape: search pill and dock share the bottom row.
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(searchRow(accent), Ui.lp(0, Ui.WRAP, 1f))
                        addView(Icons.dock(context, cfg, this@HomeActivity, dockApps), Ui.lp(0, Ui.WRAP, 1.6f).apply {
                            leftMargin = Ui.dp(context, 12)
                        })
                    }, Ui.lp())
                } else {
                    addView(searchRow(accent), Ui.lp().apply { bottomMargin = Ui.dp(context, 10) })
                    addView(Icons.dock(context, cfg, this@HomeActivity, dockApps), Ui.lp())
                }
            }
        }

        val frame = HomeFrame(this, onSwipeUp = { drawer.open() }, onSwipeDown = { drawer.close() })
        // Soft top/bottom shading so text and icons read on any wallpaper.
        frame.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x66000000, 0x00000000, 0x00000000, 0x88000000.toInt()))
        frame.addView(content)
        if (posture.swivelled && !Settings.canDrawOverlays(this)) {
            frame.addView(Ui.text(this, "Tap here to let WingDeck use the small screen", 15f, 0xFFF2C94C.toInt(), bold = true).apply {
                val p = Ui.dp(context, 12); setPadding(p, p, p, p)
                setBackgroundColor(0xCC000000.toInt())
                isClickable = true
                setOnClickListener {
                    startOnMain(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }, android.widget.FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        drawer.build(apps, if (landscape) (cols + 1).coerceAtMost(9) else cols)
        (drawer.view.parent as? ViewGroup)?.removeView(drawer.view)
        frame.addView(drawer.view)
        coach.attach(frame)
        setContentView(frame)
    }

    private fun header(accent: Int, landscape: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        setPadding(Ui.dp(context, 6), Ui.dp(context, if (landscape) 4 else 24), 0, Ui.dp(context, 12))
        addView(Ui.clock(context, if (landscape) 40f else 68f).apply {
            setShadowLayer(10f, 0f, 2f, 0x99000000.toInt())
        }, Ui.lp(Ui.WRAP))
        addView(Ui.date(context, 16f, accent).apply {
            setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
            setPadding(Ui.dp(context, 12), 0, 0, Ui.dp(context, 10))
        }, Ui.lp(0, Ui.WRAP, 1f))
        addView(badge(accent), Ui.lp(Ui.WRAP))
    }

    private fun searchRow(accent: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(searchPill(), Ui.lp(0, Ui.WRAP, 1f))
        addView(actions(accent), Ui.lp(Ui.WRAP).apply { leftMargin = Ui.dp(context, 6) })
    }

    /** "Search apps" pill: opens the drawer with the keyboard ready. */
    private fun searchPill(): View = Ui.text(this, "⌕   Search apps", 15f, 0xDDFFFFFF.toInt()).apply {
        val ph = Ui.dp(context, 18); val pv = Ui.dp(context, 12)
        setPadding(ph, pv, ph, pv)
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Ui.dp(context, 24).toFloat(); setColor(0x33FFFFFF)
        }
        isClickable = true
        setOnClickListener { drawer.open(focusSearch = true) }
    }

    /** "Coach" and "Progress" buttons in the header. */
    private fun actions(accent: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        fun pill(label: String, onClick: () -> Unit) = Ui.text(context, label, 13f, accent, bold = true).apply {
            val ph = Ui.dp(context, 12); val pv = Ui.dp(context, 11)
            setPadding(ph, pv, ph, pv)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(context, 20).toFloat(); setColor(0x99101820.toInt())
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { setMargins(Ui.dp(context, 4), 0, Ui.dp(context, 4), 0) } }
        addView(pill(if (coach.visible) "✕ Stop coach" else "Coach") {
            if (coach.visible) coach.close() else { coach.start(); rerender() }
        }, lp())
        addView(pill("⚙ Settings") { startActivity(Intent(this@HomeActivity, SettingsActivity::class.java)) }, lp())
    }

    /** Small state marker (e.g. "T") so you can see at a glance what the engine thinks. */
    private fun badge(accent: Int): TextView = Ui.text(this, posture.symbol, 14f, accent, bold = true).apply {
        alpha = 0.6f
        setPadding(0, 0, 0, Ui.dp(context, 8))
    }

    /** Long-press menu on any icon: pin/unpin on home, add/remove from dock, app info. */
    override fun showAppMenu(anchor: View, app: AppEntry) {
        val dockNow = AppRepository.dock(this, apps, cfg).map { it.pkg }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cols = if (landscape) cfg.int("columns") else cfg.int("columnsPortrait")
        val homeNow = AppRepository.home(apps, cfg, AppRepository.dock(this, apps, cfg), cols * 4).map { it.pkg }
        val onHome = app.pkg in homeNow
        val inDock = app.pkg in dockNow
        android.widget.PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, if (onHome) "Remove from home" else "Pin to home")
            menu.add(0, 2, 1, if (inDock) "Remove from dock" else "Add to dock")
            menu.add(0, 3, 2, "App info")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> cfg.setList("home", if (onHome) homeNow - app.pkg else homeNow + app.pkg)
                    2 -> cfg.setList("dock", if (inDock) dockNow - app.pkg else (dockNow + app.pkg).takeLast(5))
                    3 -> startOnMain(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
                }
                if (item.itemId != 3) {
                    Feedback.log(this@HomeActivity, "pin", posture, "app" to app.pkg, "action" to item.title.toString())
                    rerender()
                }
                true
            }
            show()
        }
    }

    // --- Secondary display -----------------------------------------------------------------

    /** Returns a short status string for the log: panel name, "none", or "blocked:<reason>". */
    private fun renderSecondary(): String {
        val display = engine.secondaryDisplay()
        val keep = cfg.str("deckOverApps") != "off"
        val panel: String? = when {
            display == null || deckHidden -> null
            !started && !keep -> null
            coach.wantsSecondary() -> if (started) "coach" else null
            !posture.swivelled ->
                if (cfg.str("secondaryWhenClosed") == "clock" && display.state == Display.STATE_ON) "clockOnly" else null
            else -> cfg.str("panel_${posture.name}")
        }
        // The coach panel stays up between taps (the coach redraws its own contents).
        val current = presentation
        if (panel == "coach" && current != null && current.panelName == "coach" && current.isShowing &&
            current.display.displayId == display?.displayId) return "coach"
        dismissSecondary()
        if (display == null) return "none"
        if (panel == null) return if (deckHidden) "hidden" else if (!started) "paused" else "off"
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "WDSECONDARY blocked: no overlay permission")
            return "blocked:no_overlay_permission"
        }
        return try {
            SecondaryPresentation(this, display, panel, cfg, apps, this) { root -> coach.bindSecondary(root) }
                .also { it.show(); presentation = it }
            panel
        } catch (e: Exception) {
            Log.w(TAG, "WDSECONDARY failed display=${display.displayId} ${e.javaClass.simpleName}: ${e.message}")
            "blocked:${e.javaClass.simpleName}"
        }
    }

    private fun dismissSecondary() {
        if (presentation?.panelName == "coach") coach.unbindSecondary()
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
    }

    // --- CoachHost ---------------------------------------------------------------------------

    override fun rerender() { renderMain(); renderSecondary() }
    override fun currentPosture(): Posture = posture
    override fun recordAngle(p: Posture): Boolean = engine.calibrate(p)
    override fun openProgress() { startActivity(Intent(this, ProgressActivity::class.java)) }

    // --- DeckActions -------------------------------------------------------------------------

    override fun launch(app: AppEntry) {
        cfg.bumpLaunch(app.pkg)
        drawer.close()
        startOnMain(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.pkg, app.activity)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    override fun mediaKey(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    override fun volume(up: Boolean) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
    }

    override fun toggleTorch(): Boolean {
        val id = torchId ?: run { toast("No flashlight found"); return false }
        return runCatching { camera.setTorchMode(id, !torchState); torchState = !torchState; true }
            .getOrElse { toast("Torch busy (camera in use?)"); false }
    }

    override fun torchOn() = torchState

    override fun openPanel(action: String) = startOnMain(Intent(action))

    override fun goHome() = startOnMain(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    override fun hideDeck() { deckHidden = true; renderSecondary() }

    override fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Everything the deck opens goes to the big screen, never onto the deck itself. */
    private fun startOnMain(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        try { startActivity(intent, opts.toBundle()) }
        catch (e: Exception) { toast("Can't open: ${e.javaClass.simpleName}") }
    }

    private fun setupTorch() {
        torchId = runCatching {
            camera.cameraIdList.firstOrNull { id ->
                val c = camera.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrNull()
        if (torchId != null) camera.registerTorchCallback(torchCallback, null)
    }

    private fun loadApps() {
        Thread {
            val list = AppRepository.load(this)
            runOnUiThread {
                apps = list
                renderMain()
                renderSecondary()
            }
        }.start()
    }

    // --- PC runner hooks (adb shell am broadcast ...) -----------------------------------------

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = loadApps()
    }

    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                ACTION_SIMULATE -> {
                    val arg = i.getStringExtra("posture")
                    if (arg.equals("AUTO", true)) {
                        Log.i(TAG, "WDSIM auto")
                        engine.override = null
                        // Re-announce, so a runner waiting for the state we're already in sees it.
                        engine.current?.let { onPosture(it, "resync", 0) }
                    } else {
                        val p = Posture.parse(arg)
                        Log.i(TAG, "WDSIM posture=${p?.name ?: "unknown:$arg"}")
                        if (p != null) engine.override = p
                    }
                }
                ACTION_SET -> {
                    val key = i.getStringExtra("key").orEmpty()
                    val value = i.getStringExtra("value").orEmpty()
                    if (key == "reset") cfg.resetLayout() else cfg.set(key, value)
                    Log.i(TAG, "WDSET $key=${cfg.str(key)}")
                    engine.override = engine.override // re-evaluate (swivelSource may have changed)
                    onPosture(posture, "set", 0)
                }
                ACTION_CALIBRATE -> {
                    if (i.getBooleanExtra("clear", false)) {
                        cfg.clearCalibration(); Log.i(TAG, "WDCAL cleared")
                    } else {
                        val p = Posture.parse(i.getStringExtra("posture"))
                        val ok = p != null && engine.calibrate(p)
                        if (!ok) Log.w(TAG, "WDCAL failed posture=${p?.name} (is the phone swivelled?)")
                    }
                }
                ACTION_DUMP -> {
                    Log.i(TAG, "WDSTATE ${engine.debugState()} cfg: ${cfg.dump()}")
                    val items = ProjectProgress.items(this@HomeActivity, cfg)
                    Log.i(TAG, "WDPROGRESS percent=${ProjectProgress.percent(items)} coach=${cfg.coachDoneCount()} " +
                        "calibrated=${Posture.SWIVEL.count { cfg.isCalibrated(it) }} launches=${cfg.totalLaunches()} " +
                        "feedback=${Feedback.all(this@HomeActivity).size} probe=${cfg.str("probeVerdict").ifEmpty { "none" }} " +
                        "next=${ProjectProgress.nextUp(items)?.title?.replace(' ', '_') ?: "none"}")
                }
            }
        }
    }

    companion object {
        const val TAG = PostureEngine.TAG
        const val ACTION_SIMULATE = "com.wingdeck.SIMULATE"
        const val ACTION_SET = "com.wingdeck.SET"
        const val ACTION_CALIBRATE = "com.wingdeck.CALIBRATE"
        const val ACTION_DUMP = "com.wingdeck.DUMP"
        /** Only adb shell (and the system) holds DUMP, so other apps can't drive these hooks. */
        const val SHELL_ONLY_PERMISSION = "android.permission.DUMP"
    }
}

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
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The launcher. Main display gets a text-only app grid whose shape follows the posture;
 * the secondary display gets a [SecondaryPresentation] panel chosen per posture.
 */
class HomeActivity : Activity(), DeckActions, CoachHost {

    private lateinit var cfg: Config
    private lateinit var engine: PostureEngine
    private lateinit var coach: Coach
    private var apps: List<AppEntry> = emptyList()
    private var posture: Posture = Posture.CLOSED
    private var presentation: SecondaryPresentation? = null
    private var grid: GridView? = null
    private var started = false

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
        if (intent?.getBooleanExtra("coach", false) == true) { coach.start(); renderMain() }
        Log.i(TAG, "WDREADY version=${BuildConfig.VERSION_NAME} ${engine.debugState()}")
    }

    override fun onStart() {
        super.onStart()
        started = true
        engine.setActive(true)
        renderSecondary()
    }

    override fun onStop() {
        super.onStop()
        started = false
        engine.setActive(false)
        dismissSecondary()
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
        if (intent.getBooleanExtra("coach", false)) { coach.start(); renderMain(); return }
        grid?.smoothScrollToPosition(0) // Home pressed while already home
    }

    @Deprecated("Launcher swallows Back")
    override fun onBackPressed() { /* stay home */ }

    // --- Posture handling ----------------------------------------------------------------

    private fun onPosture(p: Posture, source: String, detectMs: Long) {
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
        val g = buildGrid(if (posture == Posture.CLOSED) 1 else cfg.int("columns").coerceIn(1, 8))
        grid = g

        val stripSide = when (posture) {
            Posture.LEFT, Posture.RIGHT -> cfg.str("strip_${posture.name}")
            else -> "none"
        }

        val root: View = if (stripSide == "start" || stripSide == "end") {
            val strip = Ui.vertical(this, pad).apply {
                gravity = Gravity.CENTER
                addView(Ui.clock(context, 56f), Ui.lp(Ui.WRAP))
                addView(Ui.date(context, 18f, accent), Ui.lp(Ui.WRAP))
                addView(badge(accent), Ui.lp(Ui.WRAP))
                addView(actions(accent), Ui.lp(Ui.WRAP))
            }
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(pad, pad, pad, pad)
                val stripLp = Ui.lp(0, Ui.MATCH, 1f)
                val gridLp = Ui.lp(0, Ui.MATCH, 3f)
                if (stripSide == "start") { addView(strip, stripLp); addView(g, gridLp) }
                else { addView(g, gridLp); addView(strip, stripLp) }
            }
        } else {
            Ui.vertical(this, pad).apply {
                addView(header(accent), Ui.lp())
                addView(g, Ui.lp(Ui.MATCH, 0, 1f))
            }
        }
        root.setBackgroundColor(Color.BLACK)
        val frame = android.widget.FrameLayout(this)
        frame.addView(root)
        coach.attach(frame)
        setContentView(frame)
    }

    private fun header(accent: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        setPadding(0, 0, 0, Ui.dp(context, 12))
        addView(Ui.clock(context, if (posture == Posture.CLOSED) 64f else 44f), Ui.lp(Ui.WRAP))
        addView(Ui.date(context, 16f, accent).apply {
            setPadding(Ui.dp(context, 12), 0, 0, Ui.dp(context, 8))
        }, Ui.lp(0, Ui.WRAP, 1f))
        addView(actions(accent), Ui.lp(Ui.WRAP))
        addView(badge(accent), Ui.lp(Ui.WRAP))
    }

    /** "Coach" and "Progress" buttons in the header. */
    private fun actions(accent: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        fun pill(label: String, onClick: () -> Unit) = Ui.text(context, label, 13f, accent, bold = true).apply {
            val ph = Ui.dp(context, 10); val pv = Ui.dp(context, 6)
            setPadding(ph, pv, ph, pv)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(context, 14).toFloat(); setColor(0xFF1D2B38.toInt())
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { setMargins(Ui.dp(context, 4), 0, Ui.dp(context, 4), Ui.dp(context, 8)) } }
        addView(pill(if (coach.visible) "Coach ✓" else "Coach") {
            if (coach.visible) coach.close() else coach.start()
            renderMain()
        }, lp())
        addView(pill("Progress") { openProgress() }, lp())
    }

    /** Small state marker (e.g. "T") so you can see at a glance what the engine thinks. */
    private fun badge(accent: Int): TextView = Ui.text(this, posture.symbol, 14f, accent, bold = true).apply {
        alpha = 0.6f
        setPadding(0, 0, 0, Ui.dp(context, 8))
    }

    private fun buildGrid(columns: Int): GridView = GridView(this).apply {
        numColumns = columns
        isVerticalScrollBarEnabled = false
        selector = android.graphics.drawable.ColorDrawable(0x22FFFFFF)
        adapter = AppAdapter()
        setOnItemClickListener { _, _, pos, _ -> launch(apps[pos]) }
        setOnItemLongClickListener { _, _, pos, _ ->
            startOnMain(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${apps[pos].pkg}")))
            true
        }
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: Ui.text(this@HomeActivity, "", cfg.int("textSize").toFloat()).apply {
                val v = Ui.dp(context, 10)
                setPadding(Ui.dp(context, 4), v, Ui.dp(context, 4), v)
            }
            tv.text = apps[position].label
            return tv
        }
    }

    // --- Secondary display -----------------------------------------------------------------

    /** Returns a short status string for the log: panel name, "none", or "blocked:<reason>". */
    private fun renderSecondary(): String {
        dismissSecondary()
        if (!started) return "paused"
        val display = engine.secondaryDisplay() ?: return "none"
        val panel = if (!posture.swivelled) {
            if (cfg.str("secondaryWhenClosed") == "clock" && display.state == Display.STATE_ON) "clockOnly"
            else return "off"
        } else cfg.str("panel_${posture.name}")

        return try {
            SecondaryPresentation(this, display, panel, cfg, apps, this).also { it.show(); presentation = it }
            panel
        } catch (e: WindowManager.InvalidDisplayException) {
            Log.w(TAG, "WDSECONDARY blocked display=${display.displayId}: ${e.message}")
            "blocked:invalid_display"
        } catch (e: Exception) {
            Log.w(TAG, "WDSECONDARY failed display=${display.displayId}", e)
            "blocked:${e.javaClass.simpleName}"
        }
    }

    private fun dismissSecondary() {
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

package com.wingdeck

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import kotlin.math.sqrt

/**
 * Works out which of the six states the phone is in.
 *
 *  1. Closed vs swivelled comes from the display stack: in swivel mode the 3.9" panel is
 *     a second Display that is ON. (Fallback: main display rotated to landscape.)
 *  2. When swivelled, the accelerometer's gravity vector is matched against five reference
 *     vectors (calibrated per-device from the PC runner) to pick T / ⊥ / ⊢ / ⊣ / -.
 *  3. When closed, gravity along the screen's width means it's held sideways (▭ WIDE).
 *
 * The accelerometer only runs while WingDeck is on screen ([setActive]); closed mode samples slowly.
 */
class PostureEngine(
    context: Context,
    private val cfg: Config,
    private val onChange: (posture: Posture, source: String, detectMs: Long) -> Unit,
) : SensorEventListener, DisplayManager.DisplayListener {

    private val handler = Handler(Looper.getMainLooper())
    private val dm = context.getSystemService(DisplayManager::class.java)
    private val sm = context.getSystemService(SensorManager::class.java)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val gravity = FloatArray(3)
    private var haveGravity = false
    private var sensorOn = false
    private var sensorRate = SensorManager.SENSOR_DELAY_GAME
    private var active = false
    private var lastSwivel: Boolean? = null

    var current: Posture? = null
        private set
    /** Set by the PC runner to force a state without moving the phone. */
    var override: Posture? = null
        set(v) { field = v; evaluate("override") }

    private var candidate: Posture? = null
    private var candidateSince = 0L

    fun start() {
        dm.registerDisplayListener(this, handler)
        evaluate("start")
    }

    fun stop() {
        dm.unregisterDisplayListener(this)
        setSensor(false, sensorRate)
    }

    /** Sensors run only while WingDeck is visible; display changes are always tracked. */
    fun setActive(on: Boolean) {
        active = on
        evaluate("active")
    }

    fun secondaryDisplay(): Display? =
        dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.isValid }

    fun isSwivelled(): Boolean {
        val sec = secondaryDisplay()
        val secOn = sec != null && sec.state == Display.STATE_ON
        val mainRot = dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val landscape = mainRot == Surface.ROTATION_90 || mainRot == Surface.ROTATION_270
        return when (cfg.str("swivelSource")) {
            "display" -> sec != null
            "rotation" -> landscape
            else -> secOn
        }
    }

    /** Stores the current gravity direction as the reference for [p]. */
    fun calibrate(p: Posture): Boolean {
        if (!haveGravity || !p.swivelled) return false
        cfg.saveGravity(p, normalized())
        Log.i(TAG, "WDCAL posture=${p.name} vec=${fmt(normalized())}")
        return true
    }

    fun debugState(): String {
        val sec = secondaryDisplay()
        val displays = dm.displays.joinToString(";") {
            "id=${it.displayId},name=${it.name},state=${it.state},rot=${it.rotation},flags=${it.flags}"
        }
        return "current=${current?.name} override=${override?.name} swivelled=${isSwivelled()} " +
            "secondary=${sec?.displayId} sensorOn=$sensorOn gravity=${if (haveGravity) fmt(normalized()) else "none"} " +
            "displays=[$displays]"
    }

    // --- DisplayListener -------------------------------------------------------------

    override fun onDisplayAdded(displayId: Int) = evaluate("display")
    override fun onDisplayRemoved(displayId: Int) = evaluate("display")
    override fun onDisplayChanged(displayId: Int) = evaluate("display")

    // --- Accelerometer ---------------------------------------------------------------

    override fun onSensorChanged(e: SensorEvent) {
        // Light low-pass filter: enough to ignore hand shake, fast enough to feel instant.
        val a = if (haveGravity) 0.75f else 0f
        for (i in 0..2) gravity[i] = a * gravity[i] + (1 - a) * e.values[i]
        haveGravity = true
        evaluate("sensor")
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun setSensor(on: Boolean, rate: Int) {
        if (accel == null || (on == sensorOn && (!on || rate == sensorRate))) return
        if (sensorOn) sm.unregisterListener(this)
        sensorOn = on
        sensorRate = rate
        if (on) sm.registerListener(this, accel, rate, handler) else haveGravity = false
    }

    // --- Decision --------------------------------------------------------------------

    private fun evaluate(source: String) {
        val forced = override
        val swivel = forced?.swivelled ?: isSwivelled()
        // Gravity readings from the other physical state are meaningless here: start fresh.
        if (lastSwivel != null && lastSwivel != swivel) haveGravity = false
        lastSwivel = swivel
        setSensor(forced == null && active,
            if (swivel) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL)

        val target: Posture = when {
            forced != null -> forced
            !swivel && !haveGravity -> current?.takeIf { !it.swivelled } ?: Posture.CLOSED
            !swivel -> classifyClosed()
            !haveGravity -> current?.takeIf { it.swivelled } ?: Posture.T
            else -> classify() ?: current ?: Posture.T
        }

        val now = SystemClock.elapsedRealtime()
        if (target == current) { candidate = null; return }

        // Display/override changes are definitive; sensor changes must hold for debounceMs.
        if (source != "sensor") { commit(target, source, 0); return }
        if (candidate != target) { candidate = target; candidateSince = now; return }
        val held = now - candidateSince
        if (held >= cfg.int("debounceMs")) commit(target, source, held)
    }

    private fun commit(p: Posture, source: String, detectMs: Long) {
        candidate = null
        current = p
        onChange(p, source, detectMs)
    }

    /** Closed phone: mostly-horizontal gravity along the screen's width = held sideways. */
    private fun classifyClosed(): Posture {
        val g = normalized()
        return if (kotlin.math.abs(g[0]) >= cfg.float("wideThreshold")) Posture.WIDE else Posture.CLOSED
    }

    private fun classify(): Posture? {
        val g = normalized()
        var best: Posture? = null
        var bestSim = -2f
        for (p in Posture.SWIVEL) {
            val ref = cfg.gravityFor(p) ?: continue
            val sim = g[0] * ref[0] + g[1] * ref[1] + g[2] * ref[2]
            if (sim > bestSim) { bestSim = sim; best = p }
        }
        return if (bestSim >= cfg.float("minConfidence")) best else null
    }

    private fun normalized(): FloatArray {
        val m = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2])
            .coerceAtLeast(0.001f)
        return floatArrayOf(gravity[0] / m, gravity[1] / m, gravity[2] / m)
    }

    private fun fmt(v: FloatArray) = String.format(java.util.Locale.US, "%.2f,%.2f,%.2f", v[0], v[1], v[2])

    companion object { const val TAG = "WingDeck" }
}

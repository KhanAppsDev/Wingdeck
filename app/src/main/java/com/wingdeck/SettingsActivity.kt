package com.wingdeck

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.sqrt

/**
 * Everything adjustable, on the phone: look, small-screen panels, angles, coach, notes for
 * Claude, and diagnostics. Changes apply as soon as you go back to the home screen.
 */
class SettingsActivity : Activity() {

    private lateinit var cfg: Config
    private lateinit var scroll: ScrollView
    private lateinit var col: LinearLayout
    private var noteDraft = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        scroll = ScrollView(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val y = scroll.scrollY
        val pad = Ui.dp(this, 18)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        scroll.removeAllViews()
        scroll.addView(col)

        col.addView(Ui.text(this, "WingDeck settings", 26f, Color.WHITE, bold = true))
        action("◀  Back to home") { finish() }

        section("Coach & project")
        action("Start coach", "Walks through all 7 ways to hold the phone, from step 1") {
            startActivity(Intent(this, HomeActivity::class.java).putExtra("coach", true)); finish()
        }
        action("Project progress", "What's done, what's next") { startActivity(Intent(this, ProgressActivity::class.java)) }

        section("Home screen look")
        stepper("Icon size", "iconSize", 6, 32, 96)
        stepper("Columns (upright)", "columnsPortrait", 1, 3, 7)
        stepper("Columns (sideways / open)", "columns", 1, 3, 10)
        choice("App names under icons", "labels", listOf("on", "off"))
        stepper("Spacing", "padding", 4, 0, 48)
        choice("Accent colour", "accent", listOf("#7FD1FF", "#5FD38D", "#F2C94C", "#FF8A8A", "#C792EA", "#FFFFFF"))
        action("Change wallpaper") { open(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper")) }
        action("Reset dock to automatic", "Long-press any icon to add or remove it") { cfg.set("dock", ""); done("Dock reset") }
        action("Reset home icons to automatic", "Automatic = the apps you open most") { cfg.set("home", ""); done("Home reset") }

        section("Small screen (when open)")
        for (p in Posture.SWIVEL) choice("${p.symbol}  ${p.label}", "panel_${p.name}", Coach.PANELS)
        stepper("Button size", "deckButton", 12, 40, 140)
        choice("Keep it showing over other apps", "deckOverApps", listOf("on", "off"))
        choice("When the phone is closed", "secondaryWhenClosed", listOf("off", "clock"))
        choice("Clock strip in ⊢", "strip_LEFT", listOf("start", "end", "none"))
        choice("Clock strip in ⊣", "strip_RIGHT", listOf("start", "end", "none"))

        section("How you hold it")
        col.addView(note("Hold the open phone in the position, then tap its button. WingDeck remembers that angle."))
        for (p in Posture.SWIVEL) {
            action("Record  ${p.symbol}  ${p.label}", if (cfg.isCalibrated(p)) "Recorded ✓" else "Using a guess, not recorded yet") {
                recordAngle(p)
            }
        }
        stepperF("Sideways sensitivity (closed)", "wideThreshold", 0.05f, 0.5f, 0.9f)
        stepper("Switch delay (ms)", "debounceMs", 50, 50, 1000)

        section("Tell Claude")
        col.addView(note("Write what you want changed. It's included when you press Copy report for Claude on the PC."))
        val box = EditText(this).apply {
            setText(noteDraft)
            hint = "e.g. make the dock bigger in T mode"
            setHintTextColor(0x77FFFFFF)
            setTextColor(Color.WHITE)
            minLines = 2
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12).toFloat(); setColor(0xFF1A1D21.toInt()) }
            val p = Ui.dp(context, 12); setPadding(p, p, p, p)
        }
        col.addView(box, lp())
        action("Save note") {
            val text = box.text.toString().trim()
            if (text.isNotEmpty()) {
                Feedback.log(this, "note", null, "text" to text)
                noteDraft = ""
                done("Saved. ${Feedback.all(this).count { it.optString("type") == "note" }} notes waiting for Claude")
            }
        }

        section("Fix-it")
        val overlay = Settings.canDrawOverlays(this)
        action("Small-screen permission", if (overlay) "Allowed ✓" else "NOT allowed. Tap to fix (needed for the small screen)") {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        action("Back / Recents buttons on the small screen",
            if (DeckAccessibilityService.instance != null) "Enabled ✓" else "Off. Tap, then enable \"WingDeck deck buttons\"") {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        action("Choose home app", "Switch between WingDeck and the LG launcher") { open(Intent(Settings.ACTION_HOME_SETTINGS)) }
        action("Reset all look & layout settings", "Keeps your recorded angles") { cfg.resetLayout(); done("Reset") }
        val dm = getSystemService(DisplayManager::class.java)
        col.addView(note("Version ${BuildConfig.VERSION_NAME}\nScreens: " +
            dm.displays.joinToString("  ") { "#${it.displayId} ${if (it.state == android.view.Display.STATE_ON) "on" else "off"}" } +
            "\nRatings, tweaks and notes saved: ${Feedback.all(this).size}"))

        scroll.post { scroll.scrollTo(0, y) }
    }

    // ------------------------------------------------------------------ rows

    private fun lp() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = Ui.dp(this@SettingsActivity, 6) }

    private fun section(title: String) {
        col.addView(Ui.text(this, title.uppercase(), 12f, Ui.accent(cfg), bold = true).apply {
            setPadding(0, Ui.dp(context, 22), 0, Ui.dp(context, 4))
        })
    }

    private fun note(s: String) = TextView(this).apply {
        text = s; setTextColor(0xFF8B98A5.toInt()); textSize = 14f
        setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val p = Ui.dp(context, 14); setPadding(p, p, p, p)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 14).toFloat(); setColor(0xFF1A1D21.toInt()) }
    }

    private fun labels(title: String, sub: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = title; setTextColor(Color.WHITE); textSize = 16f })
        if (sub.isNotEmpty()) addView(TextView(context).apply { text = sub; setTextColor(0xFF8B98A5.toInt()); textSize = 13f })
    }

    private fun action(title: String, sub: String = "", onClick: () -> Unit) {
        col.addView(card().apply {
            addView(labels(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            isClickable = true
            setOnClickListener { onClick() }
        }, lp())
    }

    private fun button(label: String, onClick: () -> Unit) = Ui.text(this, label, 20f, Ui.accent(cfg), bold = true).apply {
        gravity = Gravity.CENTER
        val p = Ui.dp(context, 10); setPadding(p * 2, p, p * 2, p)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12).toFloat(); setColor(0xFF263238.toInt()) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun valueRow(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
        col.addView(card().apply {
            addView(labels(title, value), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(button("−", minus))
            addView(button("+", plus), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dp(context, 8) })
        }, lp())
    }

    private fun stepper(title: String, key: String, step: Int, min: Int, max: Int) {
        val v = cfg.int(key)
        valueRow(title, v.toString(), { set(key, (v - step).coerceIn(min, max).toString()) },
            { set(key, (v + step).coerceIn(min, max).toString()) })
    }

    private fun stepperF(title: String, key: String, step: Float, min: Float, max: Float) {
        val v = cfg.float(key)
        fun f(x: Float) = String.format(java.util.Locale.US, "%.2f", x.coerceIn(min, max))
        valueRow(title, f(v), { set(key, f(v - step)) }, { set(key, f(v + step)) })
    }

    private fun choice(title: String, key: String, options: List<String>) {
        val v = cfg.str(key)
        action(title, "$v   (tap to change)") {
            set(key, options[(options.indexOfFirst { it.equals(v, true) } + 1).mod(options.size)])
        }
    }

    private fun set(key: String, value: String) {
        val from = cfg.str(key)
        if (from == value) return
        cfg.set(key, value)
        Feedback.log(this, "tweak", null, "key" to key, "from" to from, "to" to value)
        render()
    }

    private fun done(msg: String) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); render() }

    private fun open(i: Intent) = runCatching { startActivity(i) }
        .onFailure { Toast.makeText(this, "Couldn't open that screen", Toast.LENGTH_SHORT).show() }

    /** Averages the accelerometer for a moment and stores that direction as this posture's angle. */
    private fun recordAngle(p: Posture) {
        val sm = getSystemService(SensorManager::class.java)
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel == null) { done("No motion sensor found"); return }
        val sum = FloatArray(3)
        var n = 0
        sm.registerListener(object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                for (i in 0..2) sum[i] += e.values[i]
                n++
                if (n < 15) return
                sm.unregisterListener(this)
                val m = sqrt(sum[0] * sum[0] + sum[1] * sum[1] + sum[2] * sum[2]).coerceAtLeast(0.001f)
                cfg.saveGravity(p, floatArrayOf(sum[0] / m, sum[1] / m, sum[2] / m))
                Feedback.log(this@SettingsActivity, "record_angle", p, "ok" to true)
                done("${p.symbol} angle recorded")
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }, accel, SensorManager.SENSOR_DELAY_GAME)
    }
}

package com.wingdeck

import android.content.Context

/** Every tunable the PC runner can change live with `am broadcast -a com.wingdeck.SET`. */
class Config(ctx: Context) {
    private val p = ctx.getSharedPreferences("wingdeck", Context.MODE_PRIVATE)
    private val usage = ctx.getSharedPreferences("wingdeck_usage", Context.MODE_PRIVATE)
    private val coach = ctx.getSharedPreferences("wingdeck_coach", Context.MODE_PRIVATE)

    // --- learning: how often you open each app (feeds the deck favourites) ---
    fun bumpLaunch(pkg: String) = usage.edit().putInt(pkg, usage.getInt(pkg, 0) + 1).apply()
    fun launches(pkg: String): Int = usage.getInt(pkg, 0)
    fun totalLaunches(): Int = usage.all.values.sumOf { (it as? Int) ?: 0 }

    // --- coach progress: which states you've signed off on the phone ---
    fun coachOk(p: Posture): Boolean = coach.getBoolean("ok_${p.name}", false)
    fun setCoachOk(p: Posture, ok: Boolean) = coach.edit().putBoolean("ok_${p.name}", ok).apply()
    fun coachDoneCount(): Int = Posture.entries.count { coachOk(it) }
    fun resetCoach() = coach.edit().clear().apply()
    fun isCalibrated(p: Posture): Boolean = this.p.contains("cal_${p.name}")

    companion object {
        val DEFAULTS: LinkedHashMap<String, String> = linkedMapOf(
            "textSize" to "20",            // sp, main-screen app labels
            "padding" to "16",             // dp, outer padding on both screens
            "columns" to "6",              // icon columns when the big screen is landscape
            "columnsPortrait" to "4",      // icon columns when the big screen is portrait
            "iconSize" to "54",            // dp
            "labels" to "on",              // on | off — app names under icons
            "dock" to "",                  // comma-separated packages (empty = phone/messages/browser/camera/gallery)
            "home" to "",                  // comma-separated packages pinned to the home grid (empty = learned)
            "deckButton" to "72",          // dp, button height on the secondary screen
            "deckText" to "18",            // sp, button text on the secondary screen
            "debounceMs" to "250",         // ms a new angle must hold before switching
            "minConfidence" to "0.65",     // cosine similarity needed to accept an angle
            "wideThreshold" to "0.7",      // closed phone: how sideways (0–1) before it counts as ▭ WIDE
            "swivelSource" to "auto",      // auto | display | rotation
            "secondaryWhenClosed" to "off",// off | clock
            "favorites" to "",             // comma-separated package names for the deck
            "panel_T" to "deck",           // deck | media | nav | toggles | clock | apps
            "panel_INVERTED" to "nav",
            "panel_LEFT" to "toggles",
            "panel_RIGHT" to "toggles",
            "panel_FLAT" to "clock",
            "strip_LEFT" to "start",       // which side the utility strip sits on (start | end | none)
            "strip_RIGHT" to "end",
            "accent" to "#7FD1FF",
            "deckOverApps" to "on",        // on | off — keep the small-screen deck while other apps are open
            "probeVerdict" to "",          // set by the PC after the second-screen test (A/B/C/D)
        )

        /** Gravity direction (device axes) assumed until you calibrate with the PC runner. */
        val DEFAULT_GRAVITY: Map<Posture, FloatArray> = mapOf(
            Posture.T to floatArrayOf(0f, 1f, 0f),
            Posture.INVERTED to floatArrayOf(0f, -1f, 0f),
            Posture.LEFT to floatArrayOf(1f, 0f, 0f),
            Posture.RIGHT to floatArrayOf(-1f, 0f, 0f),
            Posture.FLAT to floatArrayOf(0f, 0f, 1f),
        )
    }

    fun str(k: String): String = p.getString(k, null) ?: DEFAULTS[k] ?: ""
    fun int(k: String): Int = str(k).toIntOrNull() ?: (DEFAULTS[k]?.toIntOrNull() ?: 0)
    fun float(k: String): Float = str(k).toFloatOrNull() ?: (DEFAULTS[k]?.toFloatOrNull() ?: 0f)

    fun list(k: String): List<String> = str(k).split(",").map { it.trim() }.filter { it.isNotEmpty() }
    fun setList(k: String, v: List<String>) = set(k, v.distinct().joinToString(","))

    fun set(k: String, v: String) {
        if (v.isEmpty() || v == "default") p.edit().remove(k).apply() else p.edit().putString(k, v).apply()
    }

    fun resetLayout() {
        val e = p.edit()
        p.all.keys.filterNot { it.startsWith("cal_") }.forEach { e.remove(it) }
        e.apply()
    }

    fun gravityFor(posture: Posture): FloatArray? {
        val raw = p.getString("cal_${posture.name}", null)
        val parsed = raw?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }
        return if (parsed != null && parsed.size == 3) parsed.toFloatArray() else DEFAULT_GRAVITY[posture]
    }

    fun saveGravity(posture: Posture, v: FloatArray) {
        p.edit().putString("cal_${posture.name}", String.format(java.util.Locale.US, "%.3f,%.3f,%.3f", v[0], v[1], v[2])).apply()
    }

    fun clearCalibration() {
        val e = p.edit()
        Posture.SWIVEL.forEach { e.remove("cal_${it.name}") }
        e.apply()
    }

    fun dump(): String = buildString {
        DEFAULTS.keys.forEach { append(it).append('=').append(str(it)).append(' ') }
        Posture.SWIVEL.forEach { pz ->
            val g = gravityFor(pz)!!
            append(String.format(java.util.Locale.US, "cal_%s=%.2f,%.2f,%.2f ", pz.name, g[0], g[1], g[2]))
        }
    }
}

package com.wingdeck.probe

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display

/**
 * Invisible diagnostic step, started from the PC with:
 *   adb shell am start -n com.wingdeck/.probe.ProbeActivity [--ei display N]
 * Logs everything Android says about the displays, then tries to put DeckActivity
 * on the secondary display and reports exactly what happened.
 */
class ProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { probe() } catch (e: Exception) { log("result=crash ${e.javaClass.simpleName}: ${e.message}") }
        finish()
    }

    private fun probe() {
        log("env sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} build=${Build.DISPLAY.replace(' ', '_')} " +
            "incremental=${Build.VERSION.INCREMENTAL} patch=${Build.VERSION.SECURITY_PATCH} model=${Build.MODEL} device=${Build.DEVICE}")
        log("feature activities_on_secondary_displays=" +
            packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS))

        val dm = getSystemService(DisplayManager::class.java)
        val presentationIds = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).map { it.displayId }.toSet()
        for (d in dm.displays) {
            val size = android.graphics.Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
            log("display id=${d.displayId} name=${d.name.replace(' ', '_')} state=${stateName(d.state)} " +
                "size=${size.x}x${size.y} flags=${flagNames(d.flags)} presentation=${d.displayId in presentationIds}")
        }

        val requested = intent.getIntExtra("display", -1)
        val target: Display? = if (requested >= 0) dm.getDisplay(requested)
            else dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
        if (target == null) {
            log("result=no_secondary_display (is the phone swivelled open?)")
            return
        }

        val deck = Intent(this, DeckActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val am = getSystemService(ActivityManager::class.java)
        val allowed = runCatching { am.isActivityStartAllowedOnDisplay(this, target.displayId, deck) }
            .getOrElse { log("allowed_check_error ${it.javaClass.simpleName}"); null }
        log("allowed_on_display=$allowed display=${target.displayId}")

        try {
            startActivity(deck, ActivityOptions.makeBasic().setLaunchDisplayId(target.displayId).toBundle())
            log("launch=requested display=${target.displayId}")
        } catch (e: SecurityException) {
            log("launch=security_exception msg=${e.message?.replace(' ', '_')}")
        } catch (e: Exception) {
            log("launch=error type=${e.javaClass.simpleName} msg=${e.message?.replace(' ', '_')}")
        }
    }

    private fun stateName(s: Int) = when (s) {
        Display.STATE_ON -> "ON"; Display.STATE_OFF -> "OFF"; Display.STATE_DOZE -> "DOZE"
        Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND"; else -> "S$s"
    }

    private fun flagNames(f: Int): String = buildList {
        if (f and Display.FLAG_SECURE != 0) add("SECURE")
        if (f and Display.FLAG_PRIVATE != 0) add("PRIVATE")
        if (f and Display.FLAG_PRESENTATION != 0) add("PRESENTATION")
        if (f and Display.FLAG_ROUND != 0) add("ROUND")
        if (f and Display.FLAG_SUPPORTS_PROTECTED_BUFFERS != 0) add("PROTECTED_BUFFERS")
    }.joinToString("|").ifEmpty { "none" } + "(0x${Integer.toHexString(f)})"

    private fun log(msg: String) = Log.i(TAG, "WDPROBE $msg")

    companion object { const val TAG = "WingDeck" }
}

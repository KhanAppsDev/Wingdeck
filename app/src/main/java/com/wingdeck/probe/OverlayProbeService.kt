package com.wingdeck.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * Fallback test: a "display over other apps" panel on the secondary display.
 * Started from the PC after granting the permission with `appops set`.
 *   adb shell am start-foreground-service -n com.wingdeck/.probe.OverlayProbeService
 *   adb shell am startservice -n com.wingdeck/.probe.OverlayProbeService -a stop
 */
class OverlayProbeService : Service() {

    private var view: View? = null
    private var wm: WindowManager? = null
    private var taps = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification())
        if (intent?.action == "stop") { log("result=stopped"); stopSelf(); return START_NOT_STICKY }
        if (view != null) { log("result=already_shown"); return START_NOT_STICKY }
        if (!Settings.canDrawOverlays(this)) { log("result=no_permission"); stopSelf(); return START_NOT_STICKY }

        val dm = getSystemService(DisplayManager::class.java)
        val target = dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
        if (target == null) { log("result=no_secondary_display"); stopSelf(); return START_NOT_STICKY }

        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val ctx: Context = createDisplayContext(target).let {
            if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(type, null) else it
        }
        val manager = ctx.getSystemService(WindowManager::class.java)
        val panel = TextView(ctx).apply {
            text = "WingDeck overlay test\n\nTAP ME"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(0xFF3A1E4A.toInt())
            setOnClickListener {
                taps++
                text = "WingDeck overlay test\n\ntaps: $taps"
                log("tap count=$taps")
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE)
        try {
            manager.addView(panel, params)
            view = panel; wm = manager
            log("result=shown display=${target.displayId}")
        } catch (e: Exception) {
            log("result=failed type=${e.javaClass.simpleName} msg=${e.message?.replace(' ', '_')}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("probe", "WingDeck test", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "probe")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("WingDeck overlay test running")
            .build()
    }

    private fun log(msg: String) = Log.i(ProbeActivity.TAG, "WDOVERLAY $msg")
}

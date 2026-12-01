package tw.local.subtitle

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * 常駐懸浮按鈕：在任何 App 裡點一下開／關字幕，長按開設定。
 */
class BubbleService : Service() {
    companion object {
        private var instance: BubbleService? = null
        const val KEY = "bubble"

        fun enabled() = Prefs.bool(KEY, true)
        /** 完全停止字幕時一起關掉「字」，下次開字幕時再自動出現 */
        const val AUTO_HIDE = "bubble_autohide"
        fun autoHide() = Prefs.bool(AUTO_HIDE, true)

        fun start(ctx: Context) {
            if (!enabled() || !Settings.canDrawOverlays(ctx) || instance != null) return
            runCatching { ctx.startForegroundService(Intent(ctx, BubbleService::class.java)) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, BubbleService::class.java)) }
        fun refresh() = App.ui { instance?.update() }
    }

    private var wm: WindowManager? = null
    private var view: TextView? = null
    private var lp: WindowManager.LayoutParams? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, App.CH)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("字幕懸浮按鈕")
            .setContentText("點懸浮按鈕開／關字幕，長按開設定")
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(2, n)
        addBubble()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        val w = getSystemService(WindowManager::class.java)
        val size = dp(46)
        val v = TextView(this).apply {
            text = "字"; textSize = 19f; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
        }
        val p = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Prefs.int("bubble_x", resources.displayMetrics.widthPixels - size)
            y = Prefs.int("bubble_y", (resources.displayMetrics.heightPixels * 0.35f).toInt())
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false; var longDone = false
        val longPress = Runnable {
            longDone = true
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY; sx = p.x; sy = p.y; moved = false; longDone = false
                    v.alpha = 1f
                    App.main.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = e.rawX - dx; val my = e.rawY - dy
                    if (!moved && (abs(mx) > slop || abs(my) > slop)) { moved = true; App.main.removeCallbacks(longPress) }
                    if (moved) { p.x = (sx + mx).toInt(); p.y = (sy + my).toInt(); runCatching { w.updateViewLayout(v, p) } }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    App.main.removeCallbacks(longPress)
                    if (moved) {
                        // 放開後貼齊左右邊緣
                        val sw = resources.displayMetrics.widthPixels
                        p.x = if (p.x + size / 2 < sw / 2) 0 else sw - size
                        p.y = p.y.coerceIn(0, resources.displayMetrics.heightPixels - size)
                        runCatching { w.updateViewLayout(v, p) }
                        Prefs.put("bubble_x", p.x); Prefs.put("bubble_y", p.y)
                    } else if (!longDone && e.action == MotionEvent.ACTION_UP) toggle()
                    update()
                }
            }
            true
        }
        runCatching { w.addView(v, p) }.onSuccess { wm = w; view = v; lp = p; update() }.onFailure { stopSelf() }
    }

    private fun toggle() {
        val wasOn = CaptionService.running
        CaptionService.toggle(this)
        if (wasOn) Toast.makeText(this, if (CaptionService.keep()) "字幕已暫停（再點一下繼續）" else "字幕已關閉", Toast.LENGTH_SHORT).show()
        App.ui(600) { update() }
    }

    fun update() {
        val v = view ?: return
        val on = CaptionService.running
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) Color.parseColor("#E0A800") else Color.parseColor("#CC2B2B2B"))
            setStroke(dp(2), if (on) Color.WHITE else Color.parseColor("#99FFFFFF"))
        }
        v.setTextColor(if (on) Color.BLACK else Color.WHITE)
        v.alpha = if (on) 0.95f else 0.7f
    }

    override fun onDestroy() {
        view?.let { runCatching { wm?.removeView(it) } }
        view = null; instance = null
        super.onDestroy()
    }

    /** 開機後自動恢復懸浮按鈕 */
    class BootReceiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { start(c) }
    }
}

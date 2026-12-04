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

        // Play 版沒有懸浮按鈕（特殊用途前景服務容易被 Play 退件），改用通知列按鈕＋快速設定開關
        fun enabled() = !BuildConfig.PLAY && Prefs.bool(KEY, true)
        /** 完全停止字幕時一起關掉「字」，下次開字幕時再自動出現 */
        const val AUTO_HIDE = "bubble_autohide"
        fun autoHide() = Prefs.bool(AUTO_HIDE, true)

        fun start(ctx: Context) {
            if (!enabled() || !Settings.canDrawOverlays(ctx) || instance != null) return
            runCatching { ctx.startForegroundService(Intent(ctx, BubbleService::class.java)) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, BubbleService::class.java)) }
        fun refresh() = App.ui { instance?.update() }
        /** 把「字」放回右邊中間（拉到螢幕外救不回來時用） */
        fun resetPosition() {
            Prefs.put("bubble_side", "right"); Prefs.put("bubble_yr", 0.35f)
            App.ui { instance?.place() }
        }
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
                        // 放開後貼齊左右邊緣；存「哪一邊＋高度比例」，轉向後也不會跑到螢幕外
                        val (sw, sh) = screen()
                        Prefs.put("bubble_side", if (p.x + size / 2 < sw / 2) "left" else "right")
                        Prefs.put("bubble_yr", (p.y.toFloat() / (sh - size).coerceAtLeast(1)).coerceIn(0f, 1f))
                        place()
                    } else if (!longDone && e.action == MotionEvent.ACTION_UP) toggle()
                    update()
                }
            }
            true
        }
        runCatching { w.addView(v, p) }.onSuccess { wm = w; view = v; lp = p; place(); update() }.onFailure { stopSelf() }
    }

    private fun screen(): Pair<Int, Int> = Region.screen(this).let { it.x to it.y }

    /** 依「左／右邊＋高度比例」擺放，並避開最上面的狀態列與最下面的手勢列 */
    fun place() {
        val v = view ?: return; val p = lp ?: return; val w = wm ?: return
        val (sw, sh) = screen()
        val size = p.width
        val top = dp(40); val bottom = sh - size - dp(56)
        p.x = if (Prefs.str("bubble_side", "right") == "left") 0 else sw - size
        p.y = (top + Prefs.float("bubble_yr", 0.35f) * (bottom - top)).toInt().coerceIn(top, bottom.coerceAtLeast(top))
        runCatching { w.updateViewLayout(v, p) }
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        App.ui(300) { place() } // 轉橫／直之後重新擺回螢幕內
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

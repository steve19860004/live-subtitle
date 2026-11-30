package tw.local.subtitle

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** 讀畫面模式的「字幕範圍」：直向、橫向各存一組（比例 0~1） */
object Region {
    private fun key(land: Boolean) = if (land) "rgn_l" else "rgn_p"
    fun def(land: Boolean) = if (land) RectF(0.05f, 0.62f, 0.95f, 0.98f) else RectF(0f, 0.12f, 1f, 0.40f)

    fun get(land: Boolean): RectF = runCatching {
        val v = Prefs.str(key(land)).split(",").map { it.toFloat() }
        RectF(v[0], v[1], v[2], v[3]).takeIf { it.width() > 0.02f && it.height() > 0.02f }
    }.getOrNull() ?: def(land)

    fun set(land: Boolean, r: RectF) {
        Prefs.put(key(land), "${r.left},${r.top},${r.right},${r.bottom}")
        Prefs.put(if (land) "rgn_l_m" else "rgn_p_m", true)
    }
    /** 回到自動找字幕（清掉手動範圍） */
    fun reset() { for (k in listOf("rgn_l", "rgn_p")) Prefs.put(k, ""); for (k in listOf("rgn_l_m", "rgn_p_m")) Prefs.put(k, false) }

    /** 實際螢幕大小（含狀態列／導覽列，會跟著轉向）。用 DisplayManager，服務裡也拿得到正確方向 */
    fun screen(ctx: Context): android.graphics.Point {
        val d = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val pt = android.graphics.Point(); @Suppress("DEPRECATION") d.getRealSize(pt); return pt
    }

    /** 使用者手動框過的方向就用手動範圍，否則自動找字幕 */
    fun manual(land: Boolean) = Prefs.bool(if (land) "rgn_l_m" else "rgn_p_m")
    const val AUTO = "rgn_auto"
    fun auto(land: Boolean) = Prefs.bool(AUTO, true) && !manual(land)
}

/** 全螢幕框選視窗：在影片畫面上用手指拉出原字幕所在的範圍 */
object RegionPicker {
    private var view: View? = null

    @SuppressLint("ClickableViewAccessibility")
    fun show(ctx: Context) = App.ui {
        if (view != null || !Overlay.canDraw(ctx)) return@ui
        val c = ctx.applicationContext
        val wm = c.getSystemService(WindowManager::class.java)
        val dm = c.resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()

        val frame = FrameLayout(c)
        val pick = object : View(c) {
            var land = false
            var r = RectF()
            val dim = Paint().apply { color = Color.argb(120, 0, 0, 0) }
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dm.density * 3; color = Color.parseColor("#FFE0A800") }
            var sx = 0f; var sy = 0f
            override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = reload()
            /** 比例是以整個螢幕為準，換算成這個視窗內的座標 */
            fun reload() {
                val sc = Region.screen(c); land = sc.x > sc.y
                val loc = IntArray(2); getLocationOnScreen(loc)
                val n = Region.get(land)
                r = RectF(n.left * sc.x - loc[0], n.top * sc.y - loc[1], n.right * sc.x - loc[0], n.bottom * sc.y - loc[1])
                invalidate()
            }
            override fun onDraw(cv: Canvas) {
                cv.drawRect(0f, 0f, width.toFloat(), r.top, dim)
                cv.drawRect(0f, r.bottom, width.toFloat(), height.toFloat(), dim)
                cv.drawRect(0f, r.top, r.left, r.bottom, dim)
                cv.drawRect(r.right, r.top, width.toFloat(), r.bottom, dim)
                cv.drawRect(r, line)
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y }
                    MotionEvent.ACTION_MOVE -> {
                        r = RectF(minOf(sx, e.x), minOf(sy, e.y), maxOf(sx, e.x), maxOf(sy, e.y)); invalidate()
                    }
                }
                return true
            }
            fun save() {
                if (r.width() < dp(40) || r.height() < dp(16)) return
                val sc = Region.screen(c)
                val loc = IntArray(2); getLocationOnScreen(loc)
                Region.set(land, RectF((r.left + loc[0]) / sc.x, (r.top + loc[1]) / sc.y, (r.right + loc[0]) / sc.x, (r.bottom + loc[1]) / sc.y))
            }
        }
        frame.addView(pick, FrameLayout.LayoutParams(-1, -1))

        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply { setColor(Color.argb(220, 20, 20, 20)); cornerRadius = dp(12).toFloat() }
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        bar.addView(TextView(c).apply {
            text = "用手指拉出「原本字幕」出現的範圍\n（直向、橫向各記一組；框過就不再自動找）"; setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
        })
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun b(t: String, f: () -> Unit) = row.addView(Button(c).apply { text = t; isAllCaps = false; setOnClickListener { f() } })
        b("確定") { pick.save(); hide(); Overlay.notice("字幕範圍已儲存") }
        b("改回自動") { Region.reset(); hide(); Overlay.notice("已改回自動找字幕位置") }
        b("取消") { hide() }
        bar.addView(row)
        frame.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(48) })

        val p = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        runCatching { wm.addView(frame, p); view = frame }
    }

    fun hide() = App.ui {
        view?.let { v -> runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) } }
        view = null
    }
}

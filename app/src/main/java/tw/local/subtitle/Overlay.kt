package tw.local.subtitle

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout

/**
 * 懸浮字幕：一次只顯示一句、一定一行（太長就切段輪播），可選中文＋原文雙語同步。
 */
object Overlay {
    private var wm: WindowManager? = null
    private var root: LinearLayout? = null
    private var zhLine: SubLine? = null
    private var origLine: SubLine? = null
    private var lp: WindowManager.LayoutParams? = null

    private data class Part(val zh: String, val orig: String, val ms: Long)
    private val queue = ArrayDeque<Part>()
    private var showing = false
    /** 剛講完的一句至少留到這個時間，不會馬上被下一句的開頭蓋掉 */
    private var holdUntil = 0L
    private val hideTask = Runnable { zhLine?.unstick(); origLine?.unstick(); setText("", "") }
    private val nextTask = Runnable { showing = false; pump() }

    fun canDraw(ctx: Context) = Settings.canDrawOverlays(ctx)

    /** 懸浮字幕目前在螢幕上的位置（讀畫面模式用來排除自己的字） */
    @Volatile var bounds: android.graphics.Rect? = null
        private set

    // ---------- 字型與樣式 ----------
    fun typeface(i: Int = Prefs.int(Prefs.FONT, 0)): Typeface = when (i) {
        1 -> Typeface.create("serif", Typeface.BOLD)
        2 -> Typeface.create("sans-serif-black", Typeface.BOLD).let { if (it == Typeface.DEFAULT) Typeface.DEFAULT_BOLD else it }
        else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    val fontNames = listOf("黑體（標準清爽）", "明體（電影質感）", "粗黑體（醒目好讀）")

    @SuppressLint("ClickableViewAccessibility")
    fun show(ctx: Context) {
        App.ui {
            if (root != null || !canDraw(ctx)) return@ui
            val c = ctx.applicationContext
            val w = c.getSystemService(WindowManager::class.java)
            val r = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val o = SubLine(c, true); val z = SubLine(c, false)
            r.addView(o); r.addView(z)
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (Prefs.bool(Prefs.LOCK)) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = homeY(c)
                // 系統預設會替視窗移動加動畫：換句時字幕會從舊位置滑過去，看起來就是在跳
                if (android.os.Build.VERSION.SDK_INT >= 34) setCanPlayMoveAnimation(false)
            }
            // 上下拖曳調整位置
            var downY = 0f; var startY = 0
            r.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { dragging = true; downY = e.rawY; startY = p.y }
                    MotionEvent.ACTION_MOVE -> { p.y = (startY - (e.rawY - downY)).toInt().coerceAtLeast(0); runCatching { w.updateViewLayout(r, p) } }
                    MotionEvent.ACTION_UP -> { dragging = false; Prefs.put(Prefs.POS_Y, p.y) }
                    MotionEvent.ACTION_CANCEL -> dragging = false
                }
                true
            }
            r.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val loc = IntArray(2); v.getLocationOnScreen(loc)
                bounds = if (v.width > 2 && v.height > 2) android.graphics.Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height) else null
            }
            runCatching { w.addView(r, p) }.onSuccess {
                wm = w; root = r; zhLine = z; origLine = o; lp = p
                applyStyle()
            }
        }
    }

    private fun homeY(c: Context) = Prefs.int(Prefs.POS_Y, (c.resources.displayMetrics.heightPixels * 0.08f).toInt())
    private var dragging = false

    /** 讀畫面模式：蓋住影片原字幕（螢幕上 top～bottom 這一帶）就會讀不完整，自動移到它上面（不改使用者設定的位置） */
    fun avoid(top: Int, bottom: Int) {
        val b = bounds ?: return
        if (dragging || b.bottom <= top || b.top >= bottom) return
        App.ui {
            val r = root ?: return@ui; val p = lp ?: return@ui; val now = bounds ?: return@ui
            if (dragging || now.bottom <= top || now.top >= bottom) return@ui
            val up = now.bottom - top + 8
            if (now.top - up < 0) return@ui      // 上面沒有空間就不動
            p.y += up
            runCatching { wm?.updateViewLayout(r, p) }
        }
    }

    /** 換橫／直向：回到使用者設定的位置 */
    fun goHome() = App.ui {
        val r = root ?: return@ui; val p = lp ?: return@ui
        p.y = homeY(r.context)
        runCatching { wm?.updateViewLayout(r, p) }
    }

    fun hide() {
        App.ui {
            App.main.removeCallbacks(hideTask); App.main.removeCallbacks(nextTask)
            queue.clear(); showing = false
            root?.let { r -> runCatching { wm?.removeView(r) } }
            root = null; zhLine = null; origLine = null; wm = null; lp = null; bounds = null
        }
    }

    fun applyStyle() {
        App.ui {
            zhLine?.restyle(); origLine?.restyle()
            val r = root ?: return@ui; val p = lp ?: return@ui
            val lock = Prefs.bool(Prefs.LOCK)
            p.flags = if (lock) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                      else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { wm?.updateViewLayout(r, p) }
        }
    }

    private fun setText(zh: String, orig: String) {
        zhLine?.set(zh)
        origLine?.set(if (Prefs.bool(Prefs.BILINGUAL, true)) orig else "")
    }

    /** 即時（未完成）原文：只更新原文那一行 */
    fun partial(orig: String) {
        App.ui {
            if (!Prefs.bool(Prefs.BILINGUAL, true) || showing) return@ui
            val l = origLine ?: return@ui
            l.set(l.tail(orig))
            App.main.removeCallbacks(hideTask); App.main.postDelayed(hideTask, 4000)
        }
    }

    /** 小提示（錯誤、狀態） */
    fun notice(msg: String) = App.ui {
        if (root == null) return@ui
        queue.clear(); App.main.removeCallbacks(nextTask); showing = false
        zhLine?.set(zhLine!!.fit(msg)); origLine?.set("")
        App.main.removeCallbacks(hideTask); App.main.postDelayed(hideTask, 5000)
    }

    /** 一句完整字幕：切成「一行放得下」的段落依序播放 */
    /** 邊講邊出字：直接蓋掉目前顯示，只顯示最新的尾端（一行） */
    fun live(orig: String, zh: String) = App.ui {
        val z = zhLine ?: return@ui; val o = origLine ?: return@ui
        if (System.currentTimeMillis() < holdUntil) return@ui
        queue.clear(); App.main.removeCallbacks(nextTask); showing = false
        val oo = if (orig.trim() == zh.trim()) "" else orig
        // 邊講邊出時字幕框只會變寬、不會忽寬忽窄，文字起點固定，眼睛比較舒服
        z.sticky = true; o.sticky = true
        z.set(z.tail(zh.ifBlank { oo }))
        o.set(if (Prefs.bool(Prefs.BILINGUAL, true) && zh.isNotBlank()) o.tail(oo) else "")
        App.main.removeCallbacks(hideTask); App.main.postDelayed(hideTask, 4000)
    }

    /** wasLive=true：前面已經邊講邊顯示過，最終版只留最後一段，避免倒回去重播 */
    fun sentence(orig0: String, zh: String, wasLive: Boolean = false) = App.ui {
        val z = zhLine ?: return@ui; val o = origLine ?: return@ui
        if (zh.isBlank() && orig0.isBlank()) return@ui
        val orig = if (orig0.trim() == zh.trim()) "" else orig0
        val zParts = z.split(zh.ifBlank { orig })
        val oParts = splitProportional(o, orig, zParts.size)
        // 新句子進來就丟掉還沒播的舊段落，保持即時
        queue.clear(); App.main.removeCallbacks(nextTask); showing = false
        holdUntil = System.currentTimeMillis() + (500 + zParts.lastOrNull().orEmpty().length * 60L).coerceAtMost(1500)
        val start = if (wasLive) (zParts.size - 1).coerceAtLeast(0) else 0
        zParts.forEachIndexed { i, s ->
            if (i < start) return@forEachIndexed
            val ms = (700 + s.length * 150L).coerceIn(1000, 4000)
            queue.addLast(Part(s, oParts.getOrElse(i) { "" }, ms))
        }
        pump()
    }

    private fun pump() {
        if (showing) return
        val p = queue.removeFirstOrNull() ?: return
        showing = true
        zhLine?.unstick(); origLine?.unstick()
        setText(p.zh, p.orig)
        // 後面還有就縮短顯示時間追上進度
        val ms = if (queue.size >= 2) p.ms * 2 / 3 else p.ms
        App.main.removeCallbacks(hideTask)
        App.main.postDelayed(nextTask, ms)
        App.main.postDelayed(hideTask, ms + 2500)
    }

    /** 原文依中文段數按字詞比例切，讓中英同步換段 */
    private fun splitProportional(line: SubLine, orig: String, n: Int): List<String> {
        if (orig.isBlank()) return emptyList()
        if (n <= 1) return listOf(line.tail(orig))
        val spaced = orig.contains(' ')
        val tokens = if (spaced) orig.split(Regex("\\s+")) else orig.map { it.toString() }
        val per = Math.ceil(tokens.size / n.toDouble()).toInt().coerceAtLeast(1)
        return tokens.chunked(per).map { line.tail(it.joinToString(if (spaced) " " else "")) }
    }

    // ---------- 單行字幕元件：描邊字＋半透明圓角底 ----------
    class SubLine(ctx: Context, private val isOrig: Boolean) : View(ctx) {
        private var text = ""
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = Color.BLACK }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dm = ctx.resources.displayMetrics
        private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, dm)
        private val padH get() = px(14f)
        private val padV get() = px(if (isOrig) 3f else 5f)

        init { restyle() }

        fun restyle() {
            val base = Prefs.int(Prefs.SIZE, 20).toFloat()
            val size = if (isOrig) base * 0.72f else base
            val tf = if (isOrig) Typeface.create("sans-serif", Typeface.NORMAL) else typeface()
            for (p in listOf(fill, stroke)) {
                p.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, dm)
                p.typeface = tf
                p.letterSpacing = if (isOrig) 0.01f else 0.06f // 中文略加字距，較易讀
            }
            fill.color = if (isOrig) Color.parseColor("#FFE8E8E8") else Color.WHITE
            stroke.strokeWidth = fill.textSize * 0.11f
            bg.color = Color.argb((Prefs.int(Prefs.BG, 45) * 2.55f).toInt(), 0, 0, 0)
            requestLayout(); invalidate()
        }

        private val maxW get() = dm.widthPixels - px(24f) - padH * 2

        fun set(s: String) { if (s != text) { text = s; requestLayout(); invalidate() } }

        /** 邊講邊出時維持最寬寬度，避免字幕框一直縮放 */
        var sticky = false
        private var minW = 0
        fun unstick() { if (sticky || minW > 0) { sticky = false; minW = 0; requestLayout() } }

        /** 太長時只保留尾端（即時原文用） */
        fun tail(s: String): String {
            if (fill.measureText(s) <= maxW) return s
            var i = 0
            while (i < s.length && fill.measureText("…" + s.substring(i)) > maxW) i++
            return "…" + s.substring(i)
        }

        fun fit(s: String): String {
            if (fill.measureText(s) <= maxW) return s
            var e = s.length
            while (e > 0 && fill.measureText(s.substring(0, e) + "…") > maxW) e--
            return s.substring(0, e) + "…"
        }

        /** 把一句切成每段都塞得進一行；優先在標點切 */
        fun split(s0: String): List<String> = Wrap.split(s0, maxW) { fill.measureText(it) }

        override fun onMeasure(w: Int, h: Int) {
            if (text.isEmpty()) { setMeasuredDimension(1, 1); return }
            val fm = fill.fontMetrics
            var tw = (fill.measureText(text) + padH * 2).toInt() + 2
            if (sticky) { tw = maxOf(tw, minW); minW = tw }
            val th = (fm.descent - fm.ascent) + padV * 2
            setMeasuredDimension(tw, th.toInt() + (if (isOrig) 0 else 2))
        }

        override fun onDraw(c: Canvas) {
            if (text.isEmpty()) return
            val r = RectF(0f, 0f, width.toFloat(), height.toFloat() - (if (isOrig) 0 else 2))
            if (bg.alpha > 0) c.drawRoundRect(r, px(8f), px(8f), bg)
            val fm = fill.fontMetrics
            val y = padV - fm.ascent
            c.drawText(text, padH, y, stroke)
            c.drawText(text, padH, y, fill)
        }
    }
}

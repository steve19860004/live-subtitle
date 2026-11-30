package tw.local.subtitle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * 讀畫面字幕模式：
 *  用同一個「螢幕擷取」授權取得畫面 → 只看使用者框選的字幕範圍 → 手機上文字辨識（ML Kit）
 *  → 手機上翻譯 → 簡轉繁 → 懸浮字幕。
 *  不需要 Shizuku、不需要無障礙；影片本身有字幕（YouTube CC、遊戲對話字幕）時最準。
 */
class ScreenReader(private val ctx: Context, private val mp: MediaProjection) {
    private val thread = HandlerThread("screen-ocr").apply { start() }
    private val h = Handler(thread.looper)
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var capW = 0
    private var capH = 0
    @Volatile var paused = false
    @Volatile private var running = false

    private var recognizer: TextRecognizer? = null

    // 去重與穩定判斷
    private var lastHash = 0L
    private var prevKey = ""
    private var lastEmitKey = ""
    private var lastEmitAt = 0L
    private var lastReadAt = System.currentTimeMillis()
    private var warned = false

    fun start() {
        running = true
        val l = Prefs.lang
        if (l !in listOf("auto", "multi")) Tr.prepare(l)
        if (l in listOf("ru", "uk", "ar", "th"))
            Overlay.notice("讀畫面模式還不認得${Prefs.langLabel(l)}文字，請改用「聽聲音」")
        h.post {
            runCatching {
                recognizer = TextRecognition.getClient(when (l) {
                    "auto", "multi", "ja" -> JapaneseTextRecognizerOptions.Builder().build() // 日文辨識也認得漢字與英文字母
                    "ko" -> KoreanTextRecognizerOptions.Builder().build()
                    "zh", "yue" -> ChineseTextRecognizerOptions.Builder().build()
                    "hi" -> DevanagariTextRecognizerOptions.Builder().build()
                    else -> TextRecognizerOptions.DEFAULT_OPTIONS // 英法德西等拉丁字母語言
                })
                setup()
            }.onFailure { Overlay.notice("讀畫面啟動失敗：${it.message}"); running = false; return@post }
            tick()
        }
    }

    fun stop() {
        running = false
        h.post {
            runCatching { vd?.release() }; vd = null
            runCatching { reader?.close() }; reader = null
            runCatching { recognizer?.close() }; recognizer = null
            thread.quitSafely()
        }
        Tr.closeAll()
    }

    private fun realSize(): Point = Region.screen(ctx)

    /** 建立／依螢幕方向調整擷取畫面（用一半解析度，夠辨識字幕又省電） */
    private fun setup() {
        val s = realSize()
        val w = (s.x / 2) and 1.inv()
        val hh = (s.y / 2) and 1.inv()
        if (w == capW && hh == capH && vd != null) return
        val r = ImageReader.newInstance(w, hh, PixelFormat.RGBA_8888, 2)
        val dpi = ctx.resources.displayMetrics.densityDpi / 2
        val old = reader
        if (vd == null) {
            vd = mp.createVirtualDisplay("subtitle-ocr", w, hh, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
        } else {
            vd!!.resize(w, hh, dpi); vd!!.surface = r.surface
        }
        reader = r; capW = w; capH = hh
        runCatching { old?.close() }
    }

    private fun tick() {
        if (!running) return
        if (!paused) runCatching { step() }
        h.postDelayed({ tick() }, 450)
    }

    /** 給通知顯示的狀態（方便使用者回報問題） */
    @Volatile var status: String = "讀畫面：準備中…"
        private set
    private var frames = 0
    private var lastShown = ""

    // ---- 自動找字幕位置 ----
    private val history = ArrayDeque<Set<String>>()  // 最近幾張畫面出現過的文字
    private var band: android.graphics.RectF? = null  // 已鎖定的字幕範圍（比例）
    private var bandLand = false
    private var cand: android.graphics.RectF? = null
    private var candHits = 0

    private fun norm(t: String) = t.filter { it.isLetterOrDigit() }.lowercase()

    private fun step() {
        setup() // 轉橫／直時重建
        val img = reader?.acquireLatestImage() ?: return
        val raw: Bitmap
        try {
            val pl = img.planes[0]
            val rowPx = pl.rowStride / pl.pixelStride
            val b = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            b.copyPixelsFromBuffer(pl.buffer)
            raw = b
        } finally { img.close() }
        frames++

        val land = capW > capH
        if (band != null && bandLand != land) { band = null; cand = null; candHits = 0; history.clear() }
        val auto = Region.auto(land)
        val scanning = auto && band == null
        val rf = when {
            !auto -> Region.get(land)
            band != null -> band!!
            else -> android.graphics.RectF(0f, 0.04f, 1f, 1f) // 掃整個畫面（略過狀態列）
        }
        val x = (rf.left * capW).toInt().coerceIn(0, capW - 2)
        val y = (rf.top * capH).toInt().coerceIn(0, capH - 2)
        val cw = ((rf.right - rf.left) * capW).toInt().coerceIn(2, capW - x)
        val ch = ((rf.bottom - rf.top) * capH).toInt().coerceIn(2, capH - y)
        val crop = Bitmap.createBitmap(raw, x, y, cw, ch).copy(Bitmap.Config.ARGB_8888, true)
        raw.recycle()

        // 把自己的懸浮字幕塗黑，避免讀到自己翻出來的字
        Overlay.bounds?.let { o ->
            val sx = capW.toFloat() / realSize().x
            val rr = Rect(((o.left - 6) * sx).toInt() - x, ((o.top - 6) * sx).toInt() - y,
                ((o.right + 6) * sx).toInt() - x, ((o.bottom + 6) * sx).toInt() - y)
            if (Rect.intersects(rr, Rect(0, 0, cw, ch))) Canvas(crop).drawRect(rr, Paint().apply { color = Color.BLACK })
        }

        // 畫面沒變就不用再辨識（省電）
        val hash = quickHash(crop)
        if (hash == lastHash) { crop.recycle(); idleCheck(); return }
        lastHash = hash

        val rec = recognizer ?: return
        val res = runCatching { Tasks.await(rec.process(InputImage.fromBitmap(crop, 0)), 3, TimeUnit.SECONDS) }
        crop.recycle()
        if (res.isFailure) { status = "文字辨識失敗：${res.exceptionOrNull()?.message}"; return }
        val all = res.getOrNull()?.textBlocks.orEmpty().flatMap { it.lines }
            .filter { it.text.isNotBlank() && it.boundingBox != null }
            .sortedBy { it.boundingBox!!.top }

        val mode = if (!auto) "手動範圍" else if (band != null) "自動（已找到字幕位置）" else "自動找字幕位置中"
        val lines = if (scanning) detect(all, cw, ch, y) else all
        if (scanning && lines.isNotEmpty()) {
            // 連續兩次在差不多的高度找到字幕 → 鎖定這一帶，之後只讀這裡（較快、較省電）
            val top = lines.minOf { it.boundingBox!!.top } + y
            val bot = lines.maxOf { it.boundingBox!!.bottom } + y
            val lh = lines.maxOf { it.boundingBox!!.height() }.coerceAtLeast(8)
            val c = android.graphics.RectF(0.02f, (top - lh * 1.6f) / capH, 0.98f, (bot + lh * 0.8f) / capH)
            val prev = cand
            candHits = if (prev != null && Math.abs(prev.centerY() - c.centerY()) < 0.08f) candHits + 1 else 1
            cand = c
            if (candHits >= 2) {
                band = android.graphics.RectF(c.left, c.top.coerceAtLeast(0.04f), c.right, c.bottom.coerceAtMost(1f))
                bandLand = land
                Overlay.notice("已自動找到字幕位置")
            }
        }

        val latin = lines.joinToString("") { it.text }.let { t -> t.count { it in 'a'..'z' || it in 'A'..'Z' } > t.length / 2 }
        val text = lines.joinToString(if (latin) " " else "") { it.text.trim() }.trim()
        val key = norm(text)
        status = "已讀 $frames 張畫面｜$mode｜" + when {
            key.length >= 2 -> "最後讀到：${text.take(24)}"
            all.isNotEmpty() && scanning -> "畫面上有字，但還沒找到在變動的字幕"
            all.isNotEmpty() -> "範圍內有字但太短"
            else -> "範圍內沒有讀到字"
        }
        if (key.length < 2) { prevKey = ""; idleCheck(); return }
        lastReadAt = System.currentTimeMillis()

        // 同一句連續讀到兩次才送出（避免逐字跳出的字幕一直重翻）；一直變動時最多 2.5 秒送一次
        val now = System.currentTimeMillis()
        val stable = key == prevKey || scanning
        prevKey = key
        if (key == lastEmitKey) return
        if (!stable && now - lastEmitAt < 2500) return
        lastEmitKey = key; lastEmitAt = now
        deliver(text)
    }

    /**
     * 自動找字幕：字幕的特徵是「一直在換」且「左右置中」；標題、按鈕、留言這些固定的字會被排除。
     * 回傳這一張畫面裡最像字幕的那一群文字行。
     */
    private fun detect(all: List<com.google.mlkit.vision.text.Text.Line>, w: Int, h: Int, offY: Int):
        List<com.google.mlkit.vision.text.Text.Line> {
        val keys = all.map { norm(it.text) }.filter { it.length >= 2 }.toSet()
        val seen = history.flatten().toSet()
        history.addLast(keys); while (history.size > 4) history.removeFirst()
        if (history.size < 2) return emptyList() // 先看幾張，才知道哪些字是固定不動的
        val fresh = all.filter { l ->
            val b = l.boundingBox!!
            val k = norm(l.text)
            k.length >= 2 && k !in seen &&
                Math.abs(b.centerX() - w / 2f) < w * 0.22f &&      // 置中
                b.width() > w * 0.06f && b.height() < h * 0.12f
        }
        if (fresh.isEmpty()) return emptyList()
        // 上下相鄰的行算同一組（兩行字幕）
        val groups = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
        for (l in fresh) {
            val g = groups.lastOrNull()
            val last = g?.last()?.boundingBox
            if (g != null && last != null && l.boundingBox!!.top - last.bottom < last.height() * 1.5f) g += l else groups += mutableListOf(l)
        }
        val c = cand
        return groups.maxByOrNull { g ->
            var score = g.sumOf { it.text.length }.toFloat()
            if (c != null) {
                val cy = (g.first().boundingBox!!.top + offY).toFloat() / capH
                if (Math.abs(cy - c.centerY()) < 0.1f) score *= 3 // 偏好上次找到的位置
            }
            score
        } ?: emptyList()
    }

    private fun idleCheck() {
        // 鎖定的位置 25 秒都讀不到字：可能換影片或轉向了，重新自動找
        if (band != null && System.currentTimeMillis() - lastReadAt > 25_000) {
            band = null; cand = null; candHits = 0; history.clear(); lastReadAt = System.currentTimeMillis()
        }
        if (!warned && System.currentTimeMillis() - lastReadAt > 20_000) {
            warned = true
            Overlay.notice("還沒讀到字幕：確認影片有開字幕；下拉通知可看讀取狀態，或按「框選字幕範圍」手動框")
        }
    }

    private fun quickHash(b: Bitmap): Long {
        var acc = 1125899906842597L
        val stepX = (b.width / 48).coerceAtLeast(1)
        val stepY = (b.height / 16).coerceAtLeast(1)
        var yy = 0
        while (yy < b.height) {
            var xx = 0
            while (xx < b.width) { acc = 31 * acc + (b.getPixel(xx, yy) and 0xF0F0F0); xx += stepX }
            yy += stepY
        }
        return acc
    }

    private fun deliver(text: String) {
        val l = if (Prefs.lang in listOf("auto", "multi")) Tr.detect(text) else Prefs.lang
        val zh = Tr.toZh(text, l) ?: ""
        if (l == "zh" || l == "yue") show("", zh) else show(text, zh)
    }

    private fun show(orig: String, zh: String) {
        Overlay.sentence(orig, zh)
        Transcript.add(orig, zh, 0f)
    }
}

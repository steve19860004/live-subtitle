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

    private fun step() {
        setup() // 轉橫／直時重建
        val img = reader?.acquireLatestImage() ?: return
        val full: Bitmap
        try {
            val pl = img.planes[0]
            val ps = pl.pixelStride
            val rowPx = pl.rowStride / ps
            val b = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            b.copyPixelsFromBuffer(pl.buffer)
            full = b
        } finally { img.close() }

        val land = capW > capH
        val rf = Region.get(land)
        val x = (rf.left * capW).toInt().coerceIn(0, capW - 2)
        val y = (rf.top * capH).toInt().coerceIn(0, capH - 2)
        val cw = ((rf.right - rf.left) * capW).toInt().coerceIn(2, capW - x)
        val ch = ((rf.bottom - rf.top) * capH).toInt().coerceIn(2, capH - y)
        val crop = Bitmap.createBitmap(full, x, y, cw, ch).copy(Bitmap.Config.ARGB_8888, true)
        full.recycle()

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
        val res = runCatching { Tasks.await(rec.process(InputImage.fromBitmap(crop, 0)), 3, TimeUnit.SECONDS) }.getOrNull()
        crop.recycle()
        val lines = res?.textBlocks.orEmpty()
            .flatMap { it.lines }
            .sortedBy { it.boundingBox?.top ?: 0 }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
        val latin = lines.joinToString("").count { it in 'a'..'z' || it in 'A'..'Z' } > lines.joinToString("").length / 2
        val text = lines.joinToString(if (latin) " " else "").trim()
        val key = text.filter { it.isLetterOrDigit() }.lowercase()
        if (key.length < 2) { prevKey = ""; idleCheck(); return }
        lastReadAt = System.currentTimeMillis()

        // 同一句連續讀到兩次才送出（避免逐字跳出的字幕一直重翻）；一直變動時最多 2.5 秒送一次
        val now = System.currentTimeMillis()
        val stable = key == prevKey
        prevKey = key
        if (key == lastEmitKey) return
        if (!stable && now - lastEmitAt < 2500) return
        lastEmitKey = key; lastEmitAt = now
        deliver(text)
    }

    private fun idleCheck() {
        if (!warned && System.currentTimeMillis() - lastReadAt > 20_000) {
            warned = true
            Overlay.notice("還沒讀到字幕：確認影片有開字幕，或從通知按「框選字幕範圍」")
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

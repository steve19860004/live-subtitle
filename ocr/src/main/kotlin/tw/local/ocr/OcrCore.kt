package tw.local.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PP-OCRv5 mobile 文字辨識（和電腦版 RapidOCR 同一組模型）：
 *  偵測（DB）找出每一行字的位置 → 辨識（CTC）讀出文字。
 *  輸入是 ARGB 像素陣列（Android Bitmap.getPixels／Java BufferedImage.getRGB 的格式）。
 */
class OcrCore(detPath: String, recPath: String, threads: Int = 4) : AutoCloseable {
    data class Line(val text: String, val score: Float, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val height get() = bottom - top
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
    private val det = env.createSession(detPath, opts)
    private val rec = env.createSession(recPath, opts)
    /** 字典存在模型的 metadata 裡；前面補 blank、最後補空白（同 RapidOCR） */
    private val chars: List<String> = run {
        val raw = rec.metadata.customMetadata["character"] ?: error("辨識模型缺少字典")
        // 同 Python splitlines()：結尾的換行不能多出一個空字元，否則「空白」會對錯位置、英文字全黏在一起
        val dict = raw.replace("\r\n", "\n").split("\n").dropLastWhile { it.isEmpty() }
        listOf("blank") + dict + listOf(" ")
    }

    var maxSide = 960
    /** 除錯用：最後一次的框數與每框原始辨識結果 */
    var debug = ""

    fun run(px: IntArray, w: Int, h: Int, minScore: Float = 0.5f): List<Line> {
        val boxes = detect(px, w, h)
        val dbg = StringBuilder("boxes=${boxes.size} chars=${chars.size} ")
        val out = ArrayList<Line>()
        for (b in boxes) {
            val (t, s) = recognize(px, w, h, b) ?: continue
            dbg.append("[${b.joinToString(",")}:'$t' ${"%.2f".format(s)} raw='$lastRaw'] ")
            if (t.isBlank() || s < minScore) continue
            out += Line(t.trim(), s, b[0], b[1], b[2], b[3])
        }
        debug = dbg.toString()
        // 由上到下、同一行由左到右
        val avgH = out.map { it.height }.average().takeIf { !it.isNaN() } ?: 1.0
        return out.sortedWith(compareBy({ (it.top / (avgH / 2)).toInt() }, { it.left }))
    }

    // ---------------- 偵測 ----------------
    private fun detect(px: IntArray, w: Int, h: Int): List<IntArray> {
        val ratio = if (max(w, h) > maxSide) maxSide.toFloat() / max(w, h) else 1f
        val rw = max(32, (w * ratio / 32f).roundToInt() * 32)
        val rh = max(32, (h * ratio / 32f).roundToInt() * 32)
        val input = toChw(px, w, h, 0, 0, w, h, rw, rh)
        val prob = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, rh.toLong(), rw.toLong())).use { t ->
            det.run(mapOf(det.inputNames.first() to t)).use { r ->
                val o = r[0] as OnnxTensor
                val fb = o.floatBuffer; FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
        // 二值化＋2x2 膨脹（同 PaddleOCR use_dilation）
        val bin = BooleanArray(rw * rh)
        for (y in 0 until rh) for (x in 0 until rw) {
            var on = false
            loop@ for (dy in 0..1) for (dx in 0..1) {
                val yy = y - dy; val xx = x - dx
                if (yy >= 0 && xx >= 0 && prob[yy * rw + xx] > 0.3f) { on = true; break@loop }
            }
            bin[y * rw + x] = on
        }
        // 連通區塊 → 外框
        val seen = BooleanArray(rw * rh)
        val stack = IntArray(rw * rh)
        val boxes = ArrayList<IntArray>()
        val sx = w.toFloat() / rw; val sy = h.toFloat() / rh
        for (i in bin.indices) {
            if (!bin[i] || seen[i]) continue
            var sp = 0; stack[sp++] = i; seen[i] = true
            var x0 = rw; var y0 = rh; var x1 = 0; var y1 = 0; var sum = 0f; var n = 0
            while (sp > 0) {
                val c = stack[--sp]; val cx = c % rw; val cy = c / rw
                x0 = min(x0, cx); x1 = max(x1, cx); y0 = min(y0, cy); y1 = max(y1, cy)
                sum += prob[c]; n++
                if (cx > 0) { val k = c - 1; if (bin[k] && !seen[k]) { seen[k] = true; stack[sp++] = k } }
                if (cx < rw - 1) { val k = c + 1; if (bin[k] && !seen[k]) { seen[k] = true; stack[sp++] = k } }
                if (cy > 0) { val k = c - rw; if (bin[k] && !seen[k]) { seen[k] = true; stack[sp++] = k } }
                if (cy < rh - 1) { val k = c + rw; if (bin[k] && !seen[k]) { seen[k] = true; stack[sp++] = k } }
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (min(bw, bh) < 3 || sum / n < 0.5f) continue
            // DB unclip：外擴距離 = 面積 × 1.6 ÷ 周長
            val d = bw * bh * 1.6f / (2f * (bw + bh))
            val l = ((x0 - d) * sx).toInt().coerceIn(0, w - 1)
            val t = ((y0 - d) * sy).toInt().coerceIn(0, h - 1)
            val r = ((x1 + 1 + d) * sx).toInt().coerceIn(l + 1, w)
            val b = ((y1 + 1 + d) * sy).toInt().coerceIn(t + 1, h)
            if (r - l >= 4 && b - t >= 4) boxes += intArrayOf(l, t, r, b)
        }
        return boxes
    }

    // ---------------- 辨識 ----------------
    private fun recognize(px: IntArray, w: Int, h: Int, b: IntArray): Pair<String, Float>? {
        val bw = b[2] - b[0]; val bh = b[3] - b[1]
        if (bw <= 0 || bh <= 0) return null
        val th = 48
        val tw = min(3200, max(8, ceil(th * bw.toFloat() / bh).toInt()))
        val input = toChw(px, w, h, b[0], b[1], bw, bh, tw, th)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, th.toLong(), tw.toLong())).use { t ->
            rec.run(mapOf(rec.inputNames.first() to t)).use { r ->
                val o = r[0] as OnnxTensor
                val shape = o.info.shape // [1, T, C]
                val T = shape[1].toInt(); val C = shape[2].toInt()
                val fb = o.floatBuffer
                val out = ArrayList<String>(); val pos = ArrayList<Int>()
                var last = -1; var ps = 0f; var pn = 0
                for (i in 0 until T) {
                    var best = 0; var bv = -Float.MAX_VALUE
                    for (c in 0 until C) { val v = fb.get(i * C + c); if (v > bv) { bv = v; best = c } }
                    if (best != 0 && best != last && best < chars.size) { out += chars[best]; pos += i; ps += bv; pn++ }
                    last = best
                }
                lastRaw = out.joinToString("|") + " pos=" + pos.joinToString(",") + " T=$T C=$C"
                addSpaces(out, pos) to (if (pn > 0) ps / pn else 0f)
            }
        }
    }

    /**
     * 模型常把英文單字黏在一起（沒輸出空白）：用字和字在畫面上的間距補回空白。
     * 只用在拉丁、西里爾、韓文這些字和字之間本來就有空白的文字；中文、日文不加。
     */
    private var lastRaw = ""

    private fun addSpaces(out: List<String>, pos: List<Int>): String {
        val text = out.joinToString("")
        if (out.size < 4 || out.contains(" ")) return text
        val spaced = text.count { it in 'a'..'z' || it in 'A'..'Z' || it in '\u0400'..'\u04FF' || it in '\uAC00'..'\uD7AF' }
        if (spaced < text.length / 2) return text
        val gaps = (1 until pos.size).map { pos[it] - pos[it - 1] }
        val med = gaps.sorted()[gaps.size / 2].coerceAtLeast(1)
        val sb = StringBuilder(out[0])
        for (i in 1 until out.size) {
            if (gaps[i - 1] >= maxOf(med * 1.8f, med + 2f)) sb.append(' ')
            sb.append(out[i])
        }
        return sb.toString()
    }

    /** 裁切＋雙線性縮放 → CHW、BGR、(v/255-0.5)/0.5 */
    private fun toChw(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, cw: Int, ch: Int, ow: Int, oh: Int): FloatArray {
        val out = FloatArray(3 * ow * oh)
        val plane = ow * oh
        val fx = cw.toFloat() / ow; val fy = ch.toFloat() / oh
        for (y in 0 until oh) {
            val syf = ((y + 0.5f) * fy - 0.5f).coerceIn(0f, (ch - 1).toFloat())
            val y0 = syf.toInt(); val y1 = min(y0 + 1, ch - 1); val wy = syf - y0
            for (x in 0 until ow) {
                val sxf = ((x + 0.5f) * fx - 0.5f).coerceIn(0f, (cw - 1).toFloat())
                val x0 = sxf.toInt(); val x1 = min(x0 + 1, cw - 1); val wx = sxf - x0
                val p00 = px[(cy + y0) * w + cx + x0]; val p01 = px[(cy + y0) * w + cx + x1]
                val p10 = px[(cy + y1) * w + cx + x0]; val p11 = px[(cy + y1) * w + cx + x1]
                val o = y * ow + x
                for ((ci, sh) in intArrayOf(0, 8, 16).withIndex()) { // B, G, R
                    val v = ((p00 shr sh and 255) * (1 - wx) + (p01 shr sh and 255) * wx) * (1 - wy) +
                        ((p10 shr sh and 255) * (1 - wx) + (p11 shr sh and 255) * wx) * wy
                    out[ci * plane + o] = (v / 255f - 0.5f) / 0.5f
                }
            }
        }
        return out
    }

    override fun close() { runCatching { det.close() }; runCatching { rec.close() }; runCatching { opts.close() } }

    companion object {
        private const val BASE = "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx"

        /**
         * 中、日、英、法德西越印尼等拉丁字母語言：PP-OCRv6 small 多語言模型（較新、會正確輸出單字間的空白）。
         * 韓、俄、阿拉伯、印地、泰文：PP-OCRv5 mobile 各語言模型。
         */
        private fun v6(lang: String) = lang !in setOf("ko", "ru", "uk", "ar", "hi", "th")

        fun detFile(lang: String) = if (v6(lang)) "PP-OCRv6_det_small.onnx" else "ch_PP-OCRv5_det_mobile.onnx"

        fun recFile(lang: String): String = if (v6(lang)) "PP-OCRv6_rec_small.onnx" else when (lang) {
            "ko" -> "korean"; "ru", "uk" -> "cyrillic"; "ar" -> "arabic"; "hi" -> "devanagari"; else -> "th"
        } + "_PP-OCRv5_rec_mobile.onnx"

        fun url(file: String) = "$BASE/" + (if (file.startsWith("PP-OCRv6")) "PP-OCRv6/" else "PP-OCRv5/") +
            (if (file.contains("_det_")) "det/" else "rec/") + file
    }
}

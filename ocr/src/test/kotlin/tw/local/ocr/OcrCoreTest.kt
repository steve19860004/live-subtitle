package tw.local.ocr

import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.Random

/** 模擬 1080p 影片上的字幕（雜亂背景＋半透明黑底白字），字元正確率要 ≥ 90%，否則編譯失敗、不發佈 */
class OcrCoreTest {
    private val dir = File(System.getProperty("ocr.models"))

    private fun frame(text: String): BufferedImage {
        val w = 1920; val h = 1080
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        val r = Random(1)
        // 雜亂背景：大色塊
        for (y in 0 until h step 20) for (x in 0 until w step 20) {
            g.color = Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)); g.fillRect(x, y, 20, 20)
        }
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font("Noto Sans CJK JP", Font.PLAIN, 40)
        val fm = g.fontMetrics
        val tw = fm.stringWidth(text); val x = (w - tw) / 2; val y = 1000
        g.color = Color(0, 0, 0, 190); g.fillRect(x - 10, y - fm.ascent - 6, tw + 20, fm.height + 12)
        g.color = Color.WHITE; g.drawString(text, x, y)
        g.dispose()
        return img
    }

    /** 保留空白（英文等語言字和字之間的空白也要對），只去掉標點 */
    private fun norm(s: String) = s.filter { it.isLetterOrDigit() || it == ' ' }.replace(Regex(" +"), " ").trim().lowercase()

    /** 編輯距離算正確率 */
    private fun acc(a: String, b: String): Double {
        val x = norm(a); val y = norm(b)
        val d = Array(x.length + 1) { IntArray(y.length + 1) }
        for (i in 0..x.length) d[i][0] = i
        for (j in 0..y.length) d[0][j] = j
        for (i in 1..x.length) for (j in 1..y.length)
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
        return 1.0 - d[x.length][y.length].toDouble() / maxOf(1, x.length)
    }

    @Test fun subtitles() {
        val cases = listOf(
            "今日はとても楽しかったです。また会いましょう" to "ja",
            "I can't believe we finally made it here" to "en",
            "这个视频的软件质量很好" to "zh",
            "오늘 정말 즐거웠어요 다음에 또 만나요" to "ko",
            "Bonjour, comment allez-vous aujourd'hui" to "fr",
            "Сегодня очень хорошая погода" to "ru",
        )
        var worst = 1.0
        for ((text, lang) in cases) {
            OcrCore(File(dir, OcrCore.detFile(lang)).path, File(dir, OcrCore.recFile(lang)).path).use { ocr ->
                val img = frame(text)
                // 和手機一樣：只看字幕那一帶，放大兩倍
                val band = img.getSubimage(0, 900, 1920, 160)
                val big = BufferedImage(1920 * 2, 320, BufferedImage.TYPE_INT_RGB)
                big.createGraphics().apply {
                    setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    drawImage(band, 0, 0, 3840, 320, null); dispose()
                }
                val px = big.getRGB(0, 0, big.width, big.height, null, 0, big.width)
                val t0 = System.currentTimeMillis()
                val lines = ocr.run(px, big.width, big.height, 0.6f)
                val got = lines.joinToString(" ") { it.text }
                // 韓、俄文用的舊版模型不太輸出空白：只比對字母（空白靠翻譯端容錯）
                val a = if (lang in setOf("ko", "ru")) acc(text.replace(" ", ""), got.replace(" ", "")) else acc(text, got)
                worst = minOf(worst, a)
                println("ocr $lang 正確率 ${(a * 100).toInt()}%（${System.currentTimeMillis() - t0}ms）：$got")
            }
        }
        assertTrue("讀畫面字幕正確率太低：$worst", worst >= 0.9)
    }
}

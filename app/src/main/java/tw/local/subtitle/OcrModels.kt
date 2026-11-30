package tw.local.subtitle

import tw.local.ocr.OcrCore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 讀畫面用的文字辨識模型（PP-OCRv5 mobile）：中日英與拉丁字母語言約 31MB（PP-OCRv6），韓俄等約 13MB（PP-OCRv5），第一次用到才下載 */
object OcrModels {
    val dir: File get() = File(App.app.filesDir, "ocr").apply { mkdirs() }
    fun det(lang: String) = File(dir, OcrCore.detFile(lang))
    fun rec(lang: String) = File(dir, OcrCore.recFile(lang))

    fun ready(lang: String) = det(lang).length() > 1_000_000 && rec(lang).length() > 1_000_000

    /** 同步下載（請在背景執行緒呼叫）；progress 給 0~100 */
    fun download(lang: String, progress: (Int) -> Unit) {
        for (f in listOf(det(lang), rec(lang))) {
            if (f.length() > 1_000_000) continue
            fetch(OcrCore.url(f.name), f, progress)
        }
    }

    private fun fetch(url: String, dest: File, progress: (Int) -> Unit) {
        var u = URL(url)
        var c: HttpURLConnection
        var n = 0
        while (true) {
            c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000; c.readTimeout = 30000
            val code = c.responseCode
            if (code in 300..399 && n++ < 6) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); continue }
            if (code != 200) throw Exception("下載失敗 HTTP $code")
            break
        }
        val total = c.contentLengthLong
        val part = File(dest.path + ".part")
        part.outputStream().use { out ->
            c.inputStream.use { ins ->
                val buf = ByteArray(128 * 1024); var got = 0L
                while (true) {
                    val r = ins.read(buf); if (r < 0) break
                    out.write(buf, 0, r); got += r
                    if (total > 0) progress((got * 100 / total).toInt())
                }
            }
        }
        if (!part.renameTo(dest)) throw Exception("存檔失敗")
    }

    fun delete() { dir.deleteRecursively() }
}

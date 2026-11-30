package tw.local.subtitle

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * SenseVoice 離線辨識模型（中／英／日／韓／粵，約 240MB）下載管理。
 * 下載一次後永久存在手機，之後完全離線辨識。支援續傳與鏡像站。
 */
object ModelManager {
    private const val REPO = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
    private val hosts = listOf("https://huggingface.co", "https://hf-mirror.com")
    private val files = listOf("tokens.txt", "model.int8.onnx")

    val dir: File get() = File(App.app.filesDir, "sensevoice")
    val modelFile get() = File(dir, "model.int8.onnx")
    val tokensFile get() = File(dir, "tokens.txt")

    @Volatile var downloading = false; private set
    @Volatile var done = 0L; private set
    @Volatile var total = 0L; private set
    @Volatile var error = ""; private set

    fun ready() = File(dir, "ok").exists() && modelFile.length() > 100_000_000 && tokensFile.exists()

    fun progressText(): String = when {
        ready() -> "辨識模型：已下載（${modelFile.length() / 1_048_576} MB）"
        downloading -> if (total > 0) "下載中… ${done / 1_048_576} / ${total / 1_048_576} MB（${done * 100 / total}%）" else "連線中…"
        error.isNotEmpty() -> "下載失敗：$error"
        else -> "辨識模型：尚未下載（約 240MB，建議用 Wi-Fi）"
    }

    fun start(onEnd: (Boolean) -> Unit = {}) {
        if (downloading || ready()) { onEnd(ready()); return }
        downloading = true; error = ""; done = 0; total = 0
        Thread {
            val ok = runCatching { downloadAll() }.onFailure { error = it.message ?: it.toString() }.isSuccess
            downloading = false
            if (ok) File(dir, "ok").writeText("1")
            App.ui { onEnd(ok) }
        }.apply { isDaemon = true; start() }
    }

    fun delete() { dir.deleteRecursively() }

    private fun downloadAll() {
        dir.mkdirs()
        for (f in files) {
            var last: Exception? = null
            var ok = false
            for (h in hosts) {
                try { fetch("$h/$REPO/resolve/main/$f", File(dir, f)); ok = true; break }
                catch (e: Exception) { last = e }
            }
            if (!ok) throw last ?: Exception("無法連線")
        }
    }

    /** 續傳下載：先寫到 .part，完成後改名 */
    private fun fetch(url: String, dest: File) {
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        var u = URL(url)
        var c: HttpURLConnection
        var redirects = 0
        while (true) {
            c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000; c.readTimeout = 30000
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val code = c.responseCode
            if (code in 300..399 && redirects < 6) {
                u = URL(u, c.getHeaderField("Location")); c.disconnect(); redirects++; continue
            }
            if (code == 416) { part.renameTo(dest); return } // 已完整
            if (code != 200 && code != 206) throw Exception("HTTP $code")
            if (code == 200) have = 0
            break
        }
        val len = c.contentLengthLong
        val base = done
        total = maxOf(total, base + have + (if (len > 0) len else 0))
        RandomAccessFile(part, "rw").use { raf ->
            raf.setLength(have); raf.seek(have)
            c.inputStream.use { ins ->
                val buf = ByteArray(256 * 1024)
                var got = have
                while (true) {
                    val n = ins.read(buf); if (n < 0) break
                    raf.write(buf, 0, n); got += n
                    done = base + got
                }
            }
        }
        dest.delete()
        if (!part.renameTo(dest)) throw Exception("存檔失敗")
        done = base + dest.length()
    }
}

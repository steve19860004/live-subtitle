package tw.local.subtitle

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingDeque
import kotlin.math.sqrt

/**
 * Gemini 高品質模式：把影片聲音切成短段（在停頓處切），一次請求同時「聽寫＋翻成台灣繁中」。
 */
class GeminiEngine : Engine {
    private val buf = ByteArrayOutputStream()
    private var silentMs = 0
    private var voicedMs = 0
    private val jobs = LinkedBlockingDeque<ByteArray>()
    @Volatile private var running = false
    @Volatile private var pauseUntil = 0L
    private var worker: Thread? = null
    private var lastZh = ""
    private var lastAt = 0L

    private val maxMs get() = if (Prefs.bool(Prefs.SAVER)) 10_000 else 6_000
    private val minMs get() = if (Prefs.bool(Prefs.SAVER)) 4_000 else 2_000

    override fun start() {
        running = true
        if (Prefs.str(Prefs.KEY).isBlank()) { Overlay.notice("尚未填 Gemini API Key，請到 App 設定"); return }
        Overlay.notice("Gemini 模式已啟動，等待影片聲音…")
        worker = Thread {
            while (running) {
                val chunk = runCatching { jobs.takeFirst() }.getOrNull() ?: continue
                if (!running) break
                val wait = pauseUntil - System.currentTimeMillis()
                if (wait > 0) { jobs.clear(); Thread.sleep(wait); continue }
                request(chunk)
            }
        }.apply { isDaemon = true; start() }
    }

    override fun feed(pcm: ByteArray, len: Int) {
        if (!running) return
        val ms = len * 1000 / (Engine.RATE * 2)
        val loud = rms(pcm, len) > 350
        buf.write(pcm, 0, len)
        if (loud) { voicedMs += ms; silentMs = 0 } else silentMs += ms
        val total = buf.size() * 1000 / (Engine.RATE * 2)
        val cut = (total >= minMs && silentMs >= 450) || total >= maxMs
        if (!cut) return
        val data = buf.toByteArray()
        buf.reset()
        val hadVoice = voicedMs >= 300
        voicedMs = 0; silentMs = 0
        if (!hadVoice) return // 沒聲音就不浪費額度
        while (jobs.size >= 2) jobs.pollFirst() // 落後就丟舊的，保持即時
        jobs.offerLast(data)
    }

    private fun rms(b: ByteArray, len: Int): Double {
        var sum = 0.0; var n = 0
        var i = 0
        while (i + 1 < len) { val s = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8); sum += s.toDouble() * s; n++; i += 2 }
        return if (n == 0) 0.0 else sqrt(sum / n)
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(pcm.size + 44)
        fun i32(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff); o.write(v shr 16 and 0xff); o.write(v shr 24 and 0xff) }
        fun i16(v: Int) { o.write(v and 0xff); o.write(v shr 8 and 0xff) }
        o.write("RIFF".toByteArray()); i32(36 + pcm.size); o.write("WAVE".toByteArray())
        o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(Engine.RATE); i32(Engine.RATE * 2); i16(2); i16(16)
        o.write("data".toByteArray()); i32(pcm.size); o.write(pcm)
        return o.toByteArray()
    }

    private fun request(pcm: ByteArray) {
        val key = Prefs.str(Prefs.KEY).trim()
        val model = Prefs.str(Prefs.MODEL, Prefs.DEFAULT_MODEL).trim().ifEmpty { Prefs.DEFAULT_MODEL }
        val lang = Prefs.lang
        // 隔太久多半是換了影片：不要把上一部的內容帶進來
        if (System.currentTimeMillis() - lastAt > 20_000) lastZh = ""
        lastAt = System.currentTimeMillis()
        val langLine = when (lang) {
            "auto", "multi" -> "語言請你自行判斷（可能是英文、日文、韓文、中文或其他語言）。"
            else -> "主要語言應是${Prefs.langLabel(lang)}。"
        }
        val task = if (lang == "zh")
            "這是中文影片：請把對白直接聽寫成「台灣繁體中文」字幕（不要簡體字、用台灣慣用詞），orig 填空字串。"
        else
            "請聽寫其中的對白原文，並翻譯成「台灣繁體中文」字幕：口語自然、用台灣慣用詞、不要用簡體字、不要加註解。若原文本身就是中文，zh 直接用繁體聽寫，orig 填空字串。"
        val prompt = """這是一段影片的聲音。$langLine
$task
上一句字幕是：「$lastZh」（只供理解上下文，不要重複翻譯）。
只回 JSON：{"orig":"原文","zh":"繁體中文字幕"}。若只有音樂、雜音或聽不清楚，回 {"orig":"","zh":""}。"""
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav(pcm), Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("responseMimeType", "application/json"))
        try {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 15000; c.readTimeout = 45000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) {
                val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                when (code) {
                    429 -> { pauseUntil = System.currentTimeMillis() + 30_000; Overlay.notice("Gemini 額度用完（429），30 秒後再試；可開省額度或改免費模式") }
                    400, 403 -> if (err.contains("API_KEY", true) || code == 403) Overlay.notice("Gemini API Key 無效，請到 App 重新填寫")
                                else Overlay.notice("Gemini 請求錯誤 $code（檢查模型名稱 $model）")
                    404 -> Overlay.notice("找不到模型 $model，請到 App 改模型名稱")
                    else -> Overlay.notice("Gemini 錯誤 $code，稍後重試")
                }
                if (code != 429) pauseUntil = System.currentTimeMillis() + 5000
                return
            }
            val res = JSONObject(c.inputStream.bufferedReader().readText())
            val text = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
            val j = runCatching { JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)) }.getOrNull() ?: return
            val orig = j.optString("orig").trim()
            val zh = NumCheck.fix(orig, S2T.ensureTw(j.optString("zh").trim()))
            if (zh.isNotEmpty() || orig.isNotEmpty()) { lastZh = zh; Overlay.sentence(orig, zh); Transcript.add(orig, zh, pcm.size / (Engine.RATE * 2f)) }
        } catch (e: Exception) {
            if (running) Overlay.notice("網路連線失敗，重試中…")
        }
    }

    override fun stop() {
        running = false
        jobs.clear(); jobs.offerLast(ByteArray(0))
    }
}

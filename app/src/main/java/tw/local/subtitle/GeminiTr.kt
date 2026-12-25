package tw.local.subtitle

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini 輔助翻譯：聲音照樣在手機上辨識（免費、即時），只把「辨識好的一句文字」送給 Gemini 翻成台灣繁中。
 * 只送文字、不送聲音，額度消耗比 Gemini 聽寫模式少很多；額度用完或連不上時自動退回手機翻譯。
 */
object GeminiTr {
    const val KEY = "gemini_tr"
    fun enabled() = Prefs.bool(KEY, false) && Prefs.str(Prefs.KEY).isNotBlank()

    private val history = ArrayDeque<Pair<String, String>>() // 最近幾句（原文, 中文），給上下文
    @Volatile private var pauseUntil = 0L
    @Volatile private var warned = false
    @Volatile private var lastAt = 0L

    /** 背景執行緒呼叫；成功回繁中，失敗回 null（呼叫端改用手機翻譯） */
    fun translate(text: String, lang: String): String? {
        if (!enabled() || text.isBlank()) return null
        if (System.currentTimeMillis() < pauseUntil) return null
        val key = Prefs.str(Prefs.KEY).trim()
        val model = Prefs.str(Prefs.MODEL, Prefs.DEFAULT_MODEL).trim().ifEmpty { Prefs.DEFAULT_MODEL }
        // 隔太久多半是換了影片：不要拿上一部的內容當上下文
        val now = System.currentTimeMillis()
        if (now - lastAt > 20_000) synchronized(history) { history.clear() }
        lastAt = now
        val ctx = synchronized(history) { history.joinToString("\n") { "${it.first} → ${it.second}" } }
        val src = if (lang in listOf("auto", "multi")) "外語" else Prefs.langLabel(lang)
        val prompt = """你是影片即時字幕翻譯。把下面這句$src 字幕翻成「台灣繁體中文」：口語自然、用台灣慣用詞、不要簡體字、不要加註解或引號，只回翻譯本身。
語音辨識可能有錯字，請依上下文推測正確意思。
${if (ctx.isNotEmpty()) "前面幾句（只供參考，不要重翻）：\n$ctx\n" else ""}要翻的句子：$text${NumCheck.hint(text)}"""
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        return try {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 4000; c.readTimeout = 6000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) {
                pauseUntil = System.currentTimeMillis() + if (code == 429) 60_000 else 20_000
                if (!warned || code != 429) {
                    warned = true
                    Overlay.notice(when (code) {
                        429 -> "Gemini 額度暫時用完，先改用手機翻譯，1 分鐘後再試"
                        404 -> "找不到 Gemini 模型，先改用手機翻譯（請到 App 改模型名稱）"
                        400, 403 -> "Gemini API Key 有問題，先改用手機翻譯"
                        else -> "Gemini 翻譯錯誤 $code，先改用手機翻譯"
                    })
                }
                return null
            }
            val res = JSONObject(c.inputStream.bufferedReader().readText())
            val out = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
                .trim().trim('「', '」', '"')
            if (out.isEmpty()) return null
            val zh = NumCheck.fix(text, S2T.ensureTw(out))
            synchronized(history) { history.addLast(text to zh); while (history.size > 4) history.removeFirst() }
            zh
        } catch (e: Exception) {
            pauseUntil = System.currentTimeMillis() + 10_000
            null
        }
    }

    fun reset() { synchronized(history) { history.clear() }; pauseUntil = 0; warned = false }
}

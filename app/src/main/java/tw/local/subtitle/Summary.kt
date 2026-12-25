package tw.local.subtitle

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 字幕紀錄 AI 重點摘要：把一筆字幕紀錄的文字（不含聲音）送給 Gemini，整理成繁中重點。
 * 只在使用者按按鈕時呼叫一次；結果存成 .sum 檔，之後再看不會重複花額度。
 */
object Summary {
    /** 摘要快取檔（跟紀錄同名、副檔名 .sum） */
    fun cacheFile(f: File) = File(f.parentFile, f.nameWithoutExtension + ".sum")
    fun cached(f: File): String? = cacheFile(f).takeIf { it.exists() && it.length() > 0 }?.readText()

    class Err(msg: String) : Exception(msg)

    private const val MAX_CHARS = 24_000

    /** 背景執行緒呼叫；成功回摘要文字，失敗丟出中文原因的 Err */
    fun summarize(f: File): String {
        val key = Prefs.str(Prefs.KEY).trim()
        if (key.isEmpty()) throw Err("還沒填 Gemini API Key")
        val lines = Transcript.lines(f)
        if (lines.size < 3) throw Err("這筆紀錄太短（不到 3 句），不需要摘要")
        var text = lines.joinToString("\n") { it.zh.ifBlank { it.orig } }
        if (text.length > MAX_CHARS) text = text.take(MAX_CHARS / 2) + "\n…（中間省略）…\n" + text.takeLast(MAX_CHARS / 2)
        val model = Prefs.str(Prefs.MODEL, Prefs.DEFAULT_MODEL).trim().ifEmpty { Prefs.DEFAULT_MODEL }
        val prompt = """下面是一段影片／直播的即時字幕紀錄（語音辨識後翻成中文，可能有錯字，請依上下文推測）。
請用「台灣繁體中文」整理：
1. 第一行：一句話說這段在講什麼。
2. 接著 3～6 點重點，每點一行，用「• 」開頭，口語簡短。
3. 如果有提到具體的數字、日期、名稱、步驟或要做的事，另外列在最後「📌 值得記下」底下；沒有就不要寫這段。
不要加開場白或結語。

字幕紀錄：
$text"""
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
        var lastErr: Exception = Err("連線失敗")
        repeat(2) { attempt ->
            try {
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true
                c.connectTimeout = 15_000; c.readTimeout = 90_000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                when {
                    code == 200 -> {
                        val res = JSONObject(c.inputStream.bufferedReader().readText())
                        val parts = res.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                        val out = buildString { for (i in 0 until (parts?.length() ?: 0)) append(parts!!.optJSONObject(i)?.optString("text").orEmpty()) }.trim()
                        if (out.isEmpty()) throw Err("Gemini 沒有回傳內容，請稍後再試")
                        val zh = S2T.ensureTw(out)
                        runCatching { cacheFile(f).writeText(zh) }
                        return zh
                    }
                    code == 429 -> throw Err("Gemini 額度用完了，免費額度每天會重置，晚點再試")
                    code == 401 || code == 400 -> throw Err("Gemini API Key 無效，請重新貼上")
                    code == 403 || code == 404 -> throw Err("模型「$model」沒有權限或找不到，請到 App 的 Gemini 設定把模型名稱清空，改用預設的 ${Prefs.DEFAULT_MODEL}")
                    code >= 500 -> lastErr = Err("Gemini 伺服器忙碌（$code），請稍後再試")
                    else -> throw Err("Gemini 錯誤 $code")
                }
            } catch (e: Err) { throw e }
            catch (e: Exception) { lastErr = Err("連線失敗，請確認網路後再試") }
            if (attempt == 0) Thread.sleep(2000)
        }
        throw lastErr
    }
}

package tw.local.subtitle

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 回報 AI 字幕（Google Play「AI 產生內容」政策：使用者要能在 App 裡直接回報不當內容，不用跳出 App）。
 * 送到開發者的 Google 表單；只送使用者勾選的字幕、原因、說明、App 版本與手機型號，不送 API Key。
 */
object Report {
    private const val FORM = "https://docs.google.com/forms/d/e/1FAIpQLScDWZmG5zS4youQbe7uUmdrNwp7Z7SFFdsXemeSGKt1KWaUCg/formResponse"
    private const val E_APP = "entry.1104450589"
    private const val E_KIND = "entry.1581692537"
    private const val E_CONTENT = "entry.816348394"
    private const val E_NOTE = "entry.656489827"
    private const val APP_NAME = "即時繁中字幕"

    private val reasons = listOf("冒犯、仇恨或不當的字幕內容", "翻譯明顯錯誤或誤導", "其他問題")

    /** 從最近一次字幕紀錄抓最後幾句，讓使用者確認要一起送出 */
    private fun recentLines(): String = runCatching {
        val f = Transcript.sessions().firstOrNull() ?: return ""
        Transcript.lines(f).takeLast(12).joinToString("\n") { "${it.orig} → ${it.zh}" }
    }.getOrDefault("")

    fun show(act: Activity) {
        val d = act.resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, (8 * d).toInt(), pad, 0) }
        box.addView(TextView(act).apply { text = "字幕有什麼問題？"; textSize = 14f })
        val rg = RadioGroup(act)
        reasons.forEachIndexed { i, s -> rg.addView(RadioButton(act).apply { text = s; id = 7100 + i; textSize = 14f }) }
        rg.check(7100)
        box.addView(rg)
        val recent = recentLines()
        val content = EditText(act).apply {
            setText(recent); hint = "貼上有問題的字幕（可刪改）"; textSize = 13f; minLines = 3; maxLines = 8
        }
        box.addView(TextView(act).apply { text = if (recent.isBlank()) "有問題的字幕：" else "最近一次的字幕（可刪掉不相關的句子）："; textSize = 13f; setPadding(0, (6 * d).toInt(), 0, 0) })
        box.addView(content)
        val note = EditText(act).apply { hint = "補充說明（選填）"; textSize = 14f; minLines = 2 }
        box.addView(note)
        box.addView(TextView(act).apply {
            text = "會送出：上面的字幕、你選的原因與說明、App 版本和手機型號。不會送出 API Key 或聲音。"
            textSize = 12f; setPadding(0, (6 * d).toInt(), 0, 0)
        })
        AlertDialog.Builder(act)
            .setTitle("🚩 回報 AI 字幕")
            .setView(ScrollView(act).apply { addView(box) })
            .setPositiveButton("送出") { _, _ ->
                val reason = reasons.getOrElse(rg.checkedRadioButtonId - 7100) { reasons.last() }
                send(act, reason, content.text.toString().trim(), note.text.toString().trim())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun send(act: Activity, reason: String, content: String, note: String) {
        val ctx = act.applicationContext
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
        val form = mapOf(
            E_APP to APP_NAME,
            E_KIND to "$reason（引擎：${Prefs.engine}）",
            E_CONTENT to content.take(1500).ifBlank { "（未附內容）" },
            E_NOTE to (if (note.isBlank()) "" else note + "\n—\n") + "v$ver${if (BuildConfig.PLAY) " Play" else ""}／${Build.MANUFACTURER} ${Build.MODEL}／Android ${Build.VERSION.RELEASE}",
        )
        App.bg {
            val ok = runCatching { post(form) }.getOrDefault(false)
            App.ui { Toast.makeText(ctx, if (ok) "已送出，謝謝你的回報！" else "送出失敗，請確認網路後再試一次", Toast.LENGTH_LONG).show() }
        }
    }

    private fun post(form: Map<String, String>): Boolean {
        val body = form.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
        val c = URL(FORM).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            c.outputStream.use { it.write(body.toByteArray()) }
            return c.responseCode in 200..399
        } finally { c.disconnect() }
    }
}

package tw.local.subtitle

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.TimeUnit

/** 手機上翻譯（ML Kit，各語言第一次自動下載約 30MB）＋語言判斷，給 Whisper 與讀畫面模式共用 */
object Tr {
    private val translators = HashMap<String, Translator>()
    private val ready = HashSet<String>()
    private val langId by lazy { LanguageIdentification.getClient() }

    /** App 語言代碼 → ML Kit 翻譯代碼（不支援回 null） */
    fun mlkit(l: String): String? = when (l) {
        "zh", "yue" -> null
        else -> TranslateLanguage.fromLanguageTag(l)
    }

    /** 用文字判斷語言（請在背景執行緒呼叫），回 App 語言代碼 */
    fun detect(text: String): String {
        if (text.any { it in '가'..'힯' }) return "ko"
        if (text.any { it in '぀'..'ヿ' }) return "ja"
        val tag = runCatching { Tasks.await(langId.identifyLanguage(text), 2, TimeUnit.SECONDS) }.getOrNull() ?: "und"
        return when {
            tag == "und" -> if (text.any { it in 'a'..'z' || it in 'A'..'Z' }) "en" else "zh"
            tag.startsWith("zh") -> "zh"
            else -> tag.substringBefore('-')
        }
    }

    fun prepare(l: String) = App.ui {
        if (translators.containsKey(l)) return@ui
        val src = mlkit(l) ?: return@ui
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.CHINESE).build())
        translators[l] = t
        Overlay.notice("準備${Prefs.langLabel(l)}翻譯模型中（第一次約 30MB）…")
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { synchronized(ready) { ready += l }; Overlay.notice("${Prefs.langLabel(l)}翻譯就緒") }
            .addOnFailureListener { translators.remove(l); Overlay.notice("翻譯模型下載失敗：請確認網路能連 Google") }
    }

    /**
     * 翻成台灣繁中（背景執行緒呼叫）。中文直接簡轉繁；模型還沒好回 null（並開始準備）。
     * 不支援的語言回 ""，只顯示原文。
     */
    fun toZh(text: String, l: String): String? {
        if (l == "zh" || l == "yue") return S2T.convert(text)
        GeminiTr.translate(text, l)?.let { return it }  // 有開 Gemini 輔助翻譯就先用它，失敗再用手機翻譯
        if (mlkit(l) == null) return ""
        val t = synchronized(ready) { if (l in ready) translators[l] else null }
        if (t == null) { prepare(l); return null }
        return runCatching { Tasks.await(t.translate(text), 4, TimeUnit.SECONDS) }.getOrNull()?.let { NumCheck.fix(text, S2T.convert(it)) } ?: ""
    }

    fun closeAll() = App.ui {
        translators.values.forEach { runCatching { it.close() } }; translators.clear()
        synchronized(ready) { ready.clear() }
    }
}

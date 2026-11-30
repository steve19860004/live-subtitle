package tw.local.subtitle

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 免費離線模式：
 *  影片聲音 → 管線 → 系統語音服務（Google 語音服務）辨識 → ML Kit 裝置上翻譯 → 簡轉繁。
 *  需 Android 13 以上（語音辨識才能吃「外部音源」而不是麥克風）。
 */
class OfflineEngine(private val ctx: Context, private val giveUp: (String) -> Unit = {}) : Engine {
    private var permErrors = 0
    private var rec: SpeechRecognizer? = null
    private val translators = HashMap<String, Translator>()
    private val ready = HashSet<String>()
    private val auto = Prefs.lang == "auto"
    /** 目前辨識語言（自動模式會隨偵測結果切換） */
    @Volatile private var cur = if (auto) Prefs.str("auto_last", "en") else Prefs.lang
    private var noMatch = 0
    @Volatile private var out: OutputStream? = null
    private var readFd: ParcelFileDescriptor? = null
    private val q = LinkedBlockingQueue<ByteArray>(80)
    @Volatile private var running = false
    private var writer: Thread? = null
    private var fails = 0
    private var lastOk = System.currentTimeMillis()

    companion object {
        fun supported() = Build.VERSION.SDK_INT >= 33

        /** 找可用的語音服務，優先 Google */
        fun services(ctx: Context): List<ComponentName> =
            ctx.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }

        /** 語音服務本身有沒有麥克風權限（陸版常被關掉，會造成「缺少權限」錯誤） */
        fun micGranted(ctx: Context, pkg: String) =
            ctx.packageManager.checkPermission(android.Manifest.permission.RECORD_AUDIO, pkg) == android.content.pm.PackageManager.PERMISSION_GRANTED

        fun pick(ctx: Context): ComponentName? {
            val all = services(ctx)
            Prefs.str(Prefs.RECOG).takeIf { it.isNotEmpty() }?.let { s ->
                all.firstOrNull { it.flattenToString() == s }?.let { return it }
            }
            return all.firstOrNull { it.packageName == "com.google.android.tts" }
                ?: all.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
                ?: all.firstOrNull { it.packageName.startsWith("com.google") }
        }
    }

    override fun start() {
        running = true
        if (!supported()) { Overlay.notice("免費模式需 Android 13 以上，請改用 Gemini 模式"); return }
        if (pick(ctx) == null) { Overlay.notice("找不到 Google 語音服務，請先安裝「Speech Services by Google」"); return }
        if (auto) Overlay.notice("自動偵測語言中（英／日／韓／中）…")
        prepareTranslator(cur)
        writer = Thread {
            while (running) {
                val b = q.poll(300, TimeUnit.MILLISECONDS) ?: continue
                val o = out ?: continue
                try { o.write(b) } catch (e: Exception) { /* 管線已換新，丟掉這段 */ }
            }
        }.apply { isDaemon = true; start() }
        App.ui { startListening() }
    }

    private fun mlLang(l: String) = when (l) { "ja" -> TranslateLanguage.JAPANESE; "ko" -> TranslateLanguage.KOREAN; else -> TranslateLanguage.ENGLISH }

    /** 準備某語言→中文的翻譯模型（第一次會下載），中文不需要翻譯 */
    private fun prepareTranslator(l: String) {
        if (l == "zh" || translators.containsKey(l)) return
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(mlLang(l)).setTargetLanguage(TranslateLanguage.CHINESE).build())
        translators[l] = t
        Overlay.notice("準備${Prefs.langLabel(l)}翻譯模型中（第一次約 30MB）…")
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { ready += l; Overlay.notice("${Prefs.langLabel(l)}翻譯模型就緒") }
            .addOnFailureListener { translators.remove(l); Overlay.notice("翻譯模型下載失敗：請確認網路能連 Google，或改用 Gemini 模式") }
    }

    /** 從辨識出的文字判斷語言（看文字種類） */
    private fun guessLang(t: String): String {
        var kana = 0; var hangul = 0; var han = 0; var latin = 0
        for (c in t) when (c) {
            in '\u3040'..'\u30ff' -> kana++
            in '\uac00'..'\ud7af', in '\u1100'..'\u11ff' -> hangul++
            in '\u4e00'..'\u9fff' -> han++
            in 'a'..'z', in 'A'..'Z' -> latin++
        }
        return when {
            kana > 0 -> "ja"
            hangul > 0 -> "ko"
            han > 0 && han >= latin -> "zh"
            latin > 0 -> "en"
            else -> cur
        }
    }

    override fun feed(pcm: ByteArray, len: Int) {
        if (!running || out == null) return
        if (!q.offer(pcm.copyOf(len))) { q.clear() }
    }

    private fun closePipe() {
        val o = out; out = null
        runCatching { o?.close() }
        runCatching { readFd?.close() }
        readFd = null
        q.clear()
    }

    private fun startListening() {
        if (!running) return
        runCatching { rec?.destroy() }
        closePipe()
        val comp = pick(ctx)
        val r = if (comp != null) SpeechRecognizer.createSpeechRecognizer(ctx, comp) else SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        val pipe = ParcelFileDescriptor.createPipe()
        readFd = pipe[0]
        out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        r.setRecognitionListener(listener)
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.langTag(cur))
            if (auto && Build.VERSION.SDK_INT >= 34) {
                // 讓 Google 語音服務自動偵測並切換語言
                val tags = ArrayList(Prefs.autoLangs.map { Prefs.langTag(it) })
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, tags)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_HIGH_PRECISION)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, tags)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Engine.RATE)
            // 連續分段：音源不關就一直辨識
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        }
        runCatching { r.startListening(i) }.onFailure { onFail("無法啟動語音服務：${it.message}") }
    }

    private fun restartSoon(ms: Long = 150) = App.ui(ms) { startListening() }

    private fun onFail(msg: String) {
        if (System.currentTimeMillis() - lastOk > 60_000) fails++ else fails = 1
        if (fails >= 4) {
            Overlay.notice("$msg（可在 App 改用 Gemini 模式）")
            fails = 0; lastOk = System.currentTimeMillis()
            restartSoon(5000)
        } else restartSoon(600)
    }

    private fun setCur(l: String) {
        if (l == cur) return
        cur = l
        Prefs.put("auto_last", l)
        prepareTranslator(l)
        Overlay.notice("偵測到${Prefs.langLabel(l)}")
    }

    private fun handleFinal(b: Bundle?) {
        val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
        if (text.isEmpty()) return
        lastOk = System.currentTimeMillis(); fails = 0; noMatch = 0
        val l = if (auto) guessLang(text).also { setCur(it) } else cur
        if (l == "zh") { App.bg { Overlay.sentence("", S2T.convert(text)) }; return }
        val t = translators[l]
        if (t == null || l !in ready) { prepareTranslator(l); Overlay.sentence(text, ""); return }
        t.translate(text)
            .addOnSuccessListener { zh -> App.bg { val tw = S2T.convert(zh); Overlay.sentence(text, tw) } }
            .addOnFailureListener { Overlay.sentence(text, "") }
    }

    /** 自動模式：一直辨識不到就換下一個語言試試（語音服務不支援自動偵測時的備案） */
    private fun rotateLang() {
        if (!auto) return
        if (++noMatch < 3) return
        noMatch = 0
        val list = Prefs.autoLangs
        setCur(list[(list.indexOf(cur) + 1) % list.size])
    }

    /**
     * 「缺少權限」：多半是系統只准語音服務在「前景」用麥克風，切到影片 App 後就被擋。
     * 有 Shizuku → 把語音服務與本 App 的麥克風改成「隨時允許」再重試；
     * 還是不行 → 有 Gemini Key 就自動改用 Gemini，否則提示。
     */
    private fun onPermError() {
        permErrors++
        val g = pick(ctx)?.packageName
        if (permErrors == 1 && Shell.ready() && g != null) {
            Overlay.notice("正在用 Shizuku 開啟語音服務的背景麥克風…")
            App.bg {
                ShizukuBoost.grantMic(g)
                App.ui(800) { startListening() }
            }
            return
        }
        if (permErrors >= 2 && Prefs.str(Prefs.KEY).isNotBlank()) {
            giveUp("免費模式被系統擋麥克風，已自動改用 Gemini 模式")
            return
        }
        Overlay.notice(
            if (!Shell.ready()) "免費模式需要 Shizuku 讓語音服務在背景聽；請到 App 按 Shizuku 一鍵授權，或改用 Gemini"
            else "語音服務仍被系統擋麥克風，請改用 Gemini 模式"
        )
        restartSoon(15_000)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(t: Int, p: Bundle?) {}
        override fun onPartialResults(b: Bundle?) {
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { if (it.isNotBlank()) Overlay.partial(it) }
        }
        override fun onSegmentResults(b: Bundle) { handleFinal(b) }
        override fun onEndOfSegmentedSession() { restartSoon() }
        override fun onLanguageDetection(b: Bundle) {
            val tag = b.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: return
            val conf = b.getInt(SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL, 0)
            if (conf < SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT) return
            val l = Prefs.autoLangs.firstOrNull { tag.startsWith(it) || (it == "zh" && (tag.startsWith("cmn") || tag.startsWith("yue"))) } ?: return
            if (auto) setCur(l)
        }
        override fun onResults(b: Bundle?) { handleFinal(b); restartSoon() }
        override fun onError(e: Int) {
            if (!running) return
            when (e) {
                SpeechRecognizer.ERROR_NO_MATCH -> { rotateLang(); restartSoon() }
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    { if (auto) { noMatch = 3; rotateLang(); restartSoon(); return }
                      Overlay.notice("語音服務不支援${Prefs.langLabel(cur)}，請在 Google 語音服務下載該語言"); restartSoon(8000) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onPermError()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> restartSoon(1500)
                else -> onFail("語音辨識錯誤（代碼 $e）")
            }
        }
    }

    override fun stop() {
        running = false
        App.ui { runCatching { rec?.cancel(); rec?.destroy() }; rec = null; closePipe() }
        translators.values.forEach { runCatching { it.close() } }
    }
}

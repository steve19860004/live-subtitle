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
class OfflineEngine(private val ctx: Context) : Engine {
    private var rec: SpeechRecognizer? = null
    private var translator: Translator? = null
    @Volatile private var out: OutputStream? = null
    private var readFd: ParcelFileDescriptor? = null
    private val q = LinkedBlockingQueue<ByteArray>(80)
    @Volatile private var running = false
    private var writer: Thread? = null
    private var fails = 0
    private var lastOk = System.currentTimeMillis()
    private var translateReady = false

    companion object {
        fun supported() = Build.VERSION.SDK_INT >= 33

        /** 找可用的語音服務，優先 Google */
        fun services(ctx: Context): List<ComponentName> =
            ctx.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }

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
        prepareTranslator()
        writer = Thread {
            while (running) {
                val b = q.poll(300, TimeUnit.MILLISECONDS) ?: continue
                val o = out ?: continue
                try { o.write(b) } catch (e: Exception) { /* 管線已換新，丟掉這段 */ }
            }
        }.apply { isDaemon = true; start() }
        App.ui { startListening() }
    }

    private fun prepareTranslator() {
        val src = when (Prefs.lang) { "ja" -> TranslateLanguage.JAPANESE; "ko" -> TranslateLanguage.KOREAN; else -> TranslateLanguage.ENGLISH }
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.CHINESE).build())
        translator = t
        Overlay.notice("準備${Prefs.langLabel()}翻譯模型中（第一次約 30MB）…")
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { translateReady = true; Overlay.notice("翻譯模型就緒，開始上字幕") }
            .addOnFailureListener { Overlay.notice("翻譯模型下載失敗：請確認網路能連 Google，或改用 Gemini 模式") }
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
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.langTag())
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

    private fun handleFinal(b: Bundle?) {
        val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
        if (text.isEmpty()) return
        lastOk = System.currentTimeMillis(); fails = 0
        val t = translator
        if (t == null || !translateReady) { Overlay.sentence(text, ""); return }
        t.translate(text)
            .addOnSuccessListener { zh -> App.bg { val tw = S2T.convert(zh); Overlay.sentence(text, tw) } }
            .addOnFailureListener { Overlay.sentence(text, "") }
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
        override fun onResults(b: Bundle?) { handleFinal(b); restartSoon() }
        override fun onError(e: Int) {
            if (!running) return
            when (e) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    { Overlay.notice("語音服務不支援${Prefs.langLabel()}，請在 Google 語音服務下載該語言"); restartSoon(8000) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Overlay.notice("語音服務缺少權限")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> restartSoon(1500)
                else -> onFail("語音辨識錯誤（代碼 $e）")
            }
        }
    }

    override fun stop() {
        running = false
        App.ui { runCatching { rec?.cancel(); rec?.destroy() }; rec = null; closePipe() }
        runCatching { translator?.close() }
    }
}

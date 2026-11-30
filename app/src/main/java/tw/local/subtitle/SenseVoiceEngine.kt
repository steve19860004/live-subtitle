package tw.local.subtitle

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 免費離線模式（SenseVoice）：
 *  影片聲音 → Silero VAD 切句 → SenseVoice 手機上辨識（自動判斷中英日韓）→ ML Kit 手機上翻譯 → 簡轉繁。
 *  全程不需 Google 語音服務、不需網路（翻譯模型第一次要下載）。
 */
class SenseVoiceEngine : Engine {
    private val q = LinkedBlockingQueue<FloatArray>(400)
    @Volatile private var running = false
    private var worker: Thread? = null
    private val translators = HashMap<String, Translator>()
    private val ready = HashSet<String>()

    override fun start() {
        running = true
        if (!ModelManager.ready()) { Overlay.notice("尚未下載辨識模型：請到 App 的 ③ 按「下載辨識模型」"); return }
        Overlay.notice("載入辨識模型中…")
        worker = Thread { runCatching { loop() }.onFailure { Overlay.notice("辨識引擎錯誤：${it.message}") } }
            .apply { isDaemon = true; name = "sensevoice"; priority = Thread.MAX_PRIORITY - 1; start() }
        if (Prefs.lang !in listOf("auto", "zh")) prepareTranslator(Prefs.lang)
    }

    override fun feed(pcm: ByteArray, len: Int) {
        if (!running) return
        val n = len / 2
        val f = FloatArray(n)
        var i = 0
        while (i < n) {
            val s = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
            f[i] = s.toShort() / 32768f; i++
        }
        if (!q.offer(f)) q.clear() // 處理不及就丟掉舊的，保持即時
    }

    private fun loop() {
        val lang = when (Prefs.lang) { "auto" -> ""; else -> Prefs.lang } // SenseVoice 支援 zh/en/ja/ko/yue，空字串=自動
        val rec = OfflineRecognizer(null, OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = ModelManager.modelFile.absolutePath,
                    language = lang,
                    useInverseTextNormalization = true,
                ),
                tokens = ModelManager.tokensFile.absolutePath,
                numThreads = 4,
                provider = "cpu",
            ),
        ))
        val vad = Vad(App.app.assets, VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx",
                threshold = 0.45f,
                minSilenceDuration = 0.3f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 7.0f, // 一直講不停也每 7 秒出一句
            ),
            sampleRate = 16000, numThreads = 1,
        ))
        Overlay.notice("辨識引擎就緒，等待影片聲音…")
        val win = 512
        var buf = FloatArray(0)
        try {
            while (running) {
                val chunk = q.poll(300, TimeUnit.MILLISECONDS) ?: continue
                buf += chunk
                var off = 0
                while (buf.size - off >= win) {
                    vad.acceptWaveform(buf.copyOfRange(off, off + win)); off += win
                }
                buf = buf.copyOfRange(off, buf.size)
                while (!vad.empty()) {
                    val seg = vad.front(); vad.pop()
                    if (q.size > 60) continue // 落後超過約 6 秒：跳過舊句子
                    val s = rec.createStream()
                    s.acceptWaveform(seg.samples, 16000)
                    rec.decode(s)
                    val r = rec.getResult(s)
                    s.release()
                    val text = r.text.replace(Regex("<\\|[^|]*\\|>"), "").trim()
                    if (text.isEmpty() || text.all { !it.isLetterOrDigit() }) continue
                    deliver(text, r.lang)
                }
            }
        } finally {
            runCatching { vad.release() }; runCatching { rec.release() }
        }
    }

    /** SenseVoice 回傳語言標籤如 <|en|>，對應到 App 的語言代碼 */
    private fun langOf(tag: String, text: String): String {
        val t = tag.lowercase()
        return when {
            "ja" in t -> "ja"; "ko" in t -> "ko"; "en" in t -> "en"; "zh" in t || "yue" in t -> "zh"
            else -> if (Prefs.lang != "auto") Prefs.lang else if (text.any { it in 'a'..'z' || it in 'A'..'Z' }) "en" else "zh"
        }
    }

    private fun deliver(text: String, tag: String) {
        val l = langOf(tag, text)
        if (l == "zh") { Overlay.sentence("", S2T.convert(text)); return }
        App.ui {
            val t = translators[l]
            if (t == null || l !in ready) { prepareTranslator(l); Overlay.sentence(text, ""); return@ui }
            t.translate(text)
                .addOnSuccessListener { zh -> App.bg { Overlay.sentence(text, S2T.convert(zh)) } }
                .addOnFailureListener { Overlay.sentence(text, "") }
        }
    }

    private fun prepareTranslator(l: String) = App.ui {
        if (translators.containsKey(l)) return@ui
        val src = when (l) { "ja" -> TranslateLanguage.JAPANESE; "ko" -> TranslateLanguage.KOREAN; else -> TranslateLanguage.ENGLISH }
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.CHINESE).build())
        translators[l] = t
        Overlay.notice("準備${Prefs.langLabel(l)}翻譯模型中（第一次約 30MB）…")
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { ready += l; Overlay.notice("${Prefs.langLabel(l)}翻譯就緒") }
            .addOnFailureListener { translators.remove(l); Overlay.notice("翻譯模型下載失敗：請確認網路能連 Google") }
    }

    override fun stop() {
        running = false
        App.ui { translators.values.forEach { runCatching { it.close() } }; translators.clear() }
    }
}

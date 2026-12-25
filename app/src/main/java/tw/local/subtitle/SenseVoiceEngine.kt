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
        if (Prefs.lang !in listOf("auto", "zh", "yue")) prepareTranslator(Prefs.lang)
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
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 6.0f, // 一直講不停也每 6 秒定稿一次
            ),
            sampleRate = 16000, numThreads = 1,
        ))
        Overlay.notice("辨識引擎就緒，等待影片聲音…")
        val win = 512
        var buf = FloatArray(0)
        // 正在講的這一句（含一點前置聲音），用來「邊講邊出字」
        var live = FloatArray(0)
        var preRoll = FloatArray(0)
        var lastPartial = 0L
        var liveShown = false
        fun decode(samples: FloatArray): Pair<String, String> {
            val st = rec.createStream()
            st.acceptWaveform(samples, 16000)
            rec.decode(st)
            val r = rec.getResult(st)
            st.release()
            return r.text.replace(Regex("<\\|[^|]*\\|>"), "").trim() to r.lang
        }
        try {
            while (running) {
                val chunk = q.poll(200, TimeUnit.MILLISECONDS)
                if (!joiner.empty && joiner.ready(System.currentTimeMillis(), vad.isSpeechDetected())) flush()  // 停頓超過 2 秒：這句就是講完了
                if (chunk == null) continue
                buf += chunk
                var off = 0
                while (buf.size - off >= win) {
                    vad.acceptWaveform(buf.copyOfRange(off, off + win)); off += win
                }
                buf = buf.copyOfRange(off, buf.size)

                // 整句結束 → 用完整片段做最終辨識（較準）
                var finished = false
                while (!vad.empty()) {
                    val seg = vad.front(); vad.pop(); finished = true
                    if (q.size > 40) continue // 落後超過約 4 秒：跳過舊句子
                    val (text, tag) = decode(seg.samples)
                    if (text.isEmpty() || text.all { !it.isLetterOrDigit() }) continue
                    deliver(text, tag, final = true, wasLive = liveShown, dur = seg.samples.size / 16000f)
                }
                if (finished) { live = FloatArray(0); liveShown = false; continue }

                // 還在講 → 依設定每 0.6／1.5 秒先辨識目前這段，立刻顯示（「講完才出」則不做）
                if (vad.isSpeechDetected()) {
                    if (live.isEmpty()) live = preRoll
                    live += chunk
                    if (live.size > 16000 * 8) live = live.copyOfRange(live.size - 16000 * 8, live.size)
                    val now = System.currentTimeMillis()
                    val iv = Prefs.liveIntervalMs
                    if (iv > 0 && live.size >= 8000 && now - lastPartial >= iv && q.size < 5) {
                        lastPartial = now
                        val (text, tag) = decode(live)
                        if (text.isNotEmpty() && text.any { it.isLetterOrDigit() }) {
                            deliver(text, tag, final = false, wasLive = true); liveShown = true
                        }
                    }
                } else {
                    live = FloatArray(0)
                    preRoll = (preRoll + chunk).let { if (it.size > 4800) it.copyOfRange(it.size - 4800, it.size) else it }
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

    @Volatile private var seq = 0
    /** Gemini 輔助翻譯用：一句一句照順序送，不卡住辨識 */
    private val gem = java.util.concurrent.Executors.newSingleThreadExecutor()
    // 自動偵測時，連續幾句都是同一種外語 → 提醒直接選該語言會更準（只提醒一次）
    private var sameLang = ""; private var sameCount = 0; private var hinted = false

    private val joiner = Joiner()
    private val guard = LangGuard()

    /** 辨識出一段文字：外語的碎句先湊成一句再翻，中文直接出 */
    private fun deliver(text: String, tag: String, final: Boolean, wasLive: Boolean, dur: Float = 0f) {
        val l = langOf(tag, text)
        val now = System.currentTimeMillis()
        if (Prefs.lang == "auto" && (if (final) guard.misheard(text, l) else guard.peek(text, l))) return
        if (!joiner.empty && joiner.lang != l) flush()      // 換語言了：前面湊到一半的先出
        if (l == "zh") { emit(text, l, final, wasLive, now - (dur * 1000).toLong(), now); return }
        if (!final) {
            // 講到一半：把前面湊到一半的接在前面，畫面才不會一直換短句
            val t = if (joiner.empty) text else joiner.preview(text)
            if (!TextFix.tooShort(t, l)) emit(t, l, false, true, 0, now)
            return
        }
        if (joiner.empty && TextFix.isNoise(text, l)) return
        joiner.add(text, l, now, (dur * 1000).toLong())
        if (joiner.ready(now)) flush()
        else if (!TextFix.tooShort(joiner.text(), l)) emit(joiner.text(), l, false, true, 0, now)
    }

    private fun flush() {
        val t = joiner.text(); val l = joiner.lang; val a = joiner.from; val b = joiner.to
        joiner.clear()
        if (t.isNotBlank() && !TextFix.isFiller(t, l)) emit(t, l, true, Prefs.liveIntervalMs > 0, a, b)
    }

    /** final=false 是「講到一半」的即時字幕；舊的翻譯結果晚回來就丟掉 */
    private fun emit(text: String, l: String, final: Boolean, wasLive: Boolean, from: Long, to: Long) {
        val my = ++seq
        fun show(orig: String, zh: String) {
            if (!final && my != seq) return  // 講到一半的舊結果才丟；整句的一定要顯示
            if (final) { Overlay.sentence(orig, zh, wasLive); Transcript.add(orig, zh, (to - from) / 1000f, to) } else Overlay.live(orig, zh)
        }
        if (final && Prefs.lang == "auto" && l != "zh" && !hinted) {
            if (l == sameLang) sameCount++ else { sameLang = l; sameCount = 1 }
            if (sameCount >= 5) { hinted = true; Overlay.notice("看起來是${Prefs.langLabel(l)}：到 ③ 直接選${Prefs.langLabel(l)}會更準") }
        }
        if (l == "zh") { show("", S2T.convert(text)); return }
        if (final && GeminiTr.enabled()) {
            gem.execute {
                val g = GeminiTr.translate(text, l)
                if (g != null) show(text, g) else mlkit(text, l, ::show)
            }
            return
        }
        mlkit(text, l, ::show)
    }

    private fun mlkit(text: String, l: String, show: (String, String) -> Unit) {
        App.ui {
            val t = translators[l]
            if (t == null || l !in ready) { prepareTranslator(l); show(text, ""); return@ui }
            t.translate(text)
                .addOnSuccessListener { zh -> App.bg { show(text, NumCheck.fix(text, S2T.convert(zh))) } }
                .addOnFailureListener { show(text, "") }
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
        gem.shutdownNow()
        App.ui { translators.values.forEach { runCatching { it.close() } }; translators.clear() }
    }
}

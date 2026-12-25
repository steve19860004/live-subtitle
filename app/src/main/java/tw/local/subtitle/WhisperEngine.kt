package tw.local.subtitle

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 免費離線「全語言」模式（Whisper small，約 99 種語言）：
 *  影片聲音 → Silero VAD 切句 → Whisper 手機上辨識 → ML Kit 手機上翻譯 → 簡轉繁。
 *  比 SenseVoice 慢，所以講完一句才出字。
 */
class WhisperEngine : Engine {
    private val q = LinkedBlockingQueue<FloatArray>(400)
    @Volatile private var running = false
    private val guard = LangGuard()

    override fun start() {
        running = true
        if (!WhisperModel.ready()) { Overlay.notice("尚未下載多語言模型：請到 App 的 ③ 按「下載多語言模型」"); return }
        Overlay.notice("載入多語言模型中…")
        Thread { runCatching { loop() }.onFailure { Overlay.notice("多語言引擎錯誤：${it.message}") } }
            .apply { isDaemon = true; name = "whisper"; priority = Thread.MAX_PRIORITY - 1; start() }
        if (Prefs.lang != "multi") Tr.prepare(Prefs.lang)
    }

    override fun feed(pcm: ByteArray, len: Int) {
        if (!running) return
        val n = len / 2
        val f = FloatArray(n)
        for (i in 0 until n) {
            val s = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
            f[i] = s.toShort() / 32768f
        }
        if (!q.offer(f)) q.clear()
    }

    private fun loop() {
        val lang = if (Prefs.lang == "multi") "" else Prefs.lang // 空字串＝自動判斷語言
        val rec = OfflineRecognizer(null, OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = WhisperModel.encoder.absolutePath,
                    decoder = WhisperModel.decoder.absolutePath,
                    language = lang,
                    task = "transcribe",
                ),
                tokens = WhisperModel.tokens.absolutePath,
                numThreads = 4,
                provider = "cpu",
            ),
        ))
        val vad = Vad(App.app.assets, VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx", threshold = 0.45f,
                minSilenceDuration = 0.3f, minSpeechDuration = 0.3f,
                windowSize = 512, maxSpeechDuration = 8.0f,
            ),
            sampleRate = 16000, numThreads = 1,
        ))
        Overlay.notice("多語言引擎就緒，等待影片聲音…")
        val win = 512
        var buf = FloatArray(0)
        try {
            while (running) {
                val chunk = q.poll(200, TimeUnit.MILLISECONDS) ?: continue
                buf += chunk
                var off = 0
                while (buf.size - off >= win) { vad.acceptWaveform(buf.copyOfRange(off, off + win)); off += win }
                buf = buf.copyOfRange(off, buf.size)
                while (!vad.empty()) {
                    val seg = vad.front(); vad.pop()
                    if (q.size > 60) continue // 落後太多：跳過舊句子
                    val st = rec.createStream()
                    st.acceptWaveform(seg.samples, 16000)
                    rec.decode(st)
                    val r = rec.getResult(st)
                    st.release()
                    val text = r.text.trim()
                    if (text.isEmpty() || !text.any { it.isLetterOrDigit() } || hallucination(text)) continue
                    val l = r.lang.replace(Regex("[<|>]"), "").trim().ifEmpty { if (lang.isNotEmpty()) lang else Tr.detect(text) }
                    if (TextFix.isFiller(text, l) || (lang.isEmpty() && guard.misheard(text, l))) continue
                    deliver(text, l, seg.samples.size / 16000f)
                }
            }
        } finally {
            runCatching { vad.release() }; runCatching { rec.release() }
        }
    }

    /** Whisper 在音樂／安靜片段常見的幻覺句 */
    private fun hallucination(t: String): Boolean {
        val s = t.lowercase()
        return listOf("thank you for watching", "thanks for watching", "please subscribe", "ご視聴ありがとうございました",
            "字幕由", "请不吝点赞", "amara.org").any { it in s }
    }

    private fun deliver(text: String, l: String, dur: Float) {
        val zh = Tr.toZh(text, l)
        val z = zh ?: ""
        if (l == "zh" || l == "yue") Overlay.sentence("", z) else Overlay.sentence(text, z)
        Transcript.add(if (l == "zh" || l == "yue") "" else text, z, dur)
    }

    override fun stop() { running = false; Tr.closeAll() }
}

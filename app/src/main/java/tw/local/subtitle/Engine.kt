package tw.local.subtitle

/** 字幕引擎：吃 16kHz 單聲道 16-bit PCM，產出原文＋繁中字幕 */
interface Engine {
    fun start()
    fun feed(pcm: ByteArray, len: Int)
    fun stop()

    companion object {
        const val RATE = 16000
    }
}

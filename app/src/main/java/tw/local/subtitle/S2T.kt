package tw.local.subtitle

/**
 * 簡體 → 台灣繁體（含台灣慣用詞，例：视频→影片、软件→軟體）。
 * 字典取自 OpenCC（Apache 2.0），以最長詞優先比對。
 */
object S2T {
    private class Dict(val map: HashMap<String, String>, val maxLen: Int)
    @Volatile private var st: Dict? = null
    @Volatile private var tw: Dict? = null

    private fun load(name: String): Dict {
        val m = HashMap<String, String>(65536)
        var max = 1
        App.app.assets.open(name).bufferedReader().useLines { lines ->
            lines.forEach { l ->
                val i = l.indexOf('\t')
                if (i > 0) { val k = l.substring(0, i); m[k] = l.substring(i + 1); if (k.length > max) max = k.length }
            }
        }
        return Dict(m, max)
    }

    @Synchronized fun warmUp() {
        if (st == null) st = load("s2t.txt")
        if (tw == null) tw = load("tw.txt")
    }

    private fun apply(d: Dict, s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            var hit = false
            var len = minOf(d.maxLen, s.length - i)
            while (len >= 1) {
                val v = d.map[s.substring(i, i + len)]
                if (v != null) { sb.append(v); i += len; hit = true; break }
                len--
            }
            if (!hit) { sb.append(s[i]); i++ }
        }
        return sb.toString()
    }

    fun convert(s: String): String {
        if (s.isEmpty()) return s
        warmUp()
        return tidy(apply(tw!!, apply(st!!, s)))
    }

    /** 台灣寫法：羣→群、萬億→兆；已經是「演算法」的字不要再變成「演演算法」 */
    fun tidy(s: String) = s.replace("羣", "群").replace("萬億", "兆").replace("演演算法", "演算法")

    /** AI 的輸出多半已經是台灣繁體，再轉一次反而會轉錯；裡面有簡體字才轉 */
    fun ensureTw(s: String): String {
        val enc = runCatching { java.nio.charset.Charset.forName("Big5").newEncoder() }.getOrNull() ?: return convert(s)
        return if (s.any { it in '\u4e00'..'\u9fff' && !enc.canEncode(it) }) convert(s) else tidy(s)
    }
}

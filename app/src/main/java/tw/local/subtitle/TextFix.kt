package tw.local.subtitle

/** 字幕文字的把關（和電腦版同一套規則）：碎字、碎句、語言誤判。純文字運算，不連網 */
object TextFix {
    /** 不用空白分詞的語言 */
    val noSpace = setOf("ja", "zh", "yue", "th", "lo", "km", "my")
    fun spaced(l: String) = l !in noSpace && l != "ko"

    private val FILLER = Regex("^(and|but|so|now|was|were|is|are|the|a|an|or|then|well|oh|ok|okay|um+|uh+|hmm+|yeah|like|that|to|of|you know|i mean)?[\\s.。,，!?…]*$", RegexOption.IGNORE_CASE)

    /** 「And.」「Was.」這種落單的碎字，硬翻只會翻錯 */
    fun isFiller(t: String, l: String) = l == "en" && (FILLER.matches(t.trim()) || GLUE.matches(t.trim()) || JUNK.matches(t.trim()))
    /** 只有連接詞的碎句（And so. / And the.）單獨翻沒有意義 */
    private val GLUE = Regex("^(?:(?:and|but|so|or|then|well|oh|ok|okay|um+|uh+|hmm+|like|the|a|to|of|because|you know|i mean)\\b[\\s,.，。…]*){2,3}$", RegexOption.IGNORE_CASE)
    /** 沒有內容的聲音：不要拿來當一句的開頭 */
    private val NOISE = Regex("^(?:um+|uh+|hmm+|yeah|oh|ok|okay)?[\\s.。,，!?…]*$", RegexOption.IGNORE_CASE)
    fun isNoise(t: String, l: String) = l == "en" && (NOISE.matches(t.trim()) || JUNK.matches(t.trim()))
    /** 很短的一聲被聽成「1en」「En」這類不是字的東西 */
    private val JUNK = Regex("^(\\d+(en|an|un|in|em|m|n)|en|em|un|mm+|ah|eh|er|h+m+)[\\s.。,，]*$", RegexOption.IGNORE_CASE)

    /** 講到一半、只有一兩個字：這時硬翻幾乎都是錯的，等多一點字再翻 */
    fun tooShort(t: String, l: String): Boolean {
        val s = t.trim(' ', '.', '。', ',', '，', '?', '？', '!', '！', '…')
        return if (spaced(l)) s.split(Regex("\\s+")).count { it.isNotEmpty() } < 3 else s.length < 4 && l != "zh" && l != "yue"
    }

    val dangling = ("and the a an of to that is are was were be been with for in on at by our your my his her their its we i you he she " +
        "they it who which because so but or from if when how as can will would could should into about than then whether while this these those " +
        "not just very really have has had do does did it's we're i'm i've we've you're they're there's let's think say said says like").split(" ").toSet()
}

/** 講話停頓一下就會被切成碎句（We want. / America's.），硬翻會變成跳來跳去的短句。先湊成像樣的一句再翻 */
class Joiner {
    private val parts = ArrayList<String>()
    var lang = ""; private set
    private var last = 0L
    /** 這一句第一段開始、最後一段結束的時間（給字幕紀錄對時用） */
    var from = 0L; private set
    var to = 0L; private set
    val empty get() = parts.isEmpty()

    fun add(text: String, l: String, now: Long, durMs: Long) {
        if (parts.isEmpty()) from = now - durMs
        parts += text.trim(); lang = l; last = now; to = now
    }

    fun text(): String = if (!TextFix.spaced(lang) && lang != "ko") parts.joinToString("")
        else parts.mapIndexed { i, p -> if (i < parts.size - 1) p.trimEnd('.') else p }.joinToString(" ")

    /** 湊到一半的句子＋正在講的這段（只給畫面看，不會記下來） */
    fun preview(more: String): String {
        val gap = if (TextFix.spaced(lang) || lang == "ko") " " else ""
        return text().trimEnd('.') + gap + more.trim()
    }

    private fun words(): Double = if (TextFix.spaced(lang)) text().split(Regex("\\s+")).size.toDouble()
        else text().count { it.isLetterOrDigit() } / 2.0

    /** speaking＝對方已經開口講下一段：這時不算停頓，等那一段講完再一起翻 */
    fun ready(now: Long, speaking: Boolean = false): Boolean {
        if (parts.isEmpty()) return false
        val n = words(); val tail = parts.last()
        val w = tail.lowercase().split(Regex("\\s+")).last().filter { it in 'a'..'z' || it == '\'' }
        val whole = n >= 7 && !(lang == "en" && w in TextFix.dangling) || (n >= 3 && tail.takeLast(1) in listOf("?", "？", "!", "！"))
        return whole || n >= 24 || now - last > (if (speaking) 9000 else 2200)
    }

    fun clear() = parts.clear()
}

/** 整段都是韓文，突然冒出兩三個字的日文，幾乎都是語言判斷錯誤：略過。真的換語言時，長句或連續兩句就會放行 */
class LangGuard {
    private val recent = ArrayDeque<String>()
    private var odd = false

    private fun odd(text: String, l: String): Boolean {
        val main = recent.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return false
        return main.value >= 4 && l != main.key && text.count { it.isLetterOrDigit() } < 7 && l in setOf("ja", "ko", "zh")
    }

    /** 講到一半的字幕用：只看、不記 */
    fun peek(text: String, l: String) = odd(text, l)

    fun misheard(text: String, l: String): Boolean {
        if (!odd && odd(text, l)) { odd = true; return true }
        odd = false
        recent.addLast(l); while (recent.size > 6) recent.removeFirst()
        return false
    }
}

/** 英文大數字（million／billion）翻中文很容易差十倍：翻完核對一次，差十倍百倍就改正，對不上就把正確數字附在後面 */
object NumCheck {
    private val WORDS: Map<String, Double> = HashMap<String, Double>().apply {
        "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen"
            .split(" ").forEachIndexed { i, w -> put(w, i + 1.0) }
        "twenty thirty forty fifty sixty seventy eighty ninety".split(" ").forEachIndexed { i, w -> put(w, 20.0 + i * 10) }
        put("a", 1.0); put("half", 0.5)
    }
    private val SCALE = mapOf("thousand" to 1e3, "million" to 1e6, "billion" to 1e9, "trillion" to 1e12)
    private val W = WORDS.keys.sortedByDescending { it.length }.joinToString("|")
    private val EN = Regex("(?<![\\w.])(\\d[\\d,]*(?:\\.\\d+)?|(?:$W)(?:[ -](?:$W))?)(\\s+hundred)?[\\s-]+(thousand|million|billion|trillion)\\b", RegexOption.IGNORE_CASE)
    private val CN = "零一二三四五六七八九".withIndex().associate { it.value to it.index.toDouble() } + mapOf('兩' to 2.0, '〇' to 0.0)
    private val ZH = Regex("(\\d[\\d,]*(?:\\.\\d+)?|[零〇一二兩三四五六七八九十百千點]+)\\s*([十百千]?[萬億兆])?")
    private val UNIT = mapOf('十' to 10.0, '百' to 100.0, '千' to 1000.0, '萬' to 1e4, '億' to 1e8, '兆' to 1e12)

    fun en(text: String): List<Pair<String, Double>> = EN.findAll(text).map { m ->
        val n = m.groupValues[1].lowercase().replace(",", "")
        val v = when {
            n.startsWith("half") -> 0.5
            n[0].isDigit() -> n.toDouble()
            else -> n.split(' ', '-').sumOf { WORDS[it] ?: 0.0 }
        }
        m.value.trim() to v * (if (m.groupValues[2].isNotEmpty()) 100 else 1) * SCALE.getValue(m.groupValues[3].lowercase())
    }.toList()

    /** 10,000／10000 這種純數字（五位以上，或有千分位）：翻譯也會寫成「100萬」。四位數可能是年份，不碰 */
    private val DIGITS = Regex("(?<![\\w.,])(\\d{1,3}(?:,\\d{3})+|\\d{5,12})(?![\\w,]|\\.\\d|[\\s-]+(?:hundred|thousand|million|billion|trillion)\\b)", RegexOption.IGNORE_CASE)
    fun digits(text: String): List<Double> = DIGITS.findAll(text).mapNotNull { it.value.replace(",", "").toDoubleOrNull() }.filter { it >= 1000 }.toList()

    private fun cn(s: String): Double {
        val p = s.indexOf('點')
        if (p >= 0) {
            var f = 0.1; var r = cn(s.substring(0, p))
            for (c in s.substring(p + 1)) { r += (CN[c] ?: 0.0) * f; f /= 10 }
            return r
        }
        var total = 0.0; var cur = 0.0
        for (c in s) if (c == '十' || c == '百' || c == '千') { total += (if (cur == 0.0) 1.0 else cur) * UNIT.getValue(c); cur = 0.0 } else cur = CN[c] ?: 0.0
        return total + cur
    }

    private class Num(val range: IntRange, val v: Double, val alone: Boolean, val big: Boolean)

    /** 中文裡的數值；「一億兩千萬」會同時收進各段和相加的結果 */
    private fun zh(text: String): List<Num> {
        val out = ArrayList<Num>(); var run = 0.0; var end = -1
        for (m in ZH.findAll(text)) {
            val s = m.groupValues[1]; val u = m.groupValues[2]
            var v = if (s[0].isDigit()) s.replace(",", "").toDoubleOrNull() ?: continue else cn(s)
            for (c in u) v *= UNIT.getValue(c)
            val joined = m.range.first == end
            if (joined && out.isNotEmpty()) out[out.size - 1] = out.last().let { Num(it.range, it.v, false, it.big) }
            run = if (joined) run + v else v
            end = m.range.last + 1
            out += Num(m.range, v, !joined, u.isNotEmpty())
            if (joined) out += Num(m.range, run, false, true)
        }
        return out
    }

    fun show(v: Double): String {
        for ((n, k) in listOf("兆" to 1e12, "億" to 1e8, "萬" to 1e4)) if (v >= k) return trim(v / k) + n
        return trim(v)
    }
    private fun trim(x: Double) = java.math.BigDecimal(x).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private class Fuzzy(val r: Regex, val say: String, val need: String, val bad: Regex?)
    private val FUZZY = listOf(
        listOf("hundreds of thousands", "數十萬", "十萬", ""), listOf("tens of thousands", "數萬", "萬", "[十百千]萬"),
        listOf("hundreds of millions", "數億", "億", "[十百千]億"), listOf("tens of millions", "數千萬", "千萬", ""),
        listOf("hundreds of billions", "數千億", "千億", ""), listOf("tens of billions", "數百億", "百億", ""),
        listOf("(?<!of )millions of|multi[- ]?million", "數百萬", "百萬", ""), listOf("(?<!of )billions of|multi[- ]?billion", "數十億", "十億", ""),
        listOf("(?<!of )trillions of|multi[- ]?trillion", "數兆", "兆", ""))
        .map { Fuzzy(Regex("\\b(?:${it[0]})\\b", RegexOption.IGNORE_CASE), it[1], it[2], if (it[3].isEmpty()) null else Regex(it[3])) }

    private fun near(a: Double, b: Double) = Math.abs(a - b) <= b * 0.001

    /** 給 AI 翻譯看的提示：先把數字換算好 */
    fun hint(orig: String): String {
        val x = en(orig).map { "${it.first}＝${show(it.second)}" } + digits(orig).filter { it >= 10000 }.map { "${trim(it)}＝${show(it)}" } +
            FUZZY.mapNotNull { f -> f.r.find(orig)?.let { "${it.value}＝${f.say}" } }
        return if (x.isEmpty()) "" else "（數字：${x.joinToString("、")}）"
    }

    fun fix(orig: String, zh0: String): String {
        if (zh0.isBlank()) return zh0
        var zh = zh0
        // 純數字只改正、不加註（可能是編號）
        val want = en(orig) + digits(orig).map { "" to it }
        val note = ArrayList<String>()
        for ((src, v) in want) {
            val nums = zh(zh)
            if (nums.any { near(it.v, v) }) continue
            // 只差十倍、百倍的那個數字就是翻錯的，直接改正
            val wrong = nums.filter { n -> n.alone && n.big && want.none { near(n.v, it.second) } && n.v > 0 &&
                Math.log10(n.v / v).let { Math.abs(it - Math.rint(it)) < 0.001 && Math.abs(it) in 0.5..4.5 } }
            if (wrong.size == 1) zh = zh.replaceRange(wrong[0].range, show(v)) else if (src.isNotEmpty()) note += "$src＝${show(v)}"
        }
        for (f in FUZZY) {
            val m = f.r.find(orig) ?: continue
            if (f.need !in zh || f.bad?.containsMatchIn(zh) == true) note += "${m.value}＝${f.say}"
        }
        return if (note.isEmpty()) zh else zh.trimEnd('。') + "（${note.joinToString("、")}）"
    }
}

/** 影片講到的話 → 用 Google 查證的網址 */
object Check {
    fun url(line: String): String {
        val q = line.replace(Regex("（[^（）]*＝[^（）]*）"), "").replace(Regex("\\s+"), " ").trim().trimEnd('。', '.', '，', ',').take(80)
        return "https://www.google.com/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")
    }
}

/** 紀錄搜尋：多個關鍵字用空白分開，每個都要出現（中文或原文都算），不分大小寫 */
object Search {
    /** 台灣／臺灣兩種寫法都找得到 */
    private fun same(s: String) = s.lowercase().replace('臺', '台')
    fun words(q: String) = same(q).trim().split(Regex("[\\s　]+")).filter { it.isNotEmpty() }
    fun hit(ws: List<String>, orig: String, zh: String): Boolean {
        if (ws.isEmpty()) return false
        val s = same(zh) + "\n" + same(orig)
        return ws.all { it in s }
    }
}

/** 一行放不下的字幕怎麼斷：先看標點，沒有標點就平均分，不要最後只剩一兩個字自己一行 */
object Wrap {
    private const val MARKS = "，。！？；：、,!?;: "

    fun split(s0: String, maxW: Float, width: (String) -> Float): List<String> {
        val s = s0.trim().trimEnd('。', '.', '，', ',')
        if (s.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var rest = s
        while (rest.isNotEmpty()) {
            val w = width(rest)
            if (w <= maxW) { out += rest; break }
            var e = 1
            while (e < rest.length && width(rest.substring(0, e + 1)) <= maxW) e++
            val tail = minOf(4, rest.length / 3).coerceAtLeast(1)       // 後面至少留幾個字
            // 往回找標點，讓斷句自然（不要切得太短，也不要讓下一行只剩一兩個字）
            var cut = 0
            val n = Math.ceil((w / maxW).toDouble()).toInt().coerceAtLeast(2)
            for (k in e downTo 3) {
                // 太前面的標點只在「不會因此多出一行」時才用
                if (k < e * 0.55 && width(rest.substring(k)) > (n - 1) * maxW) break
                if (rest[k - 1] in MARKS && rest.length - k >= tail) { cut = k; break }
            }
            if (cut == 0) {
                // 沒有標點：照剩下的長度平均分
                cut = Math.ceil(rest.length / n.toDouble()).toInt().coerceIn(1, e)
                // 不要從詞的中間切開：找最靠近的詞邊界（Android 內建中文斷詞）
                val it = java.text.BreakIterator.getWordInstance(java.util.Locale.TAIWAN).apply { setText(rest) }
                var best = -1; var b = it.first()
                while (b != java.text.BreakIterator.DONE) {
                    if (b in 2..e && rest.length - b >= tail && !glued(rest[b - 1], rest[b]) &&
                        (best < 0 || Math.abs(b - cut) < Math.abs(best - cut))) best = b
                    b = it.next()
                }
                if (best > 0) cut = best
            }
            out += rest.substring(0, cut).trim().trimEnd('，', ',', '、')
            rest = rest.substring(cut).trimStart('，', '。', ',', ' ', '、')
        }
        return out.filter { it.isNotBlank() }
    }

    /** 英文單字、數字（含 300萬、2003年 的單位）、標點前面都不能切 */
    private fun glued(a: Char, b: Char) = (word(a) && word(b)) || (a.isDigit() && b in "十百千萬億兆年月日點分秒個元倍歲%％") || b in MARKS || (a in "第約" && b.isDigit())

    private fun word(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '\''
}

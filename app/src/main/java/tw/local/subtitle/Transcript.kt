package tw.local.subtitle

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 字幕紀錄：開字幕時自動記下每一句（時間、原文、繁中），可匯出 TXT／SRT。
 * 時間從「開始字幕」那一刻起算。
 */
object Transcript {
    const val KEY = "record"
    fun enabled() = Prefs.bool(KEY, true)

    val dir: File get() = File(App.app.filesDir, "transcripts").apply { mkdirs() }
    @Volatile private var file: File? = null
    private var startMs = 0L
    private var lastEnd = 0L
    private val lock = Any()

    fun begin(): Unit = synchronized(lock) {
        if (!enabled()) { file = null; return }
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        file = File(dir, "$name.tsv")
        startMs = System.currentTimeMillis(); lastEnd = 0
        prune()
    }

    fun end(): Unit = synchronized(lock) {
        file?.let { if (it.exists() && it.length() == 0L) it.delete() }
        file = null
    }

    /** 記錄一句定稿字幕；durSec = 這句聲音長度（不知道就給 0，用字數估） */
    fun add(orig: String, zh: String, durSec: Float = 0f, endedAt: Long = System.currentTimeMillis()): Unit = synchronized(lock) {
        val f = file ?: return
        if (orig.isBlank() && zh.isBlank()) return
        val now = endedAt - startMs
        val dur = if (durSec > 0) (durSec * 1000).toLong() else (800L + maxOf(zh.length, orig.length / 3) * 180L).coerceAtMost(6000)
        val st = maxOf(lastEnd, now - dur - 300)
        val en = maxOf(st + 800, now + 1200)
        lastEnd = en
        fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').trim()
        runCatching { f.appendText("$st\t$en\t${clean(orig)}\t${clean(zh)}\n") }
        Unit
    }

    /** 只保留最近 30 筆 */
    private fun prune() {
        dir.listFiles { x -> x.name.endsWith(".tsv") }?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete(); Summary.cacheFile(it).delete() }
    }

    data class Line(val st: Long, val en: Long, val orig: String, val zh: String)

    fun sessions(): List<File> =
        dir.listFiles { x -> x.name.endsWith(".tsv") && x.length() > 0 }?.sortedByDescending { it.name } ?: emptyList()

    fun lines(f: File): List<Line> = f.readLines().mapNotNull {
        val p = it.split('\t'); if (p.size < 4) null else Line(p[0].toLongOrNull() ?: 0, p[1].toLongOrNull() ?: 0, p[2], p[3])
    }

    /** 一句字幕在哪一筆紀錄的第幾句 */
    class Hit(val file: File, val index: Int, val line: Line)

    /** 搜尋所有紀錄（中文或原文都找，新的在前面）；請在背景執行緒呼叫 */
    fun search(q: String, max: Int = 200): List<Hit> {
        val ws = Search.words(q)
        val out = ArrayList<Hit>()
        if (ws.isEmpty()) return out
        for (f in sessions()) {
            runCatching { lines(f) }.getOrDefault(emptyList()).forEachIndexed { i, l ->
                if (Search.hit(ws, l.orig, l.zh)) out += Hit(f, i, l)
            }
            if (out.size >= max) break
        }
        return out.take(max)
    }

    fun time(l: Line) = hms(l.st, false)
    fun date(f: File): String = runCatching {
        SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(f.nameWithoutExtension)!!)
    }.getOrDefault(f.nameWithoutExtension)

    fun label(f: File): String {
        val n = f.nameWithoutExtension // yyyyMMdd_HHmmss
        val d = runCatching { SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(n) }.getOrNull()
        val t = if (d != null) SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(d) else n
        return "$t（${lines(f).size} 句）"
    }

    private fun hms(ms: Long, srt: Boolean): String {
        val h = ms / 3_600_000; val m = ms / 60_000 % 60; val s = ms / 1000 % 60; val x = ms % 1000
        return if (srt) String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, x)
               else String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun toTxt(f: File): String = buildString {
        append("即時繁中字幕 紀錄 ${label(f)}\n（時間從開始字幕起算）\n\n")
        Summary.cached(f)?.let { append("【AI 重點摘要】\n").append(it.trim()).append("\n\n【完整字幕】\n") }
        for (l in lines(f)) {
            append("[${hms(l.st, false)}] ").append(l.zh.ifBlank { l.orig }).append('\n')
            if (l.orig.isNotBlank() && l.zh.isNotBlank()) append("           ").append(l.orig).append('\n')
        }
    }

    fun toSrt(f: File, bilingual: Boolean): String = buildString {
        lines(f).forEachIndexed { i, l ->
            append(i + 1).append('\n')
            append(hms(l.st, true)).append(" --> ").append(hms(l.en, true)).append('\n')
            append(l.zh.ifBlank { l.orig }).append('\n')
            if (bilingual && l.orig.isNotBlank() && l.zh.isNotBlank()) append(l.orig).append('\n')
            append('\n')
        }
    }

    private fun exportName(f: File, ext: String) = "字幕_${f.nameWithoutExtension}.$ext"

    /** 存到手機「下載／即時繁中字幕」資料夾，回傳顯示路徑 */
    fun saveToDownloads(ctx: Context, f: File, ext: String, content: String): String {
        val name = exportName(f, ext)
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, if (ext == "srt") "application/x-subrip" else "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/即時繁中字幕")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("無法建立檔案")
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(content.toByteArray()) }
        return "下載／即時繁中字幕／$name"
    }

    /** 分享（LINE、雲端硬碟…） */
    fun share(ctx: Context, f: File, ext: String, content: String) {
        val out = File(ctx.cacheDir, "export").apply { mkdirs() }
        val x = File(out, exportName(f, ext)).apply { writeText(content) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", x)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "分享字幕紀錄"))
    }
}

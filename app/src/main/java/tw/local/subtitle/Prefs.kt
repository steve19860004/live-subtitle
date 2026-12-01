package tw.local.subtitle

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private val sp: SharedPreferences by lazy { App.app.getSharedPreferences("cfg", Context.MODE_PRIVATE) }
    fun bool(k: String, def: Boolean = false) = sp.getBoolean(k, def)
    fun int(k: String, def: Int) = sp.getInt(k, def)
    fun str(k: String, def: String = "") = sp.getString(k, def) ?: def
    fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    fun put(k: String, v: String) = sp.edit().putString(k, v).apply()
    fun put(k: String, v: Float) = sp.edit().putFloat(k, v).apply()
    fun float(k: String, def: Float) = runCatching { sp.getFloat(k, def) }.getOrDefault(def)

    // 設定鍵
    const val ENGINE = "engine"          // offline / gemini
    const val LANG = "lang"              // 見 langs
    const val BILINGUAL = "bilingual"    // 中＋原文
    const val FONT = "font"              // 0 黑體 1 明體 2 粗黑
    const val SIZE = "size"              // sp
    const val BG = "bg"                  // 背景深淺 0~100
    const val POS_Y = "pos_y"            // 距離底部 px
    const val LOCK = "lock"              // 點擊穿透
    const val KEY = "gemini_key"
    const val MODEL = "gemini_model"
    const val SAVER = "saver"            // 省額度模式
    const val RECOG = "recognizer"       // 指定語音服務 component
    const val LIVE = "live_mode"         // smooth 平穩（預設）/ fast 最快 / stable 講完才出
    val liveMode get() = str(LIVE, "smooth")
    /** 邊講邊出字的更新間隔（毫秒），0 = 不邊講邊出 */
    val liveIntervalMs get() = when (liveMode) { "fast" -> 600L; "stable" -> 0L; else -> 1500L }
    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    val engine get() = str(ENGINE, "offline")
    val lang get() = str(LANG, "en")

    /** 影片原文選項（代碼 → 名稱） */
    val langs = linkedMapOf(
        "auto" to "自動偵測（中英日韓粵，最快）",
        "multi" to "自動偵測（全部語言）",
        "en" to "英文", "ja" to "日文", "ko" to "韓文",
        "zh" to "中文（簡體影片轉繁體）", "yue" to "粵語",
        "fr" to "法文", "de" to "德文", "es" to "西班牙文", "pt" to "葡萄牙文", "it" to "義大利文",
        "ru" to "俄文", "uk" to "烏克蘭文", "pl" to "波蘭文", "nl" to "荷蘭文", "sv" to "瑞典文",
        "tr" to "土耳其文", "ar" to "阿拉伯文", "hi" to "印地文",
        "vi" to "越南文", "th" to "泰文", "id" to "印尼文", "ms" to "馬來文", "tl" to "菲律賓文",
    )
    /** 免費模式用 SenseVoice 的語言（其餘用 Whisper 多語言模型） */
    val senseLangs = setOf("auto", "en", "ja", "ko", "zh", "yue")
    val needWhisper get() = engine == "offline" && source == "audio" && lang !in senseLangs

    const val ONLY_PKG = "only_pkg"      // 只聽這個 App 的聲音（空字串＝全部）
    const val SOURCE = "source"          // audio 聽聲音 / screen 讀畫面字幕
    val source get() = str(SOURCE, "audio")

    fun langLabel(l: String = lang) = when (l) {
        "auto" -> "自動偵測"; "multi" -> "自動偵測（全語言）"; "zh" -> "中文"
        else -> langs[l] ?: l
    }
    fun langTag(l: String = lang) = when (l) { "ja" -> "ja-JP"; "ko" -> "ko-KR"; "zh" -> "zh-TW"; else -> "en-US" }
    /** 自動偵測時輪流嘗試的語言 */
    val autoLangs = listOf("en", "ja", "ko", "zh")
}

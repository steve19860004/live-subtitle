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

    // 設定鍵
    const val ENGINE = "engine"          // offline / gemini
    const val LANG = "lang"              // en / ja / ko / zh / auto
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

    fun langLabel(l: String = lang) = when (l) { "ja" -> "日文"; "ko" -> "韓文"; "zh" -> "中文"; "auto" -> "自動偵測"; else -> "英文" }
    fun langTag(l: String = lang) = when (l) { "ja" -> "ja-JP"; "ko" -> "ko-KR"; "zh" -> "zh-TW"; else -> "en-US" }
    /** 自動偵測時輪流嘗試的語言 */
    val autoLangs = listOf("en", "ja", "ko", "zh")
}

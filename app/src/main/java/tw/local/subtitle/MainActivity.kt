package tw.local.subtitle

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var box: LinearLayout
    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * density).toInt()
    private val dark get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val accent = Color.parseColor("#E0A800")
    private val cardBg get() = if (dark) Color.parseColor("#262626") else Color.WHITE
    private val pageBg get() = if (dark) Color.parseColor("#141414") else Color.parseColor("#F2F4F7")
    private val tMain get() = if (dark) Color.parseColor("#F2F2F2") else Color.parseColor("#1D1D1D")
    private val tSub get() = if (dark) Color.parseColor("#AAAAAA") else Color.parseColor("#666666")
    private val ok = Color.parseColor("#2E9E5B")
    private val bad = Color.parseColor("#D04545")
    private var previewing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pageBg); fitsSystemWindows = true }
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(6)) }
        header.addView(TextView(this).apply { text = "即時繁中字幕"; textSize = 21f; setTypeface(typeface, Typeface.BOLD); setTextColor(tMain) })
        header.addView(TextView(this).apply { text = "任何 App 播影片，自動上台灣繁體中文字幕（免 Root）"; textSize = 12.5f; setTextColor(tSub) })
        root.addView(header)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(40)) }
        scroll.addView(box)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); BubbleService.start(this); render() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- UI 小工具 ----------
    private fun round(c: Int, r: Int = 14) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun card(build: LinearLayout.() -> Unit) {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(cardBg); setPadding(dp(16), dp(14), dp(16), dp(14)) }
        box.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }); c.build()
    }
    private fun LinearLayout.title(s: String) = addView(TextView(context).apply {
        text = s; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(accent); setPadding(0, 0, 0, dp(6))
    })
    private fun LinearLayout.txt(s: CharSequence, size: Float = 14f, color: Int? = null): TextView {
        val t = TextView(context).apply { text = s; textSize = size; setTextColor(color ?: tMain); setLineSpacing(0f, 1.15f) }
        addView(t, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2); bottomMargin = dp(2) }); return t
    }
    private fun LinearLayout.hint(s: CharSequence) = txt(s, 12.5f, tSub)
    private fun LinearLayout.btn(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val b = Button(context).apply {
            text = label; isAllCaps = false; textSize = if (primary) 16f else 14f; gravity = Gravity.CENTER
            setTextColor(if (primary) Color.BLACK else tMain)
            background = round(if (primary) accent else (if (dark) Color.parseColor("#353535") else Color.parseColor("#E9EDF2")), 10)
            setPadding(dp(12), dp(10), dp(12), dp(10)); minHeight = dp(if (primary) 52 else 44); stateListAnimator = null
            setOnClickListener { onClick() }
        }
        addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); bottomMargin = dp(5) }); return b
    }
    private fun LinearLayout.status(label: String, granted: Boolean, onFix: () -> Unit) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        row.addView(TextView(context).apply { text = label; textSize = 14f; setTextColor(tMain) }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(context).apply { text = if (granted) "● 已允許" else "● 點此開啟"; textSize = 12.5f; setTextColor(if (granted) ok else bad) })
        if (!granted) row.setOnClickListener { onFix() }
        addView(row)
    }
    private fun LinearLayout.radios(opts: List<Pair<String, String>>, key: String, def: String, onPick: (String) -> Unit = {}) {
        val g = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val cur = Prefs.str(key, def)
        opts.forEach { (v, label) ->
            g.addView(RadioButton(context).apply {
                text = label; textSize = 14f; setTextColor(tMain); id = android.view.View.generateViewId()
                isChecked = v == cur
                setOnCheckedChangeListener { _, c -> if (c) { Prefs.put(key, v); onPick(v) } }
            })
        }
        addView(g)
    }
    private fun LinearLayout.toggle(label: String, key: String, def: Boolean, onChange: (Boolean) -> Unit = {}) {
        addView(Switch(context).apply {
            text = label; textSize = 14f; setTextColor(tMain); isChecked = Prefs.bool(key, def)
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, v -> Prefs.put(key, v); onChange(v) }
        })
    }
    private fun LinearLayout.slider(label: String, key: String, def: Int, min: Int, max: Int, unit: String, onChange: () -> Unit) {
        val tv = txt("$label：${Prefs.int(key, def)}$unit", 13.5f)
        addView(SeekBar(context).apply {
            this.max = max - min; progress = Prefs.int(key, def) - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) { if (u) { Prefs.put(key, p + min); tv.text = "$label：${p + min}$unit"; onChange() } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        })
    }
    private fun LinearLayout.input(hintText: String, key: String, def: String, password: Boolean = false) {
        addView(EditText(context).apply {
            hint = hintText; setText(Prefs.str(key, def)); textSize = 14f; setTextColor(tMain); setHintTextColor(tSub); isSingleLine = true
            inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { Prefs.put(key, e.toString().trim()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
    }

    private fun restartHint() { if (CaptionService.running) toast("設定已存，請按「停止」再「開始」才會套用") }

    // ---------- 畫面 ----------
    private fun render() {
        box.removeAllViews()

        card {
            title("① 開始")
            if (CaptionService.running) {
                txt("● 字幕執行中（${Prefs.langLabel()} → 繁中）", 14f, ok)
                btn("停止字幕", true) { CaptionService.stop(this@MainActivity); App.ui(400) { render() } }
            } else {
                btn("開始上字幕", true) { startActivity(Intent(this@MainActivity, StartActivity::class.java)) }
            }
            toggle("懸浮按鈕「字」：在任何 App 點一下開／關字幕（長按開設定）", BubbleService.KEY, true) { on ->
                if (on) {
                    if (!Overlay.canDraw(this@MainActivity)) toast("請先到 ② 允許「顯示在其他 App 上層」")
                    BubbleService.start(this@MainActivity)
                } else BubbleService.stop(this@MainActivity)
            }
            hint("按開始後切到 YouTube、瀏覽器或任何影片 App 播放即可。字幕可以上下拖曳調整位置。\n小技巧：把下拉選單的「繁中字幕」圖塊加進快速設定，看片時一鍵開關。")
        }

        card {
            title("② 權限")
            status("顯示在其他 App 上層（懸浮字幕）", Overlay.canDraw(this@MainActivity)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            status("錄音（只擷取影片播放的聲音）", checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            }
            if (Build.VERSION.SDK_INT >= 33) status("通知（顯示停止按鈕）", checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
            txt(Shell.statusText(), 13.5f, if (Shell.ready()) ok else tSub)
            btn(if (Shell.ready()) "Shizuku 一鍵授權（免每次確認視窗）" else "連接 Shizuku（選用加強模式）") {
                if (!Shell.running()) { toast("請先開啟 Shizuku App 並啟動服務"); return@btn }
                Shell.request { g ->
                    if (!g) { App.ui { toast("Shizuku 未授權") }; return@request }
                    App.bg { val r = ShizukuBoost.grantAll(); App.ui { toast(r); render() } }
                }
            }
            hint("不用 Shizuku 也能用：每次開始時系統會問「要開始錄製或投放嗎？」，選「整個螢幕」→ 開始即可（只拿聲音，不錄畫面）。\n有 Shizuku 的話一鍵授權後，之後開字幕就不再跳確認視窗，也會自動加入電池白名單避免被殺。")
        }

        card {
            title("③ 影片語言與辨識引擎")
            txt("影片原文", 13.5f, tSub)
            radios(listOf(
                "auto" to "自動偵測（英／日／韓／中，自動判斷）",
                "en" to "英文", "ja" to "日文", "ko" to "韓文",
                "zh" to "中文（簡體、大陸片直接轉成繁體字幕）"
            ), Prefs.LANG, "en") { restartHint() }
            hint("確定是哪種語言時直接選它最準；自動偵測在 Gemini 模式最準，免費模式要看手機的 Google 語音服務是否支援自動偵測（Android 14 以上較好）。")
            txt("引擎", 13.5f, tSub)
            radios(listOf(
                "offline" to "免費離線（Google 語音服務＋裝置上翻譯，不限次數）",
                "gemini" to "Gemini 高品質（翻譯較自然，耗 API 額度）"
            ), Prefs.ENGINE, "offline") { restartHint(); render() }
            if (Prefs.engine == "offline") {
                if (!OfflineEngine.supported()) txt("⚠ 免費模式需要 Android 13 以上，此手機請改用 Gemini。", 13f, bad)
                val svc = OfflineEngine.pick(this@MainActivity)
                if (svc == null) {
                    txt("⚠ 找不到 Google 語音服務（陸版手機常見）", 13f, bad)
                    btn("安裝 Speech Services by Google") {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts"))) }
                            .onFailure { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.tts"))) }
                    }
                } else {
                    txt("語音服務：${svc.packageName}", 13f, ok)
                    if (Shell.ready()) {
                        val tv = txt("背景麥克風（看影片時需要）：檢查中…", 13f, tSub)
                        App.bg {
                            val m = ShizukuBoost.micMode(svc.packageName)
                            App.ui { tv.text = "背景麥克風（看影片時需要）：$m"; tv.setTextColor(if (m == "隨時允許") ok else bad) }
                        }
                        btn("用 Shizuku 開啟語音服務背景麥克風") {
                            App.bg { ShizukuBoost.grantMic(svc.packageName); App.ui { toast("已設定，請重新開啟字幕"); render() } }
                        }
                    } else hint("⚠ 陸版手機的語音服務常被限制「只能前景用麥克風」，切到影片 App 後會被擋。需用 Shizuku 開成「隨時允許」，或改用 Gemini 模式。")
                    status("語音服務的麥克風權限", OfflineEngine.micGranted(this@MainActivity, svc.packageName)) {
                        if (Shell.ready()) {
                            App.bg {
                                Shell.exec("pm grant ${svc.packageName} android.permission.RECORD_AUDIO")
                                Shell.exec("appops set ${svc.packageName} RECORD_AUDIO allow")
                                App.ui { toast("已用 Shizuku 開啟"); render() }
                            }
                        } else {
                            toast("請在下一頁：權限 → 麥克風 → 允許")
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${svc.packageName}")))
                        }
                    }
                }
                val all = OfflineEngine.services(this@MainActivity)
                if (all.size > 1) btn("切換語音服務") {
                    val names = all.map { it.packageName }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity).setTitle("選擇語音服務").setItems(names) { _, i ->
                        Prefs.put(Prefs.RECOG, all[i].flattenToString()); render()
                    }.show()
                }
                hint("第一次使用會自動下載該語言的翻譯模型（約 30MB）。翻譯是逐句直翻，品質普通；想要更通順選 Gemini。")
            } else {
                input("Gemini API Key（到 aistudio.google.com 免費申請）", Prefs.KEY, "", true)
                input("模型名稱", Prefs.MODEL, Prefs.DEFAULT_MODEL)
                toggle("省額度模式（每段較長、請求次數減半）", Prefs.SAVER, false)
                hint("免費額度每天有上限，連續看長片很容易用完（會顯示 429）。用完時字幕會提示，可切回免費離線模式。")
            }
        }

        card {
            title("④ 字幕樣式")
            radios(listOf("1" to "中文＋原文雙語同步（原文在上，中文在下）", "0" to "只顯示中文"), "bilingual_s",
                if (Prefs.bool(Prefs.BILINGUAL, true)) "1" else "0") { Prefs.put(Prefs.BILINGUAL, it == "1"); preview() }
            txt("字型", 13.5f, tSub)
            radios(Overlay.fontNames.mapIndexed { i, n -> i.toString() to n }, "font_s", Prefs.int(Prefs.FONT, 0).toString()) {
                Prefs.put(Prefs.FONT, it.toInt()); preview()
            }
            slider("字級", Prefs.SIZE, 20, 14, 34, "sp") { preview() }
            slider("底色深淺", Prefs.BG, 45, 0, 90, "%") { preview() }
            toggle("鎖定字幕（點擊穿透，不擋影片操作）", Prefs.LOCK, false) { Overlay.applyStyle() }
            btn("預覽字幕樣式") { preview() }
            hint("規則：每次只顯示一句、中文一定是一行；句子太長會在標點處自動切段輪播，原文同步切段。")
        }

        card {
            title("說明")
            hint("• 原理：用 Android 的「播放聲音擷取」拿到影片聲音 → 辨識 → 翻成台灣繁中 → 懸浮字幕。全程免 Root。\n" +
                "• Netflix、Disney+ 等有版權保護的 App 會禁止擷取聲音，這些 App 無法上字幕。YouTube、瀏覽器、FB、IG 等一般都可以。\n" +
                "• 執行中狀態列會出現投放／錄製圖示，這是系統規定，屬正常現象。\n" +
                "• vivo／iQOO：到「設定 → 電池 → 後台耗電管理」把本 App 設為允許；小米：設定 → 應用設定 → 本 App → 省電策略 → 無限制。")
            txt("版本 ${packageManager.getPackageInfo(packageName, 0).versionName}｜GPLv3 開源｜簡繁字典來自 OpenCC", 11.5f, tSub)
        }
    }

    private fun preview() {
        Overlay.applyStyle()
        if (CaptionService.running) { Overlay.sentence("This is how your subtitles will look.", "這是字幕的樣子，一次只會顯示一句"); return }
        if (!Overlay.canDraw(this)) { toast("請先允許「顯示在其他 App 上層」"); return }
        Overlay.show(this)
        App.ui(250) { Overlay.applyStyle(); Overlay.sentence("This is how your subtitles will look.", "這是字幕的樣子，一次只會顯示一句") }
        if (!previewing) {
            previewing = true
            App.ui(6000) { previewing = false; if (!CaptionService.running) Overlay.hide() }
        }
    }
}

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
        if (savedInstanceState == null) openCheck(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); openCheck(i) }

    /** 從通知按「查證」進來：列出剛剛講的幾句 */
    private fun openCheck(i: Intent?) { if (i?.action == CaptionService.ACTION_CHECK) App.ui(300) { if (!isFinishing) recentCheck() } }

    override fun onPause() { super.onPause(); App.main.removeCallbacks(quietTick) }

    /** 主畫面開著時，沒聲音的提醒會自動出現／消失 */
    private var quietView: TextView? = null
    private var shownState = 0
    private fun state() = if (CaptionService.running) 2 else if (CaptionService.alive) 1 else 0
    private fun showQuiet() {
        val h = CaptionService.quietHint(this); val v = quietView ?: return
        v.text = "⚠ $h"; v.visibility = if (h == null) android.view.View.GONE else android.view.View.VISIBLE
    }
    private val quietTick = object : Runnable {
        override fun run() {
            // 用「字」或通知切換了狀態：畫面跟著更新
            if (shownState != state()) render() else showQuiet()
            App.main.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!BubbleService.autoHide() || CaptionService.alive) BubbleService.start(this)
        render()
        App.main.removeCallbacks(quietTick); App.main.postDelayed(quietTick, 1000)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun openUrl(url: String) {
        runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            .onFailure { toast("找不到瀏覽器") }
    }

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

    /** 列出手機上的 App，選一個「只聽它的聲音」 */
    private fun pickApp() {
        toast("讀取 App 清單中…")
        App.bg {
            val pm = packageManager
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != packageName }
                .map { it to runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it) }
                .sortedBy { it.second }
            val items = listOf("" to "全部 App（預設）") + apps
            App.ui { showAppPicker(items) }
        }
    }

    /** 有搜尋欄的 App 清單：打幾個字（中文名稱或英文都可以）就會篩選 */
    private fun showAppPicker(items: List<Pair<String, String>>) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), 0) }
        val search = EditText(this).apply { hint = "搜尋 App（例如 YouTube、Netflix、抖音）"; isSingleLine = true }
        val shown = items.toMutableList()
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.second }.toMutableList())
        val list = android.widget.ListView(this).apply { this.adapter = adapter }
        box.addView(search)
        box.addView(list, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.55f).toInt()))
        val dlg = AlertDialog.Builder(this).setTitle("只聽這個 App 的聲音").setView(box).setNegativeButton("取消", null).show()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                val q = e.toString().trim().lowercase()
                shown.clear()
                shown += if (q.isEmpty()) items else items.filter { it.first.isEmpty() || it.second.lowercase().contains(q) || it.first.lowercase().contains(q) }
                adapter.clear(); adapter.addAll(shown.map { it.second }); adapter.notifyDataSetChanged()
            }
        })
        list.setOnItemClickListener { _, _, i, _ ->
            Prefs.put(Prefs.ONLY_PKG, shown[i].first); dlg.dismiss(); restartHint(); render()
        }
    }

    /** 字幕來源／語言／引擎改了：舊的字幕工作不能直接換模式，先完全停止，下次開就是新設定 */
    private fun restartHint() {
        if (CaptionService.alive) {
            CaptionService.stop(this)
            toast("設定已變更，已停止字幕；再點「字」或「開始上字幕」就會用新設定")
            App.ui(400) { render() }
        }
    }

    // ---------- 畫面 ----------
    private fun render() {
        box.removeAllViews()
        quietView = null; shownState = state()

        card {
            title("① 開始")
            when {
                CaptionService.running -> {
                    txt("● 字幕執行中（${Prefs.langLabel()} → 繁中）", 14f, ok)
                    quietView = txt("", 14f, bad); showQuiet()
                    if (Transcript.enabled()) btn("🔎 查證剛剛講的話") { recentCheck() }
                    if (CaptionService.keep()) btn("暫停字幕", true) { CaptionService.pause(this@MainActivity); App.ui(400) { render() } }
                    btn("完全停止", !CaptionService.keep()) { CaptionService.stop(this@MainActivity); App.ui(400) { render() } }
                }
                CaptionService.alive -> {
                    txt("● 字幕暫停中（授權保留，繼續不用再確認）", 14f, accent)
                    btn("繼續字幕", true) { CaptionService.resume(this@MainActivity); App.ui(400) { render() } }
                    btn("完全停止") { CaptionService.stop(this@MainActivity); App.ui(400) { render() } }
                }
                else -> btn("開始上字幕", true) { startActivity(Intent(this@MainActivity, StartActivity::class.java)) }
            }
            toggle("關字幕時只暫停（保留授權，再開不用按確認，免 Shizuku）", CaptionService.KEEP, true) { render() }
            if (BuildConfig.PLAY) {
                hint("看片時開關字幕：① 下拉通知列，點字幕通知上的「暫停／繼續」；② 把下拉選單的「繁中字幕」圖塊加進快速設定，一鍵開關。\n（懸浮按鈕「字」只有 GitHub 版有）")
            } else {
            toggle("懸浮按鈕「字」：在任何 App 點一下開／關字幕（長按開設定）", BubbleService.KEY, true) { on ->
                if (on) {
                    if (!Overlay.canDraw(this@MainActivity)) toast("請先到 ② 允許「顯示在其他 App 上層」")
                    BubbleService.start(this@MainActivity)
                } else BubbleService.stop(this@MainActivity)
            }
            btn("「字」找不到？重設懸浮按鈕位置") { BubbleService.resetPosition(); toast("已把「字」放回右邊中間") }
            toggle("完全停止字幕時，自動關掉「字」（下次開字幕會自動出現）", BubbleService.AUTO_HIDE, true) { on ->
                if (on && !CaptionService.alive) BubbleService.stop(this@MainActivity)
                else if (!on) BubbleService.start(this@MainActivity)
            }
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
            status("不受電池最佳化限制（避免背景被殺）", Background.batteryOk(this@MainActivity)) { Background.requestBattery(this@MainActivity) }
            btn(Background.vendorLabel()) { Background.openVendor(this@MainActivity) }
            hint(Background.vendorHint())
            if (BuildConfig.PLAY) {
                hint("第一次開字幕時選「整個螢幕 → 開始」（只拿聲音，不錄畫面），之後點「字」只是暫停／繼續，不會再跳確認；只有「完全停止」或重開機後才需要再確認一次。")
                return@card
            }
            txt("── 選用：Shizuku 加強模式 ──", 13f, tSub)
            txt(Shell.statusText(), 13.5f, if (Shell.ready()) ok else tSub)
            btn(if (Shell.ready()) "Shizuku 一鍵授權（免每次確認視窗）" else "連接 Shizuku（選用加強模式）") {
                if (!Shell.running()) { toast("請先開啟 Shizuku App 並啟動服務"); return@btn }
                Shell.request { g ->
                    if (!g) { App.ui { toast("Shizuku 未授權") }; return@request }
                    App.bg { val r = ShizukuBoost.grantAll(); App.ui { toast(r); render() } }
                }
            }
            hint("不用 Shizuku 也能完整使用：第一次開字幕時選「整個螢幕 → 開始」（只拿聲音，不錄畫面），之後點「字」只是暫停／繼續，不會再跳確認；只有「完全停止」或重開機後才需要再確認一次。\n有 Shizuku 的話連第一次的確認都省掉。")
        }

        card {
            title("③ 字幕來源、語言與引擎")
            txt("字幕來源", 13.5f, tSub)
            radios(listOf(
                "audio" to "聽聲音（影片沒有字幕時用）",
                "screen" to "讀畫面字幕（影片本身有字幕時用，最準）"
            ), Prefs.SOURCE, "audio") { restartHint(); render() }
            if (Prefs.source == "screen") {
                hint("讀取影片上原本的字幕（例如 YouTube 的 CC 字幕、遊戲對話字幕），在手機上辨識文字後翻成繁中。講話很快、聽聲音辨識不準時特別好用。\n不需要 Shizuku、不需要無障礙。第一次開會自動下載文字辨識模型（約 15～30MB）。")
                toggle("自動找字幕位置（推薦）", Region.AUTO, true) { restartHint() }
                btn("手動框選字幕範圍（按下後 5 秒內切到影片畫面）") {
                    if (!Overlay.canDraw(this@MainActivity)) { toast("請先到 ② 允許「顯示在其他 App 上層」"); return@btn }
                    toast("5 秒後會出現框選畫面，請先切到影片並開好字幕")
                    App.ui(5000) { RegionPicker.show(applicationContext) }
                }
                hint("自動：開始後會找畫面上「一直在換、左右置中」的字當作字幕，找到後只讀那一帶（約 1～3 句後鎖定）。\n自動找不準時再手動框；框過的方向會用手動範圍，框選畫面按「改回自動」可恢復。字幕執行中也可以從通知按「框選字幕範圍」，通知裡也會顯示目前讀到什麼。\n記得把本 App 的字幕拖到不會蓋住原字幕的地方。")
                if (Region.manual(false) || Region.manual(true)) btn("清除手動範圍，改回自動找") { Region.reset(); toast("已改回自動找字幕位置"); render() }
            }

            txt("影片原文：${Prefs.langLabel()}", 13.5f, tSub)
            btn("選擇影片語言（${Prefs.langs.size - 2} 種語言＋自動偵測）") {
                val keys = Prefs.langs.keys.toList()
                AlertDialog.Builder(this@MainActivity).setTitle("影片原文")
                    .setSingleChoiceItems(Prefs.langs.values.toTypedArray(), keys.indexOf(Prefs.lang)) { d, i ->
                        Prefs.put(Prefs.LANG, keys[i]); d.dismiss(); restartHint(); render()
                    }.show()
            }
            hint(when {
                Prefs.source == "screen" -> "讀畫面支援：中、英、日、韓、俄、阿拉伯、印地、泰文，以及法、德、西、越、印尼等拉丁字母語言（PaddleOCR 辨識模型，手機上執行）。"
                Prefs.engine == "gemini" -> "Gemini 可辨識幾乎所有語言。"
                Prefs.lang in Prefs.senseLangs -> "中英日韓粵用 SenseVoice（快、可邊講邊出字）；其他語言會自動改用多語言模型。"
                else -> "這個語言會用 Whisper 多語言模型（約 99 種語言），比較慢，講完一句才出字。"
            })

            if (Prefs.source == "audio") {
                val only = Prefs.str(Prefs.ONLY_PKG)
                val onlyName = if (only.isEmpty()) "全部 App" else runCatching {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(only, 0)).toString()
                }.getOrDefault(only)
                txt("要聽哪個 App 的聲音：$onlyName", 13.5f, tSub)
                btn("選擇只聽某個 App（例如邊聽音樂邊看影集，只翻其中一個）") { pickApp() }
                txt("引擎", 13.5f, tSub)
                radios(listOf(
                    "offline" to "免費離線（手機上辨識＋翻譯，不限次數）",
                    "gemini" to "Gemini 高品質（翻譯較自然，耗 API 額度）"
                ), Prefs.ENGINE, "offline") { restartHint(); render() }
                if (Prefs.engine == "offline") {
                    val pack: ModelPack = if (Prefs.needWhisper) WhisperModel else ModelManager
                    val label = if (Prefs.needWhisper) "多語言模型（約 375MB）" else "辨識模型（約 240MB）"
                    val pt = txt(pack.progressText(), 13.5f, if (pack.ready()) ok else tMain)
                    fun tick() {
                        pt.text = pack.progressText()
                        if (pack.downloading) App.ui(500) { if (pt.isAttachedToWindow) tick() }
                    }
                    if (!pack.ready()) {
                        btn(if (pack.downloading) "下載中…" else "下載$label") {
                            pack.start { okk -> toast(if (okk) "模型下載完成，可以開始上字幕了" else "下載失敗，請檢查網路後再按一次（會接續下載）"); render() }
                            tick()
                        }
                        if (pack.downloading) tick()
                    } else btn("刪除這個模型（釋放空間）") {
                        AlertDialog.Builder(this@MainActivity).setMessage("刪除後要用需重新下載$label，確定？")
                            .setPositiveButton("刪除") { _, _ -> pack.delete(); render() }.setNegativeButton("取消", null).show()
                    }
                    hint(if (Prefs.needWhisper) "Whisper 開源多語言模型，在手機上辨識、不限次數。翻譯用手機上的翻譯，各語言第一次會自動下載約 30MB。"
                         else "用 SenseVoice 開源模型在手機上辨識（中／英／日／韓／粵，會自動判斷語言），不需 Google 語音服務、不限次數。翻譯用手機上的翻譯，各語言第一次會自動下載約 30MB。")
                } else {
                    input("Gemini API Key（到 aistudio.google.com 免費申請）", Prefs.KEY, "", true)
                    input("模型名稱", Prefs.MODEL, Prefs.DEFAULT_MODEL)
                    toggle("省額度模式（每段較長、請求次數減半）", Prefs.SAVER, false)
                    hint("免費額度每天有上限，連續看長片很容易用完（會顯示 429）。用完時字幕會提示，可切回免費離線模式。")
                }
            }

            // Gemini 輔助翻譯：免費離線辨識／讀畫面都能加
            if (Prefs.source == "screen" || Prefs.engine == "offline") {
                txt("翻譯", 13.5f, tSub)
                toggle("Gemini 輔助翻譯（翻得比較通順自然）", GeminiTr.KEY, false) { render() }
                if (Prefs.bool(GeminiTr.KEY)) {
                    input("Gemini API Key（到 aistudio.google.com 免費申請）", Prefs.KEY, "", true)
                    input("模型名稱", Prefs.MODEL, Prefs.DEFAULT_MODEL)
                    hint("辨識照樣在手機上做（免費、即時），只把辨識好的「一句文字」送給 Gemini 翻譯，不送聲音，額度比 Gemini 聽寫模式省很多。講到一半的字幕先用手機翻譯，整句講完再換成 Gemini 的版本。額度用完或沒網路時會自動改回手機翻譯。")
                } else hint("手機上的翻譯是逐句直翻，直播、口語多的影片可能生硬；想要更自然可以打開 Gemini 輔助翻譯。")
            }
            hint("想更準的小技巧：① 知道影片是什麼語言就直接選，不要用自動偵測；② 影片有 CC 字幕時改用「讀畫面字幕」；③ 打開 Gemini 輔助翻譯。")
        }

        card {
            title("④ 字幕樣式")
            radios(listOf("1" to "中文＋原文雙語同步（原文在上，中文在下）", "0" to "只顯示中文"), "bilingual_s",
                if (Prefs.bool(Prefs.BILINGUAL, true)) "1" else "0") { Prefs.put(Prefs.BILINGUAL, it == "1"); preview() }
            txt("字幕更新方式", 13.5f, tSub)
            radios(listOf(
                "smooth" to "平穩（推薦）：約 1.5 秒更新一次，字幕框不縮放",
                "fast" to "最快：每 0.6 秒更新，跳動較多",
                "stable" to "講完一句才顯示：最不晃眼，但較慢"
            ), Prefs.LIVE, "smooth")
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
            title("⑤ 字幕紀錄")
            toggle("自動記錄字幕（原文＋繁中，可匯出 TXT／SRT）", Transcript.KEY, true) { render() }
            val list = Transcript.sessions()
            if (list.isEmpty()) hint("還沒有紀錄。開字幕看影片後，這裡會出現每一次的字幕紀錄（保留最近 30 筆）。")
            if (list.isNotEmpty()) btn("🔍 搜尋所有字幕紀錄") { searchDialog() }
            list.take(8).forEach { f ->
                btn((if (Summary.cached(f) != null) "✨ " else "📄 ") + Transcript.label(f)) { exportDialog(f) }
            }
            if (list.isNotEmpty()) hint("點一筆紀錄可看全文、匯出，或用 Gemini 整理成重點摘要（只送文字、不送聲音，一筆用 1 次額度，整理過的會存起來不重複花額度）。時間從「開始字幕」那一刻起算，SRT 搭配原影片時可能需要在播放器微調時間。")
        }

        card {
            // Google Play 版不能放 App 外的贊助連結（Play 付款政策），只留回報管道
            if (BuildConfig.PLAY) {
                title("回報問題")
                hint("本 App 永久免費、不鎖功能。大部分改進來自網友回報，歡迎告訴我哪裡有問題。")
            } else {
                title("☕ 支持開發・回報問題")
                hint("本 App 永久免費、不鎖功能。大部分改進來自網友回報；覺得好用的話，歡迎請開發者喝杯咖啡，讓工具繼續更新。")
                btn("☕ 支持開發（贊助）", primary = true) { openUrl("https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=subtitle") }
            }
            btn("🚩 回報不當或錯誤的 AI 字幕") { Report.show(this@MainActivity) }
            btn("🛟 黑盒子（被系統關掉的紀錄）") { tw.local.blackbox.BlackBox.open(this@MainActivity) }
            btn("🐞 回報 bug") { openUrl("https://github.com/steve19860004/live-subtitle/issues/new?template=bug.yml") }
            btn("💡 提功能建議") { openUrl("https://github.com/steve19860004/live-subtitle/issues/new?template=feature.yml") }
        }

        card {
            title("說明")
            hint("• 原理：用 Android 的「播放聲音擷取」拿到影片聲音 → 辨識 → 翻成台灣繁中 → 懸浮字幕。全程免 Root。\n" +
                "• 讀畫面字幕：讀影片上原本的字幕文字再翻譯，適合 YouTube CC 字幕、遊戲字幕。\n" +
                "• Netflix、Disney+ 等有版權保護的 App 會禁止擷取聲音，這些 App 無法上字幕。YouTube、瀏覽器、FB、IG 等一般都可以。\n" +
                "• 執行中狀態列會出現投放／錄製圖示，這是系統規定，屬正常現象。\n" +
                "• vivo／iQOO：到「設定 → 電池 → 後台耗電管理」把本 App 設為允許；小米：設定 → 應用設定 → 本 App → 省電策略 → 無限制。")
            txt("版本 ${packageManager.getPackageInfo(packageName, 0).versionName}｜GPLv3 開源｜簡繁字典來自 OpenCC", 11.5f, tSub)
        }
    }

    private fun exportDialog(f: java.io.File) {
        val hasSum = Summary.cached(f) != null
        val opts = arrayOf(
            if (hasSum) "✨ 看 AI 重點摘要" else "✨ AI 重點摘要（Gemini，用 1 次額度）",
            "👀 看全文", "🔎 查證其中一句（用 Google 搜尋）",
            "存成 TXT（閱讀用）", "存成 SRT 雙語字幕檔", "存成 SRT 只有中文", "分享 TXT（LINE／雲端…）", "分享 SRT 雙語", "刪除這筆紀錄")
        AlertDialog.Builder(this).setTitle(Transcript.label(f)).setItems(opts) { _, i ->
            runCatching {
                when (i) {
                    0 -> Summary.cached(f)?.let { showSummary(f, it) } ?: runSummary(f)
                    1 -> showText(Transcript.label(f), Transcript.toTxt(f))
                    2 -> checkDialog("點一句來查證", f, Transcript.lines(f))
                    3 -> toast("已存到：" + Transcript.saveToDownloads(this, f, "txt", Transcript.toTxt(f)))
                    4 -> toast("已存到：" + Transcript.saveToDownloads(this, f, "srt", Transcript.toSrt(f, true)))
                    5 -> toast("已存到：" + Transcript.saveToDownloads(this, f, "srt", Transcript.toSrt(f, false)))
                    6 -> Transcript.share(this, f, "txt", Transcript.toTxt(f))
                    7 -> Transcript.share(this, f, "srt", Transcript.toSrt(f, true))
                    8 -> AlertDialog.Builder(this).setMessage("確定刪除這筆字幕紀錄？").setNegativeButton("取消", null)
                        .setPositiveButton("刪除") { _, _ -> f.delete(); Summary.cacheFile(f).delete(); render() }.show()
                }
            }.onFailure { toast("失敗：${it.message}") }
        }.show()
    }

    // ---------- 搜尋紀錄、查證 ----------
    private fun lineText(l: Transcript.Line) = l.zh.ifBlank { l.orig }

    /** 正在看的影片：列出剛剛講的幾句，新的在上面 */
    private fun recentCheck() {
        val f = Transcript.sessions().firstOrNull()
        if (f == null) { toast(if (Transcript.enabled()) "還沒有字幕，等影片講幾句再按" else "要先到 ⑤ 打開「自動記錄字幕」"); return }
        checkDialog("剛剛講的話，點一句來查證", f, Transcript.lines(f).takeLast(15).reversed())
    }

    private fun checkDialog(title: String, f: java.io.File, lines: List<Transcript.Line>) {
        val list = android.widget.ListView(this)
        list.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, lines.map { "[${Transcript.time(it)}] ${lineText(it)}" })
        list.setOnItemClickListener { _, _, i, _ -> lineMenu(f, lines[i]) }
        AlertDialog.Builder(this).setTitle(title).setView(list).setPositiveButton("關閉", null).show()
    }

    private fun lineMenu(f: java.io.File, l: Transcript.Line) {
        val body = lineText(l) + if (l.orig.isNotBlank() && l.zh.isNotBlank()) "\n\n${l.orig}" else ""
        AlertDialog.Builder(this).setTitle("${Transcript.date(f)}　${Transcript.time(l)}").setMessage(body)
            .setPositiveButton("🔎 用 Google 查證") { _, _ -> openUrl(Check.url(lineText(l))) }
            .setNegativeButton("看前後文") { _, _ -> showAround(f, l) }
            .setNeutralButton("複製") { _, _ -> copy(body) }.show()
    }

    private fun showAround(f: java.io.File, l: Transcript.Line) {
        val all = Transcript.lines(f)
        val at = all.indexOfFirst { it.st == l.st }.coerceAtLeast(0)
        val part = all.subList((at - 4).coerceAtLeast(0), (at + 16).coerceAtMost(all.size))
        showText("${Transcript.date(f)} 前後文", part.joinToString("\n\n") { (if (it.st == l.st) "▶ " else "") + "[${Transcript.time(it)}] ${lineText(it)}" })
    }

    private var searchNo = 0
    private fun searchDialog() {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val input = EditText(this).apply { hint = "打關鍵字（中文或原文，空白分開可打多個）"; isSingleLine = true; textSize = 15f }
        val info = TextView(this).apply { textSize = 12.5f; setTextColor(tSub); text = "會找最近 30 筆紀錄的每一句" }
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        val list = android.widget.ListView(this).apply { this.adapter = adapter }
        wrap.addView(input); wrap.addView(info)
        wrap.addView(list, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.5f).toInt()))
        AlertDialog.Builder(this).setTitle("🔍 搜尋字幕紀錄").setView(wrap).setPositiveButton("關閉", null).show()
        var hits: List<Transcript.Hit> = emptyList()
        list.setOnItemClickListener { _, _, i, _ -> hits.getOrNull(i)?.let { lineMenu(it.file, it.line) } }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                val q = e.toString(); val no = ++searchNo
                App.ui(250) {
                    if (no != searchNo) return@ui      // 還在打字，等打完再找
                    App.bg {
                        val r = Transcript.search(q)
                        App.ui {
                            if (no != searchNo) return@ui
                            hits = r
                            adapter.clear()
                            // 用原文搜到的，把原文也列出來，才知道為什麼找到這句
                            val ws = Search.words(q)
                            adapter.addAll(r.map { h ->
                                val t = lineText(h.line)
                                "${Transcript.date(h.file)}　${Transcript.time(h.line)}\n$t" +
                                    if (h.line.orig.isNotBlank() && !Search.hit(ws, "", t)) "\n${h.line.orig}" else ""
                            })
                            info.text = when { ws.isEmpty() -> "會找最近 30 筆紀錄的每一句"; r.isEmpty() -> "找不到「${q.trim()}」"
                                r.size >= 200 -> "先列最新的 200 句，多打幾個字可以縮小範圍"; else -> "找到 ${r.size} 句，點一句可看前後文或查證" }
                        }
                    }
                }
            }
        })
        input.requestFocus()
    }

    /** 可捲動、可選取複製的文字視窗 */
    private fun textView(body: String) = ScrollView(this).apply {
        addView(TextView(this@MainActivity).apply {
            text = body; textSize = 15f; setTextColor(tMain); setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12)); setLineSpacing(0f, 1.15f)
        })
    }

    private fun showText(title: String, body: String) {
        AlertDialog.Builder(this).setTitle(title).setView(textView(body))
            .setPositiveButton("關閉", null)
            .setNeutralButton("複製") { _, _ -> copy(body) }.show()
    }

    private fun copy(s: String) {
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("字幕摘要", s))
        toast("已複製")
    }

    private fun showSummary(f: java.io.File, sum: String) {
        val share = "【${Transcript.label(f)} 重點摘要】\n$sum"
        AlertDialog.Builder(this).setTitle("✨ AI 重點摘要").setView(textView(sum))
            .setPositiveButton("分享") { _, _ ->
                runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share), "分享摘要")) }
                    .onFailure { toast("找不到可以分享的 App") }
            }
            .setNegativeButton("複製") { _, _ -> copy(share) }
            .setNeutralButton("重新摘要") { _, _ -> runSummary(f) }.show()
    }

    private fun runSummary(f: java.io.File) {
        if (Prefs.str(Prefs.KEY).isBlank()) { askKey { runSummary(f) }; return }
        val msg = TextView(this).apply { text = "思考中…"; textSize = 15f; setTextColor(tMain); setPadding(dp(24), dp(18), dp(24), dp(18)) }
        var done = false
        val dlg = AlertDialog.Builder(this).setTitle("✨ AI 重點摘要").setView(msg).setCancelable(false)
            .setNegativeButton("取消") { _, _ -> done = true }.show()
        val t0 = System.currentTimeMillis()
        fun tick() { if (!done) { msg.text = "思考中…（已等 ${(System.currentTimeMillis() - t0) / 1000} 秒）"; App.ui(1000) { tick() } } }
        tick()
        App.bg {
            val r = runCatching { Summary.summarize(f) }
            App.ui {
                if (done) return@ui
                done = true
                runCatching { dlg.dismiss() }
                if (isFinishing) return@ui
                r.onSuccess { showSummary(f, it); render() }
                    .onFailure { e ->
                        val m = e.message ?: "未知錯誤"
                        if (m.contains("Key")) askKey(m) { runSummary(f) } else toast(m)
                    }
            }
        }
    }

    private fun askKey(reason: String = "AI 重點摘要需要 Gemini API Key（到 aistudio.google.com 免費申請），只存在這支手機裡。", then: () -> Unit) {
        val et = EditText(this).apply {
            hint = "貼上 Gemini API Key"; setText(Prefs.str(Prefs.KEY)); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val wrap = LinearLayout(this).apply { setPadding(dp(20), dp(4), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle("Gemini API Key").setMessage(reason).setView(wrap)
            .setNegativeButton("取消", null)
            .setPositiveButton("確定") { _, _ ->
                val k = et.text.toString().trim()
                if (k.isEmpty()) toast("沒有填 Key") else { Prefs.put(Prefs.KEY, k); then() }
            }.show()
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

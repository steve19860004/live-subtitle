package tw.local.subtitle

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** 不用 Shizuku 的背景保活：電池最佳化白名單＋各廠牌背景設定頁 */
object Background {
    fun brand(): String = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
    val isVivo get() = brand().let { "vivo" in it || "iqoo" in it }
    val isXiaomi get() = brand().let { "xiaomi" in it || "redmi" in it || "poco" in it }

    fun batteryOk(ctx: Context) =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    @SuppressLint("BatteryLife")
    fun requestBattery(ctx: Context) {
        // Play 版不能用「直接請求加入白名單」（Google 政策限制），改開系統的電池最佳化清單讓使用者自己設定
        if (BuildConfig.PLAY) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { openVendor(ctx) }
            return
        }
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
    }

    fun vendorLabel() = when {
        isVivo -> "開啟 vivo／iQOO 背景耗電設定"
        isXiaomi -> "開啟小米省電策略設定"
        else -> "開啟本 App 的系統設定"
    }

    fun vendorHint() = when {
        isVivo -> "在「後台耗電管理」把「即時繁中字幕」設為「允許後台高耗電」。"
        isXiaomi -> "把「省電策略」改成「無限制」，並開啟「自啟動」。"
        else -> "到「電池」把本 App 設為「不受限制」。"
    }

    /** 依廠牌嘗試開對應設定頁，失敗就退回 App 資訊頁 */
    fun openVendor(ctx: Context) {
        val p = ctx.packageName
        val tries = mutableListOf<Intent>()
        if (isVivo) {
            tries += Intent().setComponent(ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"))
            tries += Intent().setComponent(ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"))
            tries += Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))
        }
        if (isXiaomi) {
            tries += Intent().setComponent(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                .putExtra("package_name", p).putExtra("package_label", ctx.getString(R.string.app_name))
            tries += Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        }
        tries += Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$p"))
        for (i in tries) {
            if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }
}

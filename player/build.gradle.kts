// 測試用：播一段合成語音給字幕 App 擷取，只在 dev 分支，不進正式版
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "tw.local.player"; compileSdk = 36
    defaultConfig { applicationId = "tw.local.player"; minSdk = 29; targetSdk = 36; versionCode = 1; versionName = "1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

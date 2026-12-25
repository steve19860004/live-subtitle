plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "tw.local.subtitle"
    compileSdk = 36
    defaultConfig {
        applicationId = "tw.local.subtitle"
        minSdk = 29
        targetSdk = 36   // Google Play：2026-08-31 起新 App／更新都要 Android 16（API 36）
        versionCode = 27
        versionName = "1.13.0"
        ndk { abiFilters += listOfNotNull("arm64-v8a", System.getenv("EXTRA_ABI")) }
    }
    buildFeatures { buildConfig = true }
    // 兩個版本：github＝完整功能（含 Shizuku 加強模式），放 GitHub Releases；
    //          play＝符合 Google Play 政策（拿掉 Shizuku、直接請求電池白名單），編成 AAB 上架
    flavorDimensions += "store"
    productFlavors {
        create("github") { dimension = "store"; buildConfigField("boolean", "PLAY", "false") }
        create("play") { dimension = "store"; buildConfigField("boolean", "PLAY", "true") }
    }
    signingConfigs {
        create("release") {
            val kf = System.getenv("SIGNING_KEYSTORE_FILE")
            if (kf != null && file(kf).exists()) {
                storeFile = file(kf)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("SIGNING_KEYSTORE_FILE") != null)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
    androidResources { noCompress += listOf("txt", "onnx") }
}
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    // 讀畫面文字辨識（PP-OCRv5，和電腦版同一組模型）
    implementation(project(":ocr"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:${rootProject.extra["ortVersion"]}")
    implementation("androidx.core:core:1.13.1")
}

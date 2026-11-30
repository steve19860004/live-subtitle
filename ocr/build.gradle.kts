plugins { id("org.jetbrains.kotlin.jvm") }

// 純 Kotlin 的 PP-OCRv5 文字辨識核心：手機版用 onnxruntime-android，電腦上的單元測試用 onnxruntime（JVM）
val ortVersion: String by rootProject.extra

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { jvmToolchain(17) }

dependencies {
    compileOnly("com.microsoft.onnxruntime:onnxruntime:$ortVersion")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$ortVersion")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    testLogging { showStandardStreams = true; events("passed", "failed") }
    systemProperty("ocr.models", rootProject.file("ocr-models").absolutePath)
    systemProperty("ocr.frames", rootProject.file("ocr-frames").absolutePath)
}

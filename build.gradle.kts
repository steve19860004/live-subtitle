plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.0" apply false
}
// 和 sherpa-onnx 2.0.3 內建的 libonnxruntime.so 同版（1.28.2），兩者共用同一個 .so
extra["ortVersion"] = "1.28.2"

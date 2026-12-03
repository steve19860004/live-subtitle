plugins {
    id("com.android.application") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.0" apply false
}
// 讀畫面文字辨識用的 onnxruntime（sherpa-onnx 改用靜態連結版，不會互相衝突）
extra["ortVersion"] = "1.28.0"

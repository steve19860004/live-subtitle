# 即時繁中字幕（免 Root）

任何 App 播影片時，自動在畫面上加上**台灣繁體中文字幕**。

- 擷取「正在播放的影片聲音」（Android 播放聲音擷取 API，不錄麥克風、不錄畫面）
- 兩種引擎：
  - **免費離線**：[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) ＋ SenseVoice 手機上辨識（中/英/日/韓/粵，自動判斷語言）＋ ML Kit 裝置上翻譯 ＋ OpenCC 簡轉台灣繁體，不限次數
  - **Gemini 高品質**：自填 API Key，一次完成聽寫＋翻譯，翻譯較自然
- 支援英文／日文／韓文／中文影片，或自動偵測語言
- 字幕規則：一次只顯示一句、中文一定一行（太長在標點處自動切段輪播）、中英（原文）雙語同步
- 三種字型（黑體／明體／粗黑體）、描邊字＋可調半透明底、可拖曳位置、可鎖定點擊穿透
- 快速設定圖塊「繁中字幕」一鍵開關
- **Shizuku 加強模式（選用）**：一鍵授權後，開字幕不再跳「開始錄製或投放」確認視窗，並自動加入電池白名單

## 限制

Netflix、Disney+ 等有版權保護的 App 會禁止擷取聲音，無法上字幕。

## 編譯

推到 `main` 後 GitHub Actions 自動編譯，APK 在 **Releases**。

## 授權

GPLv3（見 `LICENSE`）。簡繁轉換字典來自 [OpenCC](https://github.com/BYVoid/OpenCC)（Apache 2.0）。© 2026 steve19860004。

## ☕ 支持開發・回報問題

本工具永久免費、不鎖功能，大部分改進來自網友回報。

- 覺得好用：[請開發者喝杯咖啡](https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=subtitle)
- 遇到問題或想要新功能：[回報 bug／提建議](https://github.com/steve19860004/live-subtitle/issues/new/choose)（請附上機型、系統版本與操作步驟）

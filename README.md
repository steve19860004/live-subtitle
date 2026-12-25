# 即時繁中字幕（免 Root）

任何 App 播影片時，自動在畫面上加上**台灣繁體中文字幕**。

- 擷取「正在播放的影片聲音」（Android 播放聲音擷取 API，不錄麥克風、不錄畫面）
- 兩種引擎：
  - **免費離線**：[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) ＋ SenseVoice 手機上辨識（中/英/日/韓/粵，自動判斷語言）＋ ML Kit 裝置上翻譯 ＋ OpenCC 簡轉台灣繁體，不限次數
  - **Gemini 高品質**：自填 API Key，一次完成聽寫＋翻譯，翻譯較自然
- 支援英文／日文／韓文／中文影片，或自動偵測語言
- 字幕規則：一次只顯示一句、中文一定一行（太長在標點處自動切段輪播）、中英（原文）雙語同步
- 三種字型（黑體／明體／粗黑體）、描邊字＋可調半透明底、可拖曳位置、可鎖定點擊穿透
- **字幕紀錄**：自動記下每一句（原文＋繁中），可看全文、匯出 TXT／SRT（雙語或只有中文）、分享到 LINE；可選「✨ AI 重點摘要」，用自己的 Gemini Key 把整段整理成一句主旨＋重點（只送文字、不送聲音，整理過的會存起來不重複花額度）
- **搜尋紀錄**：打關鍵字找出哪部影片、幾分幾秒講過（中文或原文都可以，可打多個）
- **🔎 查證**：把影片剛講的那句話直接丟到 Google 查（通知、主畫面、紀錄都有按鈕；按了才會送出那一句）
- **少跳動**：停頓造成的碎句先湊成一句再翻、落單的碎字不翻；英文大數字（million／billion）翻完會核對，差十倍自動改正
- 沒收到聲音時會說明可能原因（影片暫停、只聽特定 App、該 App 禁止擷取）
- 快速設定圖塊「繁中字幕」一鍵開關
- **Shizuku 加強模式（選用）**：一鍵授權後，開字幕不再跳「開始錄製或投放」確認視窗，並自動加入電池白名單

## 限制

Netflix、Disney+ 等有版權保護的 App 會禁止擷取聲音，無法上字幕。

## 編譯

推到 `main` 後 GitHub Actions 自動編譯，APK 在 **Releases**。

## 授權

本 App 原始碼為 GPLv3（見 `LICENSE`），© 2026 steve19860004。

使用的第三方元件與模型（模型都在第一次使用時才下載，不包含在 APK 裡）：

| 元件／模型 | 用途 | 授權 |
|---|---|---|
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（k2-fsa） | 手機上語音辨識引擎、VAD 切句 | Apache 2.0 |
| [SenseVoice Small](https://github.com/FunAudioLLM/SenseVoice)（阿里巴巴 FunAudioLLM，sherpa-onnx 轉檔版） | 中／英／日／韓／粵辨識 | [FunASR 模型授權](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE) |
| [Silero VAD](https://github.com/snakers4/silero-vad) | 偵測有人講話、切句 | MIT |
| [Whisper small](https://github.com/openai/whisper)（OpenAI，sherpa-onnx 轉檔版） | 其他語言辨識 | MIT |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | 執行讀畫面文字辨識模型 | MIT |
| [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) PP-OCRv5／v6（[RapidOCR](https://github.com/RapidAI/RapidOCR) 轉檔版） | 讀畫面字幕 | Apache 2.0 |
| [OpenCC](https://github.com/BYVoid/OpenCC) | 簡體轉台灣繁體字典 | Apache 2.0 |
| Google ML Kit（翻譯、語言判斷） | 手機上翻譯 | [ML Kit 服務條款](https://developers.google.com/ml-kit/terms) |
| Gemini API（選用） | 輔助翻譯，使用者自備金鑰 | [Gemini API 條款](https://ai.google.dev/gemini-api/terms) |


## ☕ 支持開發・回報問題

本工具永久免費、不鎖功能，大部分改進來自網友回報。

- 覺得好用：[請開發者喝杯咖啡](https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=subtitle)
- 遇到問題或想要新功能：[回報 bug／提建議](https://github.com/steve19860004/live-subtitle/issues/new/choose)（請附上機型、系統版本與操作步驟）

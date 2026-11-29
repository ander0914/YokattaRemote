# YokattaRemote v1.6.0（好咖機藍牙萬能遙控器）

- **版本**：v1.6.0（versionCode 7）
- **控制端**：Android 15（POCO X8 Pro Max）
- **受控端**：IDEAVISION Yokatta 好咖機（Android 14，藍牙名稱 S10）

## v1.6.0 更新項目
1. **自動重連機制**：
   - 連線成功後自動將好咖機藍牙 MAC 位址與名稱寫入 `SharedPreferences`（`DevicePrefs.kt`）。
   - 開啟 App（`onStart`）或藍牙 HID 服務就緒（`onServiceReady`）時，若目前未連線且非使用者手動斷線，自動發起連線。
   - 連線失敗時自動以 **2 秒間隔重試 2 次**，狀態列即時顯示「自動重連中...」。
2. **保留既有功能**：
   - `HidDescriptor.kt` 完整保留 Keyboard (ID 1) + Consumer Control (ID 2) + Mouse (ID 3) 結構，**免重新配對**。
   - `HidForegroundService.kt` 前景服務維持連線不斷線。
   - 深色夜間 UI、Android 15 WindowInsets、固定 dp 自動縮放、觸控板／方向鍵盤切換與 OK 模式膠囊。

## GitHub Actions 雲端打包
將本專案內容推送至 `ander0914/YokattaRemote` 的 `main` 分支後，進入 GitHub 頁面的 **Actions** 分頁，等待建置完成即可於 Artifacts 下載 `YokattaRemote-v1.6.0-APK`。

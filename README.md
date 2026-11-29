# YokattaRemote v1.6.0（好咖機藍牙萬能遙控器）

- 版本：v1.6.0（versionCode 7）
- 基礎版本：完整承襲 v1.5.0（v6）全部 UI、前景服務與 HID Descriptor（免重新配對）

## v1.6.0 新增功能
1. 連線成功後自動將好咖機藍牙 MAC 位址與名稱存入 SharedPreferences。
2. 開啟 App（`onStart`）或藍牙 HID 服務就緒（`onServiceReady`）時，若未連線且有已記憶裝置，自動發起 `hidManager.connect()`。
3. 連線失敗時自動延遲 2 秒重試（最多重試 2 次），狀態列顯示「自動重連中...」。
4. 完整保留右上角手動切換／中斷連線功能。

# RecorderPixelSpoof v2.0.0

1. 完整伪装 Pixel 5 (redfin, 骁龙平台 Android 14)：`Build`（含 SKU/SOC）+ 全分区 `SystemProperties` + `hasSystemFeature` + `getSystemAvailableFeatures` + Play 商店安装来源伪装。
2. 内置崩溃诊断落盘：任何未捕获异常自动写入 `/data/data/com.google.android.apps.recorder/files/last_crash.txt`。
3. 内置自动录音同步：启动、返回前台与 `FileObserver` 实时监听 `/storage/emulated/0/Recordings/Record/`，自动增量导入所有既有与新增录音并去重。

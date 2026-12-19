# RecorderPixelSpoof v2.1.0

新增音频采集兼容层（`AudioCompatHook`），修复非 Pixel 机型（如 OriginOS 4）录音波形无波动/无声问题：
- 强制将 `AudioRecord` / `AudioRecord.Builder` / `MediaRecorder` 的音源重定向为标准 `MIC (1)`；
- 解除 Pixel 专属内置麦克风定向绑定与波束成形调用（保留蓝牙/USB 外接麦克风）；
- 自动输出轻量诊断日志到 `/data/data/com.google.android.apps.recorder/files/audio_compat.log`（含前 3 帧 PCM 峰值振幅）；
- 支持零重编译单声道开关：新建 `/data/data/com.google.android.apps.recorder/files/force_mono` 即可启用单声道降级。

同时完整保留 v2.0.1 的 Pixel 5 全量伪装、崩溃转储与 `/storage/emulated/0/Recordings/Record/` 自动增量同步。

# VivoCameraHybrid v1.1.3

在 v1.1.2 内置 PD2419 机配置注入和 4K 动态照片的基础上，加入有大小上限的诊断日志，方便在他人手机上出现“装上了但打不开/没有 4K/拍照崩溃”时定位问题。

## 新增

- 初始化日志：记录模块版本、Android 版本、真实设备型号、原始 `ro.product.model.bbk`、注入后的 `PD2419` 配置以及日志文件路径
- 错误与降级提醒：
  - 非 `V2415A` 机型明确记录 `W [model] skip: ...`
  - 属性 hook 或能力 hook 失败记录 `E [hookSetup]` / `E [propertyHook]`，附异常类型、消息、原因链和最多 4 个堆栈帧
  - 4K 配置注入、录像尺寸、EIS 覆盖失败记录对应作用域的 `E [...] hook error`
- 同时输出到 Logcat（TAG：`CameraHybrid`）和相机应用私有目录：
  - `/data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log`
  - `/data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log.1`

## 日志边界

- 单文件上限 128 KiB，追加写；超出后轮转为 `hybrid.log.1`，只保留 1 个备份，总占用约不超过 256 KiB
- 单行最多 512 字符，自动把换行/制表符压成空格，异常堆栈摘要最多保留 4 帧
- 每个相机进程最多 96 条信息日志 + 96 条警告/错误日志；高频 hook 路径另有计数限流
- 写入失败只落到 `Log.e`，不会影响相机；不记录相册路径、照片内容或账号信息

## 查看方式

```powershell
adb logcat -d -s CameraHybrid:*
adb shell "su -c 'cat /data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log'"
adb shell "su -c 'cat /data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log.1'"
```

详细判断表和注意事项见仓库 README 的「诊断日志」一节。

## 兼容环境

- 适用环境沿用前版：vivo V2415A、Android 17、相机 `com.android.camera` 16.3.3.4（versionCode 160303004）
- 已在 V2415A 上以真实 `ro.product.model.bbk=PD2415`（原厂默认）实机验证：模块自行注入 `PD2419`，日志文件成功写入 `hybrid.log`，4K 动态照片输出 `3840 × 2160` H.264 MP4（约 2.92 秒，含音频与 `meta` 轨道），相机进程保持运行
- 实机验证时日志确有 `init module=1.1.3`、`originalProfile=PD2415 -> injectedProfile=PD2419`、`getLivePhotoConfig: injected 4K live config`、`getLivePhotoRecordSizeV1(photo,state=2) -> 3840x2160`、`EIS override` 等关键行

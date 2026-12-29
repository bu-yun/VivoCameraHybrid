# VivoCameraHybrid

一个基于 LSPosed 的 vivo 相机增强模块：在 **vivo V2415A** 上解锁 **4K 动态照片**（4K Live Photo），并由模块自身在相机进程内注入 **PD2419 机型配置**，不需要额外刷入或保留 KernelSU/resetprop 属性模块。

> 本项目是非官方社区项目，与 vivo 无关。仓库只包含独立编写的 hook 代码、编译用接口 stub 和构建脚本，不包含 vivo 相机 APK、反编译源码或任何厂商私有文件。

## 功能特性

- **内置机型配置注入**：仅在 `com.android.camera` 进程中把 Java 侧读取的 `ro.product.model.bbk` 覆盖为 `PD2419`，不需要修改系统的真实属性，也不需要另外安装属性模块
- 加载 PD2419 机型能力，包括录像 **4K 120fps** 选项等原本依赖该配置的功能
- 在拍照模式的「动态照片」设置中显示并允许选择 **4K**（以及模块注入的 2K 选项）
- 动态照片的 MP4 实拍输出 **3840 × 2160**，同时静态部分保持高像素（实拍验证 **4096 × 3072，约 12.6MP**）
- 自动绕过 4K 动态录像在 MTK 平台上触发的 EIS 裁剪尺寸校验，4K 动态片段为无 EIS 防抖版本
- 只在相机进程内加载 PD2419 配置并注入 4K 动态照片相关能力，不修改系统或 vendor 分区
- 内置有大小上限的本地诊断日志，模块未加载、机型不符、hook 失败或拍照异常时可以在手机里看到原因；日志不上传、不包含照片内容
- 无网络权限、无遥测、无数据收集

## 已验证效果

测试设备：**vivo V2415A**，Android 17，相机 `com.android.camera` 版本 `16.3.3.4`（versionCode `160303004`）。

> `v1.1.1` 的 4K 动态照片实测是在外部 PD2419 属性模块生效时完成的；`v1.1.2` 通过模块自身的进程内 hook 提供同一 `PD2419` 配置。
>
> `v1.1.3` 已在同一台 V2415A 上以真实 `ro.product.model.bbk=PD2415`（原厂默认）复测：模块日志显示 `originalProfile=PD2415 -> injectedProfile=PD2419`，未借助属性模块；4K 动态照片生成 `3840 × 2160` H.264 动态片段（约 2.92 秒，含音频与 `meta` 轨道），相机进程未崩溃。

| 测试项目 | 结果 |
| --- | --- |
| 强制闪光开启拍照 | 静态照片 `3072 × 4096` JPEG（约 1.93 MB，横置传感器原始分辨率 4096 × 3072），动态 MP4 `3840 × 2160` H.264，约 2.94 秒，包含音频与 `meta` 轨道 |
| 极暗环境、关闭闪光 | 静态照片被相机自动降为 `1080 × 1440` 夜景小图，动态 MP4 仍为 `3840 × 2160` |
| 拍照模式 UI | 动态照片菜单显示 `2K / 4K / 关闭`，选择 4K 后可正常拍照 |

## 工作原理

vivo 相机 `com.android.camera` 通过配置文件决定机型能力，并根据 `ro.product.model.bbk` 选择当前机型的 FeatureConfig。`v1.1.2` 先在相机进程内 hook `android.os.SystemProperties.get` 和相机自己的包装类 `com.android.camera.utils.SystemProperties.get`，只对 `ro.product.model.bbk` 这一个 key 返回 `PD2419`，使相机自动加载 PD2419 配置；真实系统属性不会被改动。

随后模块在 LSPosed 进程中只对相机做如下修改：

1. `FeatureConfig.isSupportHighSpecsLivePhoto(String moduleId, String level)`：拍照模块请求动态照片能力时返回 `true`
2. `FeatureManager.isLiveSupportSat(String tag)`：允许 4K 动态能力查询返回 `true`
3. `LivePhotoAddition.getLivePhotoConfig(String moduleId, boolean isLive4k)`：为拍照模块的 4K 动态返回所需配置（缓存帧 15、目标帧率 24、version 1、启用 live stream 等）
4. `LivePhotoAddition.getLivePhotoRecordSizeV1(String moduleId, String state)`：拍照模式选择 4K 动态（state 为 `"2"`）时返回 `3840 × 2160`
5. `EisAddition.getEisSessionParam()`：拍照模式选择 4K 动态时把该会话的 EIS 参数强制为 `0`

其中第 5 步是让 4K 动态在 MTK 平台跑通的关键：原生 4K 动态对应的传感器裁剪或 EIS 会话需要至少 `4266 × 3200` 的裁剪区域，而该机传感器有效像素只有 `4096 × 3072`，校验失败会导致 `camerahalserver` 触发 native crash。关闭 4K 动态会话的 EIS 后校验通过。

## 兼容性

- **仅支持/验证于** vivo V2415A、Android 17、相机 16.3.3.4
- `v1.1.2` 不再要求手机本身的 `ro.product.model.bbk` 为 `PD2419`；即使原厂值是 `PD2415`，安装并启用本模块后也会在相机进程中自动加载 `PD2419` 配置
- 模块启动时会检查真实设备型号 `ro.product.model` 是否包含 `V2415A`，不是该机型时直接跳过，避免把其他机型的相机配置成不匹配的 PD2419
- 其他机型、其他相机版本或其他基线配置未测试；相机更新可能改变类名、方法签名或内部状态值，导致失效
- 不适用于非 LSPosed / 非 root 环境

## 安装与使用

前置条件：已安装可正常工作的 **LSPosed**（Zygisk、KernelSU/APatch 等相应版本），并拥有 root 权限用于安装和配置。

1. 安装 APK（任选一种）：
   - 在 LSPosed 管理器的模块页中选择安装，或
   - 使用 ADB：`adb install -r VivoCameraHybrid.apk`
2. 打开 LSPosed 管理器 → 模块 → 启用 **VivoCameraHybrid**
3. 在模块的「作用域」中只勾选 **相机（com.android.camera）**，不要勾选系统框架
4. 强制停止相机后再打开（或按自己的方式软重启让模块生效）：
   `adb shell am force-stop com.android.camera`
5. 打开相机 → 相机进程启动日志应显示 `init pkg=com.android.camera ... -> injectedProfile=PD2419`；录像设置中可出现 4K 120fps 等 PD2419 能力
6. 拍照模式 → 点击顶部「动态照片」图标 → 选择 **4K**（可能显示 2K/4K/关闭）→ 正常拍照
7. 在相册或 DCIM/Camera 中确认生成了同名 `.jpg` 和 `.mp4`；用 MediaInfo 或播放器查看 MP4 分辨率应为 **3840 × 2160**

## 诊断日志

`v1.1.3` 起模块会把关键启动事件和错误同时写到 Logcat 与相机应用私有目录，方便排查“别人装上但用不了”的问题。

### 查看方式

Logcat（无需找文件）：

```powershell
adb logcat -d -s CameraHybrid:*
```

本地诊断文件：

```text
/data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log
/data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log.1
```

有 root 时可以导出：

```powershell
adb shell "su -c 'cat /data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log'"
adb shell "su -c 'cat /data/user/0/com.android.camera/files/vivo_camera_hybrid/hybrid.log.1'"
```

也可以用支持 root 的文件管理器进入 `/data/user/0/com.android.camera/files/vivo_camera_hybrid/` 复制文件。日志属于相机应用自身的数据目录，不需要额外存储权限。

### 如何判断原因

| 看到的内容 | 说明 |
| --- | --- |
| 完全没有 `CameraHybrid` 日志，也没有日志文件 | 模块没有被 LSPosed 注入：检查模块是否启用、作用域是否只勾选 `com.android.camera`、是否强制停止了相机再打开；临时 root 重启后可能失效 |
| `W [model] skip: device model=...` | 手机真实 `ro.product.model` 不包含 `V2415A`，模块按设计跳过，避免给其他机型套错配置 |
| `E [hookSetup] hook ... failed` 或 `E [propertyHook] hook ... failed` | 相机版本/类名/方法签名不匹配；同一行会带异常类型、消息和顶部堆栈帧 |
| `E [getLivePhotoConfig] hook error` / `E [getLivePhotoRecordSizeV1] hook error` / `E [getEisSessionParam] ...` | 相机运行时接口与当前版本不兼容，或状态读取失败；把对应行发出来即可定位 |
| `I init module=1.1.3 ... -> injectedProfile=PD2419` 和 `I init complete` | 模块已成功加载并完成 hook 注册；若此时仍看不到 4K 动态选项，优先检查相机版本/缓存 |
| `getLivePhotoConfig: injected 4K live config`、`getLivePhotoRecordSizeV1(photo,state=2) -> 3840x2160`、`EIS override: ... -> 0` | 4K 动态路径已进入；如果拍照后崩溃，查看这三行之后有没有 native crash 或相机重启记录 |

### 日志边界与注意事项

- 单个文件最大 **128 KiB**，采用追加写；写满后当前文件改名为 `hybrid.log.1`，再新建 `hybrid.log`，只保留 **1 个旧文件**，总占用约不超过 **256 KiB**（另加少量当前写入行）
- 单行最多 **512 个字符**（另有时间戳和级别前缀），换行/制表符会被压成空格；异常只记录异常类型、消息、原因链和最多 4 个堆栈帧，避免写入超大堆栈
- 每个相机进程最多写入 **96 条信息日志 + 96 条警告/错误日志**；运行时高频路径有独立计数上限，不会每帧刷日志
- 写入是同步追加并由进程内锁保护；诊断模块自身抛出的异常只会落到 `Log.e(TAG, "diagnostic file write failed", ...)`，不会影响相机运行
- 日志只包含模块版本、Android 版本、设备型号、配置名、hook 名称、状态和异常摘要，不记录相册路径、照片内容、账号或其他隐私数据
- 排查时请同时提供：相机版本（`adb shell dumpsys package com.android.camera | Select-String versionName`）、`hybrid.log`（以及存在时的 `hybrid.log.1`）、复现步骤

## 已知限制

- **4K 动态片段无 EIS 防抖**：这是为了绕过 HAL 裁剪尺寸校验的取舍，手持拍动态视频可能更容易抖；静态拍照不受影响
- 极暗环境下相机可能自行把静态照片降为 1080 × 1440 小图，但动态视频仍是 4K，这是相机自带夜景策略
- 除内置的 PD2419 基础配置与 4K 动态照片外，不包含其他机型专属功能（如抓拍、人像高像素、舞台模式等）
- 不同 vivo 机型之间硬件、相机版本和 FeatureConfig 不同；本模块按 V2415A 的相机实现编写，不是任意机型的通用移植版
- 依赖相机内部实现，属于非官方修改；拍照重要内容前建议自行备份并先在测试照片上验证
- 使用临时 root 时重启后模块可能失效，需要重新获取 root

## 回滚

- 在 LSPosed 管理器中停用「VivoCameraHybrid」并强制停止相机即可恢复原状
- 或卸载模块：`adb uninstall com.vivo.camera.hybrid`（卸载后 LSPosed 将不再加载）
- 模块不写入系统/vendor 分区，卸载并重启相机后不会残留系统级修改

## 从源码构建

环境要求（Windows）：

- PowerShell 5.1 或 PowerShell 7
- JDK 21（需要 `javac.exe`、`java.exe`、`keytool.exe`、`jar.exe`）
- Android SDK：platform（含 `android.jar`，例如 `android-36`）和 build-tools（例如 `36.1.0`，需要 `aapt2`、`d8`、`zipalign`、`apksigner`）

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:ANDROID_HOME = 'C:\path\to\Android\Sdk'
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

也可以显式传参：

```powershell
.\build.ps1 -Jdk 'D:\jdk-21.0.10' -AndroidSdk 'C:\Users\me\AppData\Local\Android\Sdk'
```

构建产物：`build\VivoCameraHybrid.apk`。

说明：

- `build.ps1` 首次运行会在仓库根目录生成本地 `debug.keystore`（已被 `.gitignore` 忽略）。以后发布更新请保留同一个 keystore，否则新 APK 签名不同，无法直接覆盖安装旧版本，需要先卸载旧版
- 编译用的 Xposed API 只放在 `stubs/` 下，仅参与编译，不会打包进 APK；运行时由 LSPosed 提供
- 如果系统已有 `JAVA_HOME`、`ANDROID_HOME` 环境变量，可直接运行 `.\build.ps1`

## 项目结构

```text
VivoCameraHybrid/
├── AndroidManifest.xml                  # LSPosed 模块声明与元数据
├── assets/xposed_init                   # Xposed 模块入口类名
├── src/com/vivo/camera/hybrid/
│   └── CameraHybridModule.java          # 模块实现（5 个 hook + 有界诊断日志）
├── stubs/de/robv/android/xposed/        # 仅编译用的 Xposed API 最小 stub
├── build.ps1                            # Windows 一键构建脚本
├── LICENSE                              # MIT License
└── README.md
```

## License

[MIT](LICENSE)

# VivoCameraHybrid

一个基于 LSPosed 的 vivo 相机增强模块：在 **vivo V2415A（PD2419 配置）** 上解锁 **4K 动态照片**（4K Live Photo）。

> 本项目是非官方社区项目，与 vivo 无关。仓库只包含独立编写的 hook 代码、编译用接口 stub 和构建脚本，不包含 vivo 相机 APK、反编译源码或任何厂商私有文件。

## 功能特性

- 在拍照模式的「动态照片」设置中显示并允许选择 **4K**（以及模块注入的 2K 选项）
- 动态照片的 MP4 实拍输出 **3840 × 2160**，同时静态部分保持高像素（实拍验证 **4096 × 3072，约 12.6MP**）
- 自动绕过 4K 动态录像在 MTK 平台上触发的 EIS 裁剪尺寸校验，4K 动态片段为无 EIS 防抖版本
- 仅注入 4K 动态照片相关能力，不整机套用其他机型的 FeatureConfig，也不修改系统或 vendor 分区
- 无网络权限、无遥测、无数据收集

## 已验证效果

测试设备：**vivo V2415A**，Android 17，相机 `com.android.camera` 版本 `16.3.3.4`（versionCode `160303004`），基线配置文件 `PD2419`。

| 测试项目 | 结果 |
| --- | --- |
| 强制闪光开启拍照 | 静态照片 `3072 × 4096` JPEG（约 1.93 MB，横置传感器原始分辨率 4096 × 3072），动态 MP4 `3840 × 2160` H.264，约 2.94 秒，包含音频与 `meta` 轨道 |
| 极暗环境、关闭闪光 | 静态照片被相机自动降为 `1080 × 1440` 夜景小图，动态 MP4 仍为 `3840 × 2160` |
| 拍照模式 UI | 动态照片菜单显示 `2K / 4K / 关闭`，选择 4K 后可正常拍照 |

## 工作原理

vivo 相机 `com.android.camera` 通过配置文件决定机型能力，并根据 `ro.product.model.bbk` 选择当前机型的 FeatureConfig。本项目在 LSPosed 进程中只对相机做如下修改：

1. `FeatureConfig.isSupportHighSpecsLivePhoto(String moduleId, String level)`：拍照模块请求动态照片能力时返回 `true`
2. `FeatureManager.isLiveSupportSat(String tag)`：允许 4K 动态能力查询返回 `true`
3. `LivePhotoAddition.getLivePhotoConfig(String moduleId, boolean isLive4k)`：为拍照模块的 4K 动态返回所需配置（缓存帧 15、目标帧率 24、version 1、启用 live stream 等）
4. `LivePhotoAddition.getLivePhotoRecordSizeV1(String moduleId, String state)`：拍照模式选择 4K 动态（state 为 `"2"`）时返回 `3840 × 2160`
5. `EisAddition.getEisSessionParam()`：拍照模式选择 4K 动态时把该会话的 EIS 参数强制为 `0`

其中第 5 步是让 4K 动态在 MTK 平台跑通的关键：原生 4K 动态对应的传感器裁剪或 EIS 会话需要至少 `4266 × 3200` 的裁剪区域，而该机传感器有效像素只有 `4096 × 3072`，校验失败会导致 `camerahalserver` 触发 native crash。关闭 4K 动态会话的 EIS 后校验通过。

## 兼容性

- **仅支持/验证于** vivo V2415A、Android 17、相机 16.3.3.4、`ro.product.model.bbk=PD2419`
- 模块启动时会检查 `ro.product.model.bbk`，不是 `PD2419` 时直接跳过，避免影响其他机型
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
5. 打开相机 → 拍照模式 → 点击顶部「动态照片」图标 → 选择 **4K**（可能显示 2K/4K/关闭）→ 正常拍照
6. 在相册或 DCIM/Camera 中确认生成了同名 `.jpg` 和 `.mp4`；用 MediaInfo 或播放器查看 MP4 分辨率应为 **3840 × 2160**

## 已知限制

- **4K 动态片段无 EIS 防抖**：这是为了绕过 HAL 裁剪尺寸校验的取舍，手持拍动态视频可能更容易抖；静态拍照不受影响
- 极暗环境下相机可能自行把静态照片降为 1080 × 1440 小图，但动态视频仍是 4K，这是相机自带夜景策略
- 当前只解锁 4K 动态照片这一项能力，不包含其他机型专属功能（如抓拍、人像高像素、舞台模式等）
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
│   └── CameraHybridModule.java          # 模块实现（5 个 hook）
├── stubs/de/robv/android/xposed/        # 仅编译用的 Xposed API 最小 stub
├── build.ps1                            # Windows 一键构建脚本
├── LICENSE                              # MIT License
└── README.md
```

## License

[MIT](LICENSE)

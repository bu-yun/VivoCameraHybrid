# VivoCameraHybrid v1.1.2

公开修复版本：把 PD2419 机型配置集成进模块自身，其他同型号手机安装模块即可使用，不再依赖预设的 `ro.product.model.bbk`。

## 修复

- 新增相机进程内的机型配置注入：hook `android.os.SystemProperties.get` 与 `com.android.camera.utils.SystemProperties.get`，只对 `ro.product.model.bbk` 返回 `PD2419`
- 移除了“系统属性不是 PD2419 就直接跳过”的限制，默认配置为 `PD2415` 的 V2415A 也能加载 PD2419 配置
- 不修改真实系统属性、system 或 vendor 分区，不需要另装 KernelSU 属性模块
- 机型保护改为检查 `ro.product.model` 是否包含 `V2415A`；其他机型会自动跳过，避免被错误配置

## 功能

- 4K 动态照片（拍照模式 → 动态照片 → 4K）
- PD2419 基础配置带来的功能，包括 4K 120fps 录像选项
- 4K 动态照片片段关闭 EIS，避免 V2415A 在 MTK 平台上因裁剪区域不足导致 `camerahalserver` 崩溃

## 兼容环境

- 与 v1.1.1 实测环境一致：vivo V2415A、Android 17、相机 `com.android.camera` 16.3.3.4（versionCode 160303004）
- v1.1.2 在此基础上增加了模块自身注入 PD2419 配置的修复；4K 动态照片的实拍验证沿用 v1.1.1 的同一套 hook
- 其他机型、其他相机版本不保证可用；本模块不是通用所有 vivo 机型的移植版
- 从 v1.1.1 升级：使用同一签名，可直接覆盖安装；启用后强制停止相机再打开

## 回滚

- 在 LSPosed 管理器中停用 VivoCameraHybrid 并强制停止相机
- 或卸载模块：`adb uninstall com.vivo.camera.hybrid`

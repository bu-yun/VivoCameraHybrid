# VivoCameraHybrid v1.1.1

首个公开版本：为 vivo V2415A（PD2419 配置）解锁 **4K 动态照片**。

## 亮点

- 拍照模式动态照片菜单可选择 4K
- 实拍动态 MP4 为 3840 × 2160 H.264，带音频和 `meta` 轨道
- 静态照片保持 4096 × 3072 高像素（闪光灯实拍验证）
- 自动绕过 MTK HAL 的 EIS 裁剪尺寸校验，避免 4K 动态会话导致 `camerahalserver` 崩溃

## 已验证环境

- vivo V2415A / Android 17
- 相机 com.android.camera 16.3.3.4（versionCode 160303004）
- 基线 ro.product.model.bbk=PD2419
- LSPosed 正常加载，模块作用域仅 com.android.camera

## 已知限制

- 4K 动态片段为无 EIS 防抖版本
- 极暗环境静态照片可能被相机自身夜景策略降为 1080 × 1440，动态视频仍为 4K
- 仅包含 4K 动态照片，不包含其他机型专属功能；其他机型/相机版本未测试

## 安装

1. 安装 APK
2. 在 LSPosed 管理器中启用 VivoCameraHybrid
3. 作用域只勾选 com.android.camera
4. 强制停止相机后重新打开，在拍照模式 → 动态照片中选择 4K

## 资产说明

- `VivoCameraHybrid-v1.1.1.apk`：debug 签名构建，更新时请使用相同签名或先卸载旧版本

## 校验

SHA-256（VivoCameraHybrid-v1.1.1.apk）：

```text
6A26934818B0C6730BE9680509E581866A3025656E4CEE83F92BC7EEA3480C01
```


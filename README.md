# OpenList Android Client

原生 Kotlin + Jetpack Compose（Android 8.0+ / API 26，目标 SDK 36）开发的 [OpenList](https://github.com/OpenListTeam/OpenList) 客户端，复刻 iOS 端 Liquid Glass 视觉风格与核心体验，并通过 GitHub Actions 自动测试并编译 Debug / Release APK。

## 核心功能

- **多服务器与安全认证**
  - 支持添加、切换与编辑多个 OpenList（及兼容 AList v3）服务器，支持 HTTP / HTTPS、局域网与反向代理子路径，以及目录访问密码。
  - 支持 **游客模式**、**账号密码**（`POST /api/auth/login/hash`，自动适配 2FA）与 **Token 直连**（原始 `Authorization` 请求头，不带 `Bearer ` 前缀）。
- **文件浏览、全站搜索与收藏**
  - 网格 / 列表视图切换、类型筛选、排序、目录内筛选与下拉刷新，采用与 iOS 端一致的 `InsetGrouped` 卡片层次与半透明玻璃视觉。
  - 接入 OpenList 全站搜索、本地收藏与最近浏览记录。
- **视频播放与多引擎体验**
  - 基于 **AndroidX Media3 (ExoPlayer)**，支持直接流播放、HLS 服务端转码兜底、外挂字幕、画中画（PiP）、倍速与手势控制。
  - 支持一键跳转 **MX Player / VLC / Nova Video Player / mpv / Kodi** 等外部播放器。
- **图片画廊与常见文件预览**
  - 基于 **Coil 3**（支持 GIF 与视频封面帧），支持高清缩放画廊、EXIF 信息与 GPS 地图跳转，以及常见文本、代码、Markdown、PDF 与压缩包在线浏览。
- **后台音频与离线下载**
  - 通过 `MediaSessionService` 前台服务提供跨页面后台音频播放与系统通知栏控制。
  - 支持本地离线缓存管理、进度展示与 `FileProvider` 安全分享。
- **客户端加密（rclone crypt）与隐私保护**
  - 内置纯 Kotlin + BouncyCastle 客户端解密引擎与本地回环流媒体代理（`127.0.0.1`），支持加密目录无感浏览与边下边播。
  - 支持系统生物识别 / 设备凭据（`BiometricPrompt`）应用锁，保护敏感与加密内容。

## 静态安全检查

构建前可运行内置静态守卫脚本（CI 默认自动执行）：

```bash
python3 scripts/check_android_safety_guardrails.py
```

检查涵盖 OkHttp 响应安全关闭、禁止在 UI/主线程调用 `runBlocking`、`AppLockManager` 非响应式状态约束、禁止 `core/crypt` 与 `core/ucdp` 泄漏 Android UI 类或无条件崩溃断言，以及禁止硬编码密钥或错误携带 `Bearer ` 前缀。

## 本地与 GitHub 云编译

- **技术栈**：Gradle 8.14.3、AGP 8.13.2、Kotlin 2.3.20、JDK 21、`compileSdk = 36`、`minSdk = 26`。
- 仓库自带 [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml)：
  1. 推送到 `android` 分支、提交 PR、推送 `android-v*` 标签或手动触发 `workflow_dispatch` 时，自动执行静态安全守卫检查与 `gradle testDebugUnitTest`。
  2. 测试通过后自动编译 `OpenListAndroid-v<version>-debug.apk` 与 `OpenListAndroid-v<version>-release-unsigned.apk` 并上传为 Actions 产物；推送 `android-v*` 标签时自动发布至 GitHub Releases。

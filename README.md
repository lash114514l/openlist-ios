# OpenList iOS Client

原生 SwiftUI（iOS 16.0+）开发的 [OpenList](https://github.com/OpenListTeam/OpenList) 客户端，专注于流畅浏览视频与图片、双引擎视频封面预览，并通过 GitHub Actions 在云端自动编译无签名 `.ipa`。

## 核心功能

- **多服务器与安全认证**
  - 支持添加/切换/编辑多个 OpenList（及兼容 AList v3）服务器，凭据存储于 iOS Keychain。
  - 支持 **游客模式**、**账号密码**（`POST /api/auth/login/hash`，自动适配 2FA `otp_code`）与 **Token 直连**（原始 `Authorization` 请求头，不带 `Bearer ` 前缀）。
  - 支持 HTTP / HTTPS、反向代理子路径（如 `https://example.com/openlist`）与目录访问密码。
- **文件浏览与筛选**
  - 网格 / 列表视图切换、类型筛选（全部 / 视频 / 图片 / 文件夹）、排序（名称 / 修改时间 / 大小）、当前目录实时搜索、下拉刷新。
- **视频封面预览（双引擎）**
  1. **优先加载服务端 `thumb`**：兼容本地存储 FFmpeg 缩略图（`/d/...?type=thumb&sign=...`）以及 Google Drive、OneDrive、阿里云盘、115、123 等网盘上游封面。
  2. **客户端本地抽帧兜底**：当服务端未返回封面或加载失败时，对 `mp4 / mov / m4v / 3gp` 自动调用 `AVAssetImageGenerator` 并发限流抽帧并缓存到内存与磁盘（可在「设置」中开关与清理缓存）。
  - 自动修正反向代理未配置 `site_url` 时返回的 `127.0.0.1` / `localhost` 链接；仅对同源地址携带 `Authorization`，避免泄漏 Token。
- **视频播放**
  - 基于原生 `AVPlayerViewController`，支持 H.264 / HEVC / MP4 / MOV / M4V / HLS 硬解、画中画（PiP）、AirPlay、倍速（0.5×–2.0×）、横竖屏切换、上一集/下一集与本地断点续播。
  - 展示 OpenList 返回的同目录关联文件（如外挂字幕），支持一键复制链接。
  - 遇到 MKV / AVI / FLV 等 AVPlayer 不支持的格式时，支持一键跳转 **Infuse / VLC / SenPlayer / Outplayer / nPlayer**。
- **图片画廊**
  - 全屏左右翻页（`TabView(.page)`）+ 原生 `UIScrollView` 双指缩放/双击放大/拖动平移，无手势冲突。
  - 渐进显示（先显示缓存缩略图，后台拉取原图）、查看元数据、一键保存到系统相册与分享。

## 服务端视频封面配置建议

- **本地存储**：需在 Docker 中使用包含 FFmpeg 的镜像（如 `ghcr.io/openlistteam/openlist:latest-ffmpeg`），并在存储配置中开启 `thumbnail`（截帧位置可由 `video_thumb_pos` 控制，默认 `20%`）。
- **网盘存储**：Google Drive、OneDrive、阿里云盘、115、123、迅雷/PikPak 等驱动会自动提供封面链接。
- **WebDAV / S3 / 未装 FFmpeg**：保持客户端「无封面时客户端自动抽帧」开启即可自动生成并缓存封面。

## GitHub 云编译（无签名 IPA）

仓库自带 [`.github/workflows/ios-build.yml`](.github/workflows/ios-build.yml)：
1. 推送到 `main`、打 `v*` 标签或手动触发 `workflow_dispatch`，会在 `macos-15` Runner 上通过 `xcodegen` 生成 Xcode 工程并构建 Release 无签名 `.ipa`。
2. 在 Actions 页面下载产物 `OpenListClient-<version>-b<build>-unsigned`（内含 `OpenListClient-unsigned.ipa`）；推送 `v*` 标签时会自动发布到 GitHub Releases。
3. 使用 AltStore / SideStore / Sideloadly / TrollStore / 巨魔签名安装到 iPhone / iPad 即可。

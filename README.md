# OpenList iOS Client

原生 SwiftUI（iOS 16.0+）开发的 [OpenList](https://github.com/OpenListTeam/OpenList) 客户端，专注于流畅浏览视频与图片、双引擎视频封面预览，并通过 GitHub Actions 在云端自动编译无签名 `.ipa`。

## 核心功能

- **多服务器与安全认证**
  - 支持添加/切换/编辑多个 OpenList（及兼容 AList v3）服务器，凭据存储于 iOS Keychain。
  - 支持 **游客模式**、**账号密码**（`POST /api/auth/login/hash`，自动适配 2FA `otp_code`）与 **Token 直连**（原始 `Authorization` 请求头，不带 `Bearer ` 前缀）。
  - 支持 HTTP / HTTPS、反向代理子路径（如 `https://example.com/openlist`）与目录访问密码。
- **文件浏览、全站搜索与收藏**
  - 网格 / 列表视图切换、类型筛选（全部 / 视频 / 图片 / 文件夹）、排序（名称 / 修改时间 / 大小）、当前目录实时筛选与下拉刷新。
  - **全站搜索**：接入 OpenList `POST /api/fs/search` 接口（跨目录检索、范围切换、类型筛选与分页加载更多）。
  - **本地收藏夹**：支持收藏视频、图片与常用目录（在「最近与收藏」页切换查看）。
- **视频封面预览（双引擎）**
  1. **优先加载服务端 `thumb`**：兼容本地存储 FFmpeg 缩略图（`/d/...?type=thumb&sign=...`）以及 Google Drive、OneDrive、阿里云盘、115、123 等网盘上游封面。
  2. **客户端本地抽帧兜底**：当服务端未返回封面或加载失败时，对 `mp4 / mov / m4v / 3gp` 自动调用 `AVAssetImageGenerator` 并发限流抽帧并缓存到内存与磁盘；支持在「设置」调整抽帧位置（10% / 25% / 50%）以及长按单个条目「重新生成封面」。
  - 自动修正反向代理未配置 `site_url` 时返回的 `127.0.0.1` / `localhost` 链接；仅对同源地址携带 `Authorization`，避免泄漏 Token。
- **视频播放与增强**
  - 基于原生 `AVPlayerViewController`，支持 H.264 / HEVC / MP4 / MOV / M4V / HLS 硬解、画中画（PiP）、AirPlay、倍速（0.5×–2.0×）、横竖屏切换、上下集切换、自动连播下一集与本地断点续播。
  - **外挂字幕**：自动识别同目录关联文件（`related`）中的 `.srt` / `.vtt` 字幕（支持 UTF-8 / UTF-16 / GB18030 编码），提供轨道切换、字号调整与 `±0.5s` 同步偏移。
  - **服务端 HLS 转码兜底**：当内置播放器无法解码封装/编码时，可自动或手动请求 OpenList v4 的 `POST /api/fs/transcode/play` 接口切换云端转码流，也可一键跳转 **Infuse / VLC / SenPlayer / Outplayer / nPlayer**。
  - 支持带进度条下载并**保存视频到系统相册**。
- **图片画廊**
  - 全屏左右翻页（`TabView(.page)`）+ 相邻图片预加载 + 原生 `UIScrollView` 双指缩放/双击放大/拖动平移，无手势冲突。
  - 支持 **GIF 动图**播放、**幻灯片自动播放**（防熄屏，3/4/6/8 秒可调）、渐进高清加载、元数据查看、收藏、保存到系统相册与分享。

## 服务端视频封面配置建议

- **本地存储**：需在 Docker 中使用包含 FFmpeg 的镜像（如 `ghcr.io/openlistteam/openlist:latest-ffmpeg`），并在存储配置中开启 `thumbnail`（截帧位置可由 `video_thumb_pos` 控制，默认 `20%`）。
- **网盘存储**：Google Drive、OneDrive、阿里云盘、115、123、迅雷/PikPak 等驱动会自动提供封面链接。
- **WebDAV / S3 / 未装 FFmpeg**：保持客户端「无封面时客户端自动抽帧」开启即可自动生成并缓存封面。

## GitHub 云编译（无签名 IPA）

仓库自带 [`.github/workflows/ios-build.yml`](.github/workflows/ios-build.yml)：
1. 推送到 `main`、打 `v*` 标签或手动触发 `workflow_dispatch`，会在 `macos-15` Runner 上通过 `xcodegen` 生成 Xcode 工程并构建 Release 无签名 `.ipa`。
2. 在 Actions 页面下载产物 `OpenListClient-<version>-b<build>-unsigned`（内含 `OpenListClient-unsigned.ipa`）；推送 `v*` 标签时会自动发布到 GitHub Releases。
3. 使用 AltStore / SideStore / Sideloadly / TrollStore / 巨魔签名安装到 iPhone / iPad 即可。

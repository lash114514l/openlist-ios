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
  - 自研 **手势影院播放器**（`AVPlayerLayer`）：左侧上下滑调节亮度、右侧上下滑调节系统音量、左右滑精准快进/快退（实时时间差预览）、双击左/右 ±10s、**长按 2.0× 倍速快进**、防误触锁屏按钮、适应/填充画面比例、横竖屏一键全屏、AirPlay 与画中画（PiP）；也可随时切换回系统原生 `AVPlayerViewController`。
  - **关键帧预览条（Storyboard）**：自动抽取影片 5 个时间点关键帧，点击任意帧直接跳转播放。
  - **外挂字幕**：自动识别同目录关联文件（`related`）中的 `.srt` / `.vtt` 字幕（支持 UTF-8 / UTF-16 / GB18030 编码），提供轨道切换、字号调整与 `±0.5s` 同步偏移。
  - **服务端 HLS 转码兜底**：当内置播放器无法解码封装/编码时，可自动或手动请求 OpenList v4 的 `POST /api/fs/transcode/play` 接口切换云端转码流，也可一键跳转 **Infuse / VLC / SenPlayer / Outplayer / nPlayer**。
  - 支持带进度条下载并**保存视频到系统相册**；支持**离线缓存优先播放**。
- **图片画廊**
  - 全屏左右翻页（`TabView(.page)`）+ **下拉手势关闭** + **底部悬浮缩略图胶片条（Filmstrip）** + 相邻图片预加载 + 原生 `UIScrollView` 双指缩放/双击放大/拖动平移，无手势冲突。
  - **真实 EXIF & 地图定位**：从原始图片字节解析相机型号、镜头、焦距、光圈、快门、ISO 与 GPS 坐标，含坐标照片直接显示 Apple MapKit 迷你地图。
  - 支持 **GIF 动图**播放、**幻灯片自动播放**（防熄屏，3/4/6/8 秒可调）、渐进高清加载、收藏、保存到系统相册与分享。
- **常见文件格式查看与预览**
  - **PDF（`PDFKit`）**：连续/分页阅读、文内搜索与上下跳转、缩略图导航条、分享与离线缓存；已缓存 PDF 在网格中直接显示首页缩略图。
  - **Office / iWork / 3D（`QuickLook`）**：支持 `doc/docx`、`xls/xlsx`、`ppt/pptx`、`pages/numbers/key`、`rtf`、`odt/ods`、`csv/tsv`、`usdz/reality` 等格式带进度缓存后原生预览。
  - **纯文本 / 代码 / JSON / Plist / Markdown**：自动识别 UTF-8 / UTF-16 / GB18030 / Latin-1 编码，支持行号、自动换行、字号 `A-/A+`、文内搜索、JSON 美化、Plist XML 转译、Markdown 排版/源码双视图；超过 `2 MB` 自动以 `Range` 仅预览前 `512 KB`（可按需加载全文）。
  - **HTML / SVG（沙箱 `WKWebView`）**：默认禁用 JavaScript（防远程脚本风险），支持显式切换启用或查看源码。
  - **压缩包在线浏览 & 漫画模式**：接入 OpenList `/api/fs/archive/meta`、`/api/fs/archive/list`、`/ad` 与 `/ae` 接口，免下载整包直接浏览目录树、输入加密压缩包密码（业务码 `202`）、在线预览包内文件，并为 `.cbz/.cbr` 及含图压缩包提供横翻/竖滑**漫画阅读模式**。
  - **音频扩展**：补齐 `mp3 / m4a / flac / wav / aac / ogg / opus / wma / aiff / alac` 后缀识别，跨页面后台播放。
  - **其它格式兜底**：提供元信息卡片、尝试 `QuickLook` 预览、作为纯文本打开、离线缓存、复制直链与外部 App 分享。
  - 网格与列表按格式渲染彩色图标卡片，并动态显示「音频 / 文档 / 压缩包」筛选胶囊；预览缓存独立于离线下载，支持在「设置」中清理。
- **网格、文件管理、离线与媒体库**
  - **双指捏合实时切换 2/3/4 列网格密度**、**纯图墙紧凑模式**、目录 **Header 公告 / README 说明卡片**与多选批量操作（收藏 / 复制直链 / 保存图片 / 移动 / 删除）。
  - 具备写权限时支持 **新建文件夹**、**重命名**、**移动**、**删除** 与 **相册上传（`PhotosPicker` → `PUT /api/fs/put`）**。
  - **离线下载中心**：后台下载队列、实时进度、无网络直接播放视频/看图、保存到相册与空间清理；网格显示已离线角标与「已看」角标。
  - **音频迷你播放器**：支持 `.mp3 / .flac / .m4a` 等音频跨页面后台播放（iOS 26 原生 `.tabViewBottomAccessory` + 锁屏控制中心）。
  - **OpenList v4 媒体库海报墙**：2:3 竖版海报、TMDB/豆瓣代理封面、评分/简介/选集详情与服务端收藏同步。
  - **安全与体验**：**Face ID / 密码应用锁**、**多服务器 `/ping` 延迟检测**、封面请求合并去重（In-flight Coalescing）与触感反馈。

## 服务端视频封面配置建议

- **本地存储**：需在 Docker 中使用包含 FFmpeg 的镜像（如 `ghcr.io/openlistteam/openlist:latest-ffmpeg`），并在存储配置中开启 `thumbnail`（截帧位置可由 `video_thumb_pos` 控制，默认 `20%`）。
- **网盘存储**：Google Drive、OneDrive、阿里云盘、115、123、迅雷/PikPak 等驱动会自动提供封面链接。
- **WebDAV / S3 / 未装 FFmpeg**：保持客户端「无封面时客户端自动抽帧」开启即可自动生成并缓存封面。

## GitHub 云编译（无签名 IPA）

仓库自带 [`.github/workflows/ios-build.yml`](.github/workflows/ios-build.yml)：
1. 推送到 `main`、打 `v*` 标签或手动触发 `workflow_dispatch`，会在 `macos-15` Runner 上通过 `xcodegen` 生成 Xcode 工程并构建 Release 无签名 `.ipa`。
2. 在 Actions 页面下载产物 `OpenListClient-<version>-b<build>-unsigned`（内含 `OpenListClient-unsigned.ipa`）；推送 `v*` 标签时会自动发布到 GitHub Releases。
3. 使用 AltStore / SideStore / Sideloadly / TrollStore / 巨魔签名安装到 iPhone / iPad 即可。

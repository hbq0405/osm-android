# OSM Android 1:1 架构对照表（对齐 `osm-ios` + 复用 `OSM-TV` 播放内核）

本文档记录 `osm-android`（`com.onestopmedia.osm.android`）与官方 `osm-ios`（全部 96 个 Swift 文件）的 1:1 功能、模型、交互与模块映射关系，以及对 `OSM-TV` 实盘稳定播放内核（Media3 1.8.0 + NextLib FFmpeg + libass `ass-media` + 蓝光 ISO JNI + 403 自动重拉）的复用方案。

## 一、工程与模块总览

| 模块 | Android Gradle 模块 | 对齐 `osm-ios` 对应模块 | 核心技术栈 |
|---|---|---|---|
| 核心协议与存储 | `:core` | `Packages/OSMCore`（34 Swift 文件） | Kotlin Coroutines/Flow、OkHttp 4.12、Kotlinx Serialization、EncryptedSharedPreferences / Android Keystore、SSE |
| 翡翠玻璃设计系统 | `:designsystem` | `Packages/OSMDesignSystem`（4 Swift 文件） | Jetpack Compose Material3、Coil 3（含动图 WebP/GIF 与凭证隔离缓存键）、自适应导航壳层 |
| 影音播放内核 | `:player` | `Packages/OSMPlayer`（15 Swift 文件）+ `OSM-TV` 实战播放栈 | Media3 ExoPlayer 1.8.0（HLS/DASH/OkHttp）、NextLib FFmpeg 软解（`libetkn_media3ext.so`）、`ass-media` 0.5.1（libass + NotoSansSC）、蓝光 ISO JNI（`libetkn_bluray.so`）、PGS 图形字幕、403 自动重拉、弹幕/AI翻译/画中画/裁黑边 |
| 业务功能壳层 | `:app` | `OSMApp`（43 Swift 文件） | Navigation Compose、Compose 响应式手机 4+1 悬浮胶囊底栏 & 平板 NavigationRail、`MediaSessionService` 独立音乐后台播控、隔离 WebView Admin Bridge、GitHub Releases `update.json` 检查 |

---

## 二、`osm-ios` 全部 96 个 Swift 文件 1:1 对照表

### 1. `:core` ← `Packages/OSMCore`（34 个文件）

| # | `osm-ios` Swift 文件 | `osm-android` 目标文件 | 职责与对齐要点 |
|---|---|---|---|
| 1 | `Packages/OSMCore/Package.swift` | `core/build.gradle.kts` | 模块声明与依赖配置 |
| 2 | `Models/OSMIdentity.swift` | `core/.../model/OsmIdentity.kt` | 客户端标识（`OSM Android` / 统一 UA）、账号与服务器元数据、URL 规范化与严格同源/私网校验 |
| 3 | `Models/OSMAuthModels.swift` | `core/.../model/OsmAuthModels.kt` | `ServerPublicInfo`、`TvDiscoveryInfo`、`ServerBranding`、`UserPolicy`、`TvPermissions`、`OsmUser`、`AuthResponse` |
| 4 | `Models/OSMClientPreferences.swift` | `core/.../model/OsmClientPreferences.kt` | 账号偏好双向同步（跳过模式、首页布局、卡片大小、MV 原声偏好、主题色、音轨/字幕语言优先级、设备锁定） |
| 5 | `Models/OSMMediaModels.swift` | `core/.../model/OsmMediaModels.kt` | `ItemsPage`、`UserData`、`MediaStream`、`MediaSource`（含 `BlurayPlaylist`）、`ChapterMarker`、`LiveChapters`、`MediaItem`、多平台评分 |
| 6 | `Models/OSMPlaybackModels.swift` | `core/.../model/OsmPlaybackModels.kt` | `SkipMode`、`PlaybackInfoResponse`、AI 字幕翻译请求/响应、播放开始/进度/停止上报与离线待发 `UnsentStop` |
| 7 | `Models/OSMPlayerInteraction.swift` | `core/.../model/OsmPlayerInteraction.kt` | 进度区间分类（片头/片尾/广告/预告）、音轨/字幕预选逻辑、分季音轨序号锁定模型 |
| 8 | `Models/OSMDanmaku.swift` | `core/.../model/OsmDanmaku.kt` | 弹幕注释、响应、服务端开关偏好、字号/透明度/密度/区域/速度设置、二分时间轴检索 |
| 9 | `Models/OSMTranscode.swift` | `core/.../model/OsmTranscode.kt` | 画质档位（自动/原画/4K/1080p/720p 指定码率）、转码请求与响应 |
| 10 | `Models/OSMASSLine.swift` | `core/.../model/OsmAssLine.kt` | ASS/SSA 字幕时间与样式解析辅助 |
| 11 | `Models/OSMLibraryFilter.swift` | `core/.../model/OsmLibraryFilter.kt` | 媒体库筛选（状态/类型/标签/年份/播出平台/出品公司）与 Facets 模型 |
| 12 | `Models/OSMMusicModels.swift` | `core/.../model/OsmMusicModels.kt` | 音乐推荐、专辑/歌手/文件夹/歌单分组、曲目、同步 LRC 歌词、MV 原声时间轴同步模型 |
| 13 | `Models/OSMMusicQueue.swift` | `core/.../model/OsmMusicQueue.kt` | 播放队列、循环模式（列表/单曲/随机）、上一首/下一首状态机 |
| 14 | `Models/OSMPhotoModels.swift` | `core/.../model/OsmPhotoModels.kt` | 照片资产、EXIF、人脸、时间轴月份、地点与相册分页模型 |
| 15 | `Models/OSMDiscoveryModels.swift` | `core/.../model/OsmDiscoveryModels.kt` | 影视探索、榜单筛选项、跨库搜索、TMDB 详情/分季/演职员/人物作品、订阅请求 |
| 16 | `Models/OSMCloudResource.swift` | `core/.../model/OsmCloudResource.kt` | 云盘/PT/共享池资源搜索、过滤与转存任务请求模型 |
| 17 | `Models/OSMAdminModels.swift` | `core/.../model/OsmAdminModels.kt` | 系统 CPU/内存资源监控、订阅总览、活跃播放会话模型 |
| 18 | `Models/OSMMaintenanceModels.swift` | `core/.../model/OsmMaintenanceModels.kt` | 元数据刷新类型、刷新任务状态、删除目标模型 |
| 19 | `Models/OSMIngestUpdates.swift` | `core/.../model/OsmIngestUpdates.kt` | 入库更新流、转存追踪 `AcquireRun`、入库通知模型 |
| 20 | `Models/OSMUserDataChange.swift` | `core/.../model/OsmUserDataChange.kt` | 乐观 UI 状态变更（收藏/已看/进度）与回滚模型 |
| 21 | `Models/OSMJSONValue.swift` | `core/.../model/OsmJsonCompat.kt` | 动态 JSON 读取与容错辅助（基于 `kotlinx.serialization.json.JsonElement`） |
| 22 | `Networking/ServerRouteResolver.swift` | `core/.../network/ServerRouteResolver.kt` | Cloudflare HTTPS 动态端口追踪（`direct.<host>` / `direct-<host>` / 同主机换端口）+ 服务器 ID 核验 + TTL/失效防抖 |
| 23 | `Networking/PlaybackAddressResolver.swift` | `core/.../network/PlaybackAddressResolver.kt` | 播放地址与凭证隔离解析：同源流带 `X-Emby-Token`，外链/第三方直链/外部 `.iso` 严格剥离令牌仅发统一 UA |
| 24 | `Networking/OSMAPIClient.swift` | `core/.../network/OsmApiClient.kt` | 全量 OSM `/api/tv/*` 与 `/api/*` 客户端、严格同源重定向拦截、动态端口失败自动重探、偏好并发安全写入 |
| 25 | `Networking/HomeEventsStream.swift` | `core/.../network/HomeEventsStream.kt` | SSE `/api/tv/Users/{id}/Events` 实时事件流（`home` / `items` / `auth-expired`）+ 断线自动失效重探 |
| 26 | `Networking/OSMImageCacheKey.swift` | `core/.../network/OsmImageCacheKey.kt` | 图片缓存键生成：去除 `X-Emby-Token` / `api_key` 与动态主机端口，按 `(server, user)` 严格分区 |
| 27 | `Networking/OSMLanDiscovery.swift` | `core/.../network/OsmLanDiscovery.kt` | 局域网 OSM 服务器并发探测与 `tv-discovery` 端口重定向校验 |
| 28 | `Photos/OSMPhotoBeautifier.swift` | `core/.../photos/OsmPhotoBeautifier.kt` | 照片展示比例、自动美化色调参数与排序辅助 |
| 29 | `Photos/OSMPhotoBeautify.swift` | `core/.../photos/OsmPhotoBeautifier.kt` | 合并入照片增强辅助模块 |
| 30 | `Storage/KeychainSessionStore.swift` | `core/.../storage/SecureSessionStore.kt` | 基于 Android Keystore / `EncryptedSharedPreferences` 的多账号与多服务器加密存储（保持登录仅存 Token，显式记住密码才存原密码） |
| 31 | `Storage/PlaybackPreferencesStore.swift` | `core/.../storage/PlaybackPreferencesStore.kt` | 按 `(server, user)` 分区的搜索历史、分季音轨锁、跳过模式、弹幕设置、字幕字号/偏移、离线 `UnsentStop` 队列 |
| 32 | `Tests/OSMCoreTests/OSMCoreTests.swift` | `core/src/test/.../OsmCoreTests.kt` | URL 校验、动态端口、凭证隔离、缓存键、偏好同步单测 |
| 33 | `Tests/OSMCoreTests/OSMDiscoveryTests.swift` | `core/src/test/.../OsmDiscoveryTests.kt` | 影视探索筛选、云盘资源与入库模型单测 |
| 34 | `Tests/OSMCoreTests/OSMMusicAndPhotoTests.swift` | `core/src/test/.../OsmMusicAndPhotoTests.kt` | 音乐队列、歌词解析、照片时间轴范围与分季音轨锁单测 |

### 2. `:designsystem` ← `Packages/OSMDesignSystem`（4 个文件）

| # | `osm-ios` Swift 文件 | `osm-android` 目标文件 | 职责与对齐要点 |
|---|---|---|---|
| 35 | `Packages/OSMDesignSystem/Package.swift` | `designsystem/build.gradle.kts` | 设计系统模块与 Coil 3 依赖 |
| 36 | `OSMTheme.swift` | `designsystem/.../OsmTheme.kt` | OSM 翡翠玻璃色板（`#0E1513` 深石墨暗底、`#55C7B0` 翡翠松石绿、OLED 纯黑、WCAG 对比度自提亮动态主题色、Ambient 光晕背景） |
| 37 | `OSMRemoteImage.swift` | `designsystem/.../OsmRemoteImage.kt` | Coil 3 图片封装（内置动图 WebP/GIF 解码器、按尺寸下采样、独立磁盘缓存、`(server, user)` 隔离且无 Token 缓存键） |
| 38 | `OSMComponents.swift` | `designsystem/.../OsmComponents.kt` | 翡翠玻璃卡片、海报/剧照/续播卡片、多平台评分徽标（豆瓣/IMDb/TMDb/烂番茄）、骨架屏、Bento 信息块、手机 4+1 悬浮胶囊底栏 + 独立搜索圆钮 & 平板 NavigationRail |

### 3. `:player` ← `Packages/OSMPlayer`（15 个文件）+ `OSM-TV` 播放内核

| # | `osm-ios` Swift 文件 | `osm-android` 目标文件 | 职责与对齐要点 |
|---|---|---|---|
| 39 | `Packages/OSMPlayer/Package.swift` | `player/build.gradle.kts` | Media3 1.8.0 + NextLib + `ass-media` 0.5.1 + 蓝光 JNI 模块配置 |
| 40 | `OSMPlayerTypes.swift` | `player/.../OsmPlayerTypes.kt` | 播放状态、轨道信息、解码诊断 HUD（精确区分 MediaCodec 硬解与 FFmpeg/软件回退）、播放事件与缩放模式 |
| 41 | `AetherPlayerBackend.swift` | `player/.../OsmExoPlayerFactory.kt` + `OsmRenderersFactory.kt` + `OsmDirectLinkRecovery.kt` + `xyz/etkn/tv/Bluray*.java` | 复用 `OSM-TV` 实盘 Media3 1.8.0 + NextLib FFmpeg 软解 + `libetkn_bluray.so` 原盘读取 + 115 302 跨源剥离 Token + 外网 401/403/410 自动回 OSM 重拉直链无缝续播 |
| 42 | `OSMPlayerSession.swift` | `player/.../OsmPlayerSession.kt` | 统一播放会话控制器：加载 `PlaybackInfo`、画质/转码切换、音轨/字幕预选与分季音轨锁、进度心跳/停止上报、连播上下集、403 自动重拉恢复 |
| 43 | `OSMPlayerSession+BlackBars.swift` | `player/.../OsmBlackBarDetector.kt` | 横屏自动识别上下黑边并平滑裁切（支持开关与预览图/帧画面采样） |
| 44 | `OSMASSRenderer.swift` | `player/.../OsmAssSupport.kt` | 接入 `io.github.peerless2012:ass-media:0.5.1`（libass）+ 内置 `NotoSansSC-Regular.otf` 中文字体兜底缺字 + 开关控制 |
| 45 | `OSMASSOverlay.swift` | `player/.../OsmAssSupport.kt` | `AssSubtitleView` 绑定与字号缩放联动（复用 `OSM-TV` `SubtitleSize` 机制） |
| 46 | `SubtitleOverlayView.swift` | `player/.../OsmSubtitleOverlay.kt` | 文本/PGS 图形字幕 + 字幕时间偏移（`SubtitleOffsetClock`）+ 字幕字号缩放（50%–200%）+ AI 翻译双语覆盖层 |
| 47 | `SubtitleTranslationController.swift` | `player/.../SubtitleTranslationController.kt` | 对接 OSM 服务端 `/SubtitleTranslation` AI 实时字幕翻译轮询与队列缓存 |
| 48 | `OSMDanmaku.swift` | `player/.../OsmDanmakuEngine.kt` | 弹幕分窗拉取（2 分钟窗口）、去重、轨道防重叠调度 |
| 49 | `OSMDanmakuOverlay.swift` | `player/.../OsmDanmakuOverlay.kt` | Jetpack Compose Canvas 高帧率弹幕渲染层（字号/透明度/密度/显示区域/速度实时生效） |
| 50 | `OSMPictureInPicture.swift` | `player/.../OsmPipController.kt` | Android 原生 PiP（`PictureInPictureParams` + `autoEnterEnabled` + 播放/暂停/下一集 RemoteAction，换集不关窗） |
| 51 | `OSMVideoZoom.swift` | `player/.../OsmVideoZoom.kt` | 画面缩放模式（自适应/铺满/裁黑边/双指缩放） |
| 52 | `OSMMusicVideoAudio.swift` | `player/.../OsmMusicVideoAudioSync.kt` | MV 播放与无损原声音轨双流时间轴同步控制器 |
| 53 | `OSMSongAsset.swift` | `player/.../OsmAudioTrackResolver.kt` | 音乐播放源解析，不支持封装/编码自动回落 OSM 服务端 FLAC 转码 |

### 4. `:app` ← `OSMApp`（43 个文件）

| # | `osm-ios` Swift 文件 | `osm-android` 目标文件 | 职责与对齐要点 |
|---|---|---|---|
| 54 | `App/OSMApp.swift` | `app/.../OsmApplication.kt` + `MainActivity.kt` | 应用入口、Coil 3 全局初始化、主题与根壳层（手机 4+1 胶囊底栏 + 平板 NavigationRail） |
| 55 | `App/OSMAppState.swift` | `app/.../state/OsmAppState.kt` | 全局单向状态树：原子会话切换、多账号/多服务器管理、SSE 监听、偏好双向同步、乐观状态更新与回滚、离线 `UnsentStop` 补发 |
| 56 | `App/OSMIngestMonitor.swift` | `app/.../state/OsmIngestMonitor.kt` | 前台轮询入库更新与转存进度 Toast/横幅通知 |
| 57 | `App/OSMNowPlayingCenter.swift` | `app/.../service/OsmMusicPlaybackService.kt` | Android `MediaSessionService` 锁屏/通知栏/蓝牙耳机媒体播控 |
| 58 | `App/OSMOrientation.swift` | `app/.../ui/player/OrientationHelper.kt` | 全屏横屏锁定与系统栏沉浸式隐藏/恢复 |
| 59 | `Features/Auth/LoginView.swift` | `app/.../ui/auth/LoginScreen.kt` | 登录页（默认 HTTPS、局域网 HTTP 显式开关与明文提示、保持登录/记住密码开关、已存服务器快速选） |
| 60 | `Features/Auth/OSMServerAddressForm.swift` | `app/.../ui/auth/ServerAddressForm.kt` | 服务器地址输入、协议切换、自动规范化与健康探活 |
| 61 | `Features/Auth/OSMLanSearch.swift` | `app/.../ui/auth/LanDiscoverySheet.kt` | 局域网 OSM 服务器扫描弹窗与一键填入 |
| 62 | `Features/Auth/OSMServerAccountSwitcherSheet.swift` | `app/.../ui/auth/AccountSwitcherSheet.kt` | 多服务器/多账号管理与原子切换（验通再切换，失败保留现会话） |
| 63 | `Features/Home/HomeFeed.swift` | `app/.../ui/home/HomeViewModel.kt` | 首页数据源聚合（推荐 Hero、续播、媒体库入口、各库最新入库）与 SSE 增量刷新 |
| 64 | `Features/Home/HomeView.swift` | `app/.../ui/home/HomeScreen.kt` | 轮播 Hero、续播横栏、媒体库快捷入口、最新入库分栏、下拉刷新 |
| 65 | `Features/Library/LibraryBrowserView.swift` | `app/.../ui/library/LibraryBrowserScreen.kt` | 电影/剧集/动漫/纪录片/合集/文件夹浏览与无限分页网格 |
| 66 | `Features/Library/LibraryFilterSheet.swift` | `app/.../ui/library/LibraryFilterSheet.kt` | 状态/类型/标签/年份/播出平台/出品公司/排序筛选底栏 |
| 67 | `Features/Library/OSMLibraryPages.swift` | `app/.../ui/library/LibraryHubScreen.kt` | 媒体库总览页、收藏页、合集页 |
| 68 | `Features/Library/OSMPhotosLibraryView.swift` | `app/.../ui/library/PhotosLibraryScreen.kt` | 照片库时间轴（按月分组）、人物相册、地点相册、全屏原图/EXIF 浏览 |
| 69 | `Features/Library/PhotoAndVideoLibraryView.swift` | `app/.../ui/library/PhotosLibraryScreen.kt` | 照片与家庭视频混合库浏览入口 |
| 70 | `Features/Library/OSMPhotoSlideshow.swift` | `app/.../ui/library/PhotoSlideshowScreen.kt` | 照片幻灯片播放控制器与美化切换 |
| 71 | `Features/Library/OSMPhotoSlideshowView.swift` | `app/.../ui/library/PhotoSlideshowScreen.kt` | 照片全屏轮播与手势缩放界面 |
| 72 | `Features/Detail/MediaDetailView.swift` | `app/.../ui/detail/MediaDetailScreen.kt` | 电影/剧集/季/集完整详情、多版本切换、剧集选集、演职员表、相似推荐、收藏/已看、管理员维护菜单 |
| 73 | `Features/Detail/OSMTrackPreselection.swift` | `app/.../ui/detail/TrackPreselection.kt` | 详情页与播放启动前音轨/字幕预选器（联动分季音轨锁） |
| 74 | `Features/Detail/PersonDetailView.swift` | `app/.../ui/detail/PersonDetailScreen.kt` | 演职员人物简介与参演本地库作品页 |
| 75 | `Features/Music/MusicLibraryView.swift` | `app/.../ui/music/MusicLibraryScreen.kt` | 音乐库 7 大分栏（推荐/专辑/歌手/歌曲/MV/文件夹/歌单）与新建/编辑/删除 |
| 76 | `Features/Music/OSMMusicPlayerManager.swift` | `app/.../ui/music/MusicPlayerController.kt` | 音乐播放控制器（联动 `MediaSessionService`、FLAC 转码回落、进度/歌词同步） |
| 77 | `Features/Music/OSMMusicPlayerViews.swift` | `app/.../ui/music/MusicPlayerSheets.kt` | 全局悬浮迷你播放器 + 全屏歌词/封面/队列/MV 切换弹窗 |
| 78 | `Features/Music/OSMPlaylistViews.swift` | `app/.../ui/music/MusicPlaylistScreen.kt` | 歌单详情、加歌/移歌、创建与删除歌单 |
| 79 | `Features/Discover/DiscoverAndSearchViews.swift` | `app/.../ui/discover/GlobalSearchScreen.kt` | 全局搜索页（分区历史记录、本地库/人物/音乐/影视探索联合结果） |
| 80 | `Features/Discover/OSMDiscoveryViews.swift` | `app/.../ui/discover/DiscoverScreen.kt` | 影视探索榜单、条件筛选、TMDB 详情、演职员与一键订阅 |
| 81 | `Features/Discover/OSMCloudResourcesView.swift` | `app/.../ui/discover/CloudResourcesSheet.kt` | 共享池/PT/网盘资源搜索、质量筛选与一键转存进度追踪 |
| 82 | `Features/Player/OSMVideoPlayback.swift` | `app/.../ui/player/VideoPlaybackRoute.kt` | 播放器路由参数与生命周期桥接 |
| 83 | `Features/Player/OSMFullScreenPlayerView.swift` | `app/.../ui/player/FullScreenPlayerScreen.kt` | 全屏播放器主界面（ExoPlayer Surface + libass + 弹幕 + 手势 + 彩段进度条 + HUD + PiP） |
| 84 | `Features/Player/OSMPlayerGestureOverlay.swift` | `app/.../ui/player/PlayerGestureOverlay.kt` | 左侧亮度、右侧音量、横向拖动进度、双击暂停/快进、长按 2× 倍速手势层 |
| 85 | `Features/Player/OSMPlayerTimeline.swift` | `app/.../ui/player/PlayerTimelineBar.kt` | 片头/片尾/广告/预告彩色区间进度条与一键跳过浮钮 |
| 86 | `Features/Player/OSMSeekSlider.swift` | `app/.../ui/player/PlayerTimelineBar.kt` | 精细拖动进度条与服务端预览缩略图浮窗 |
| 87 | `Features/Player/OSMPlayerInfoLine.swift` | `app/.../ui/player/PlayerDiagnosticHud.kt` | 实时解码诊断 HUD（硬解/软解标注、分辨率、码率、音频格式、传输模式） |
| 88 | `Features/Player/OSMEpisodePickerSheet.swift` | `app/.../ui/player/PlayerControlSheets.kt` | 播放中快速选集、画质/转码切换、音轨/字幕/AI 翻译切换面板 |
| 89 | `Features/Player/OSMDiscMenuSheet.swift` | `app/.../ui/player/PlayerControlSheets.kt` | 蓝光原盘多版本/播放列表与章节菜单 |
| 90 | `Features/Player/OSMDanmakuSettingsSheet.swift` | `app/.../ui/player/PlayerControlSheets.kt` | 弹幕开关（服务端同步）与字号/透明度/密度/区域/速度面板 |
| 91 | `Features/Player/OSMSubtitleOffsetSection.swift` | `app/.../ui/player/PlayerControlSheets.kt` | 字幕时间偏移（±0.5s 精调并回存服务端）与字号缩放调节 |
| 92 | `Features/Admin/ManageAndProfileView.swift` | `app/.../ui/admin/ProfileAndManageScreen.kt` | 「我的」与管理台（账号卡片、系统资源/订阅监控、WebBridge 入口、缓存清理、GitHub Releases 更新检查） |
| 93 | `Features/Admin/OSMPreferencesView.swift` | `app/.../ui/admin/PreferencesScreen.kt` | 外观（OLED 纯黑/主题色/卡片大小）、默认音轨字幕优先级、跳过模式、首页布局、设备锁定双向同步 |
| 94 | `Features/Shared/OSMItemMenu.swift` | `app/.../ui/shared/ItemActionMenu.kt` | 统一长按/更多操作菜单（收藏/已看/移出续播/加入歌单/管理员刷新与删除） |
| 95 | `Features/Shared/OSMMaintenance.swift` | `app/.../ui/shared/MaintenanceDialogs.kt` | 元数据刷新选择弹窗、刷新进度轮询、删除版本/条目二次确认弹窗 |
| 96 | `Features/WebBridge/OSMWebBridgeSheet.swift` | `app/.../ui/webbridge/AdminWebBridgeScreen.kt` | 管理员专属隔离 WebView（先清空 Cookie/Storage/Cache、`POST /api/tv/auth/browser-session` 签发失败即报错、严格同源导航拦截） |

---

## 三、复用 `OSM-TV` 实战内核与关键安全不变量

1. **JNI 与原生库复用**：
   - `player/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86,x86_64}/libetkn_media3ext.so` + `third_party/nextlib_compat/java`：为 Media3 1.8.0 提供 FFmpeg 软解视频与音频回退（硬解优先，失败自动回退）。
   - `player/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86,x86_64}/libetkn_bluray.so` + `xyz.etkn.tv.BlurayNative`：保持 JNI 包名与方法签名完全一致，直接读取蓝光 `.iso` 原盘正片流与 PGS 图形字幕。
2. **115 302 直链防断流与凭证隔离**：
   - 所有跨源 HTTP 请求通过网络拦截器强制移除 `Authorization`、`X-Emby-Token`、`X-MediaBrowser-Token`、`X-Emby-Authorization`、`Cookie`，统一发送固定 `User-Agent`。
   - 播放器捕获跨源 302 CDN 链接的 `401 / 403 / 410` 响应时，经由 `OsmDirectLinkRecovery`（30 秒内最多 2 次，退避 300ms / 800ms，稳定播放 10 秒重置计数）自动回 OSM 重新拉取直链并无感恢复播放位置、音轨、字幕与倍速。
3. **多账号零串号保障**：
   - 账号切换遵循「先用目标会话请求 `/api/tv/Users/Me` 验通 → 再原子切换 `activeSession` 并递增 `sessionNonce` 重建 UI 与清理旧 SSE」原则。
   - 搜索历史、分季音轨锁、跳过偏好、图片磁盘缓存键均按 `(serverEntry, userId)` 严格分区隔离。

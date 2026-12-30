# OSM Android（OneStop Media 官方手机/平板客户端）

OneStop Media（OSM）官方原生 Android 手机 / 平板客户端，基于 **Kotlin + Jetpack Compose + Material 3 + Media3 1.8.0** 构建。1:1 对齐 `osm-ios` 的全量功能、协议与翡翠玻璃视觉交互，并复用 `OSM-TV` 已在实盘跑稳的 Android Media3 / NextLib FFmpeg / libass / 蓝光 ISO / 115 302 403 自动重拉播放栈。

## 模块结构

- **`:core`**：OSM HTTP / Emby 兼容协议客户端、Cloudflare HTTPS 动态端口跟踪、凭证隔离、SSE 实时推送、局域网扫描、Android Keystore 加密会话存储、按 `(server, user)` 分区偏好存储。
- **`:designsystem`**：OSM 翡翠玻璃美学（`#0E1513` 深石墨暗底 + `#55C7B0` 翡翠松石绿 + OLED 纯黑 + 动态主题色 WCAG 自提亮）、Coil 3 动图（WebP/GIF）与无 Token 分区磁盘缓存、手机 4+1 悬浮胶囊底栏 + 独立搜索圆钮、平板/横屏 `NavigationRail`。
- **`:player`**：Media3 ExoPlayer 1.8.0（HLS/DASH/OkHttp）+ NextLib FFmpeg 软解（`libetkn_media3ext.so`）+ `ass-media:0.5.1`（libass + 内置思源黑体 `NotoSansSC-Regular.otf`）+ PGS 图形字幕 + 蓝光 `.iso` 原盘（`libetkn_bluray.so`）+ 115 302 跨源 403 自动重拉 + 弹幕 Canvas + AI 实时字幕翻译 + 彩色片头片尾跳过 + 横屏手势与黑边裁切 + 原生画中画（PiP）+ 实时解码诊断 HUD。
- **`:app`**：完整 8 大业务域（Auth、Home、Library + 照片库、Detail + 人物与维护、Music + 后台 `MediaSessionService`、Discover + 云盘/PT 转存、隔离管理后台 WebView、Settings + GitHub Releases 更新检查）。

详细 96 文件对照表见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 本地构建与验证

```bash
export JAVA_HOME="D:/CDriveData/hbq/Android/toolchain/jdk/jdk-21.0.2"
export ANDROID_HOME="D:/CDriveData/hbq/Android/toolchain/android-sdk"

./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug assembleRelease
```

### Release 签名配置（可选）

设置环境变量 `OSM_ANDROID_SIGNING_PROPERTIES` 指向包含以下键的 properties 文件即可签发正式签名 APK：

```properties
storeFile=/path/to/osm-android-release.jks
storePassword=...
keyAlias=osm-android
keyPassword=...
```

# AGENTS.md — OSM Android Engineering Guidelines

## Repository Identity
- **Application ID / Namespace**: `com.onestopmedia.osm.android`
- **SDK Targets**: `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`
- **Modules**: `:core`, `:designsystem`, `:player`, `:app`

## Non-Negotiable Security & Playback Invariants
1. **Default HTTPS & Strict Same-Origin Redirects**:
   - Auth, API, SSE, and WebBridge MUST keep `followRedirects(false)` and allow redirects ONLY when `OsmUrlNormalizer.isTrustedSameOriginRedirect` returns true.
   - Cleartext HTTP is permitted only when explicitly opted in by the user on login (with public-host warning).
2. **Third-Party / External `.iso` Token Isolation**:
   - Never attach `X-Emby-Token`, `X-Emby-Authorization`, `Authorization`, or `Cookie` to cross-origin redirects, CDN links, or external `.iso` URLs. Always send the unified `User-Agent`.
3. **115 302 403 Auto-Recovery**:
   - Preserve `OsmDirectLinkRecovery` (401/403/410 on cross-origin direct-play media URLs, max 2 retries per 30s window, 300ms/800ms backoff, reset after 10s stable playback).
4. **JNI Symbol Compatibility**:
   - Do NOT rename `xyz.etkn.tv.BlurayNative`, `xyz.etkn.tv.BlurayInput`, or `io.github.anilbeesetti.nextlib.media3ext.ffdecoder.*` unless rebuilding `libetkn_bluray.so` and `libetkn_media3ext.so` from C/C++ sources.
5. **Account Partitioning & Atomic Switching**:
   - Always validate `/api/tv/Users/Me` before switching `activeSession` and bumping `sessionNonce`.
   - Search history, per-season audio lock, image cache keys (no tokens!), and local player prefs must remain strictly partitioned by `(serverEntry, userId)`.
6. **Isolated Admin WebBridge**:
   - Always clear `CookieManager` & `WebStorage` before exchanging `/api/tv/auth/browser-session`; fail closed on issuance error and enforce same-origin navigation in `WebViewClient`.

## Verification Commands
```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
```

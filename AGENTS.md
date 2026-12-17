# AGENTS.md

Guidelines for AI coding agents working on `netease-ios`.

## Project Overview

`netease-ios` is an Android utility (**Kotlin + Jetpack Compose, Material 3**) for official NetEase Android games, offering two engines:

1. **代理模式 (Local MPay Proxy Engine, default tab)** — Launches unmodified official NetEase games via their exported `UniDeepLinkActivity` with `CHANNEL_MAIN_HOST=http://127.0.0.1:<port>&ENABLE_IP_V6=0` pointing at a local foreground-service HTTP proxy (`MpayProxyService` + `MpayProxyServer`). Supports:
   - **安卓官服 (`src_client_type = 1`, default) ↔ iOS 官服 (`src_client_type = 2`)** login and live same-account switching without deleting the account or re-entering credentials, plus permanent in-game QR login.
   - **9 third-party Android channels** (`4399com`, `bilibili_sdk`, `huawei`, `honor_sdk`, `nearme_vivo`, `oppo`, `myapp`, `myapp_qq`, `uc_platform`), where tapping in-game QR login automatically exchanges and injects the logged-in channel session.
2. **经典模式 (Classic GM Bridge Engine, fallback tab)** — Original single-pass iOS-only (`src_client_type = 2`) preparation via UniSDK (`GMWebviewActivity`) and MPay (`loadMpaySession`).

- **Application ID / Namespace**: `me.naptila.neteaseios`
- **SDK**: `minSdk = 28`, `compileSdk = 37`, `targetSdk = 37`
- **Toolchain**: AGP `9.5.1`, Gradle `9.6.0` (Daemon JVM `25`), Kotlin `2.2.10`, Compose BOM `2026.02.01`
- **Tests**: Unit and instrumented test suites are intentionally omitted. Do not re-add `app/src/test`, `app/src/androidTest`, or test dependencies unless explicitly requested.

## Source Layout

- `app/src/main/assets/channel_catalog.json` - Bundled fallback per-game channel metadata catalog (49 games with semantic app `version`, dedicated numeric `config_version` for silent hot-updates, `updated_at`, `changelog`; `xiaomi_app` excluded, no `name` fields, no `log_key` secrets). Synced from GitHub Contents API (`api.github.com/repos/Naptila/netease-ios/contents/app/src/main/assets/channel_catalog.json?ref=main`) with `raw.githubusercontent.com` and `https://dl.naptila.cc/netease-ios/channel_catalog.json` as fallbacks.
- `app/src/main/res/drawable/` & `drawable-nodpi/` - Adaptive app icons plus official brand icons (`ic_brand_android/apple/bilibili/huawei/honor/vivo/oppo/wechat/qq.xml` and `ic_brand_4399/uc.png`).
- `app/src/main/java/me/naptila/neteaseios/`
  - `MainActivity.kt` - Hosts `BridgeUiState`, coordinates both Local Proxy (`MpayProxyService`, channel auth flows) and Classic GM Bridge (`MpayBridgeSession`, SAF `ACTION_OPEN_DOCUMENT_TREE`), and persists preferences (`netease_mpay_bridge`).
  - `bridge/` - Classic GM Bridge engine (keep untouched unless changing Classic Mode):
    - `BridgeProtocol.kt` - `GameSpec`, MPay protocol constants, and package/UID/`game_id` validation.
    - `GameTarget.kt` - Installed launcher app enumeration, `LruCache` app icon loader, and target path/URI helpers.
    - `SeedStorage.kt` - Manual dual-mode seed writer (`STANDARD` via `.widget_file_provider`, `SAF_MEDIA` via SAF `Android/media`), per-game preferences (`seed_mode_<pkg>`, `seed_non_empty_token_<pkg>`, `seed_is_remember_<pkg>`), pre-launch readiness checks, primary-storage path resolution, and temp-file cleanup.
    - `MpayBridgeSession.kt` - Single-pass `127.0.0.1:0` HTTP server (`/page`, `/prepare`, `/submitted`, `/failed`), `GMWebviewActivity` launcher, seed lifecycle, and callback status handling.
    - `BridgePage.kt` - Self-contained HTML/JS bridge page rendered inside `GMWebviewActivity` (`gameContextInfo` -> `/prepare` -> `loadMpaySession` -> `/submitted` or `/failed`).
    - `HttpRequest.kt` - Bounded HTTP/1.1 parser (8 KB header limit, 4 KB body limit).
  - `proxy/` - Local MPay Proxy engine:
    - `MpayProxyConfig.kt` - `ProxyDebugFlags.ENABLE_DEBUG_SETTINGS` (compile-time switch, MUST stay `false` for releases), `ProxyTargetMode` (`OfficialAndroid`, `OfficialIos`, `Channel`), `ActiveProxyTarget`, `ProxyRuntimeState`.
    - `MpayProxyServer.kt` - Loopback `127.0.0.1` HTTP/1.1 proxy forwarding to `https://service.mkey.163.com` (config/login_methods QR patching, legacy MPay `5.6.0` iOS fallback via `ad_platform_list` + `modules.login.force_use_platform = 2` on `/config` when `OfficialIos`, `cv=c3.15.0` rewrite on `/api/qrcode/create_login`, armed channel QR bridge, and official `src_client_type` + optional QR `is_from_ticket_login` rewriting).
    - `MpayProxyService.kt` - Foreground `dataSync` service with `PARTIAL_WAKE_LOCK`, optional floating overlay hosting (`proxy_floating_overlay`), live target hot-swap (`updateTargetIfRunning`), and `DeepLinkLauncher`.
    - `ProxyFloatingOverlay.kt` - Lightweight native-View `WindowManager` overlays (`ProxyFloatingOverlay` for Proxy Mode with brand icon pill, quick Android/iOS + logged-in channel switching, and stop action; `ClassicPrepareOverlay` temporary pill shown only during Classic Mode prepare pass).
    - `AppManifestInspector.kt` - Dynamically reads target APK `AndroidManifest.xml` (`UniDeepLinkActivity` intent-filter URI, `usesCleartextTraffic`) and `assets/ntunisdk_common_data` / `netease_data` (`JF_GAMEID`) via `createPackageContext`.
    - `ProxyLog.kt` - In-memory rolling 150-line `StateFlow<List<String>>` diagnostic log.
  - `channel/` - Multi-channel authentication & session refresh subsystem:
    - `ChannelModels.kt` - `ChannelAuthKind`, `ChannelType` (9 channels), `ChannelConfig`, `ChannelSession`, `ChannelSubAccount`, `Qr*`/`Uc*` models.
    - `GameChannelCatalog.kt` - Loads bundled `assets/channel_catalog.json` or newer cached `filesDir/channel_catalog_cloud.json` (by numeric `config_version`), silently checks GitHub Contents API (`Accept: application/vnd.github.raw+json`, with base64 envelope fallback) -> GitHub Raw -> `dl.naptila.cc` on every startup and atomically overwrites local cache when `remote.config_version > local.config_version`. Also provides `checkAppUpdate` (GitHub Releases `/releases/latest` for version/URL, catalog semantic `version` fallback, always reading `changelog` from `channel_catalog.json` rather than GitHub Release body) to show the manual-click GitHub update dialog when a newer APK is published.
    - `ChannelStore.kt` - Persists channel credentials, device states, sub-account selections, and overrides in `netease_channel_creds` `SharedPreferences`.
    - `ChannelSessionManager.kt` - Unified facade dispatching `prepareSession`, `startQr`, `pollQr`, and `cancelQr`.
    - `net/ChannelHttp.kt` - Shared HTTP, MD5/HMAC/AES/RSA crypto, query/form, and cookie utilities.
    - `net/QrBitmapGenerator.kt` - Pure-Kotlin QR code renderer (Versions 1–14) and Base64 PNG decoder.
    - `ui/ChannelWebLoginActivity.kt` - In-app WebView login (`exported="false"`) for 4399, VIVO, MyApp QQ, OPPO (`HeytapNativeApi` JS bridge + popup WebView), and Huawei/Honor same-device web QR login.
    - `provider/` - One self-contained provider per channel: `M4399ChannelProvider.kt`, `BilibiliChannelProvider.kt`, `HuaweiChannelProvider.kt`, `HonorChannelProvider.kt`, `VivoChannelProvider.kt`, `OppoChannelProvider.kt`, `MyAppWeChatChannelProvider.kt`, `MyAppQqChannelProvider.kt`, `UcChannelProvider.kt`.
  - `ui/` - Compose Material 3 presentation layer:
    - `BridgeScreen.kt` - Main screen, app picker dialog, status banner, `代理模式` / `经典模式` tab switcher, and Classic Mode `PrepareIosCard`.
    - `ProxyEngineCard.kt` - Proxy Mode UI: official 2-column mode selector (`安卓官服` 1st, `iOS 官服` 2nd), 3-column channel icon grid + `ChannelDetailBar` (with VIVO/OPPO sub-account chips), launch/stop/force-stop controls, and debug-gated deeplink/log panel.
    - `ChannelAuthDialogs.kt` - QR login dialog, UC SMS + multi-account dialog, and debug-only channel config editor dialog.
    - `AppIcons.kt` - Custom Compose `ImageVector` icons (no `material-icons-extended` dependency).
    - `theme/` - Material 3 light/dark color schemes and typography.
- `.github/workflows/release.yml` - Tag-triggered Release APK build and GitHub Release workflow.

## Architecture & Security Invariants

1. **Credential Hygiene & Backup Exclusions**
   - Never log passwords, SMS OTPs, cookies, active MPay/channel tokens, or account UIDs in `ProxyLog` or logcat.
   - Keep both `netease_mpay_bridge.xml` and `netease_channel_creds.xml` excluded in `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml`.
   - Do NOT set `FLAG_SECURE` on `MainActivity` (screen capture/recording must remain allowed, and the UI displays no credentials).
   - Never embed `log_key` secrets in `assets/channel_catalog.json`.
   - **Classic Mode seed token strategy**: Default seed `"token"` MUST remain `""` (`nonEmptyToken = false`) so games like Sky and Identity V pass `!= null` in `LoginStore` while `TextUtils.isEmpty("")` blocks network validation locally (preventing server `1311` `LOGOUT_DEVICE` store wipes). Only send `"token": "0"` when the per-game `nonEmptyToken` toggle is enabled (e.g. Onmyoji `2.8.94+`). Always zero byte buffers (`bytes.fill(0)`, `request.body.fill(0)`) in `finally` blocks.

2. **Loopback Servers & Lifecycle Hardening**
   - Both `MpayBridgeSession` (port `0`) and `MpayProxyServer` (preferred `18439`, fallback `0`) MUST bind `ServerSocket` exclusively to `127.0.0.1` and reject non-loopback peers (`isLoopbackAddress`).
   - `MpayBridgeSession` must keep strict `Host`, `Origin` (when present), and 24-byte hex nonce prefix (`/bridge/<nonce>/`) verification.
   - Keep `android:configChanges="keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize"` on `MainActivity` so switching to landscape games does not destroy active sessions.
   - Keep `ChannelWebLoginActivity` and `MpayProxyService` set to `android:exported="false"`.

3. **Proxy Engine Protocol Rules**
   - **Manual QR trigger only**: `DeepLinkLauncher` MUST only append `CHANNEL_MAIN_HOST` and `ENABLE_IP_V6=0` (do NOT append `LOGIN_STYLE=2&AUTH_CHANNEL=qrcode` so users manually tap QR login in-game).
   - **Permanent QR entry & `cv` rewrite**: `MpayProxyServer` patches `/mpay/games/*/config` (both flat `modules["login.qrcode"]` and nested `modules.login.qrcode`) and `/mpay/games/*/login_methods` (`type = 17`; pinned to index 0 when a channel is armed), and rewrites `cv=c3.15.0` on forwarded `/api/qrcode/create_login` requests so real QR login opens on mobile clients.
   - **Same-account live platform switching (`OfficialAndroid` / `OfficialIos`) & legacy MPay compatibility**: Patch `user.pc_ext_info` (`src_client_type = 1` or `2`, `is_remember = false`, and `is_from_ticket_login = true` for direct logins or when `persistQrLogin` is enabled on `/api/users/login/qrcode/exchange_token`) on HTTP 200/201 JSON responses containing an official NetEase `user` object (`login_channel` blank / `"netease"` / `"external_netease"`). **Do NOT require `user.id` to be non-blank** — `GET /mpay/games/.../devices/.../users/<uid>` omits `user.id` from the JSON body while still carrying `login_channel` / `login_type`. For legacy MPay builds (e.g. `5.6.0` in `com.netease.yysbwp`) that discard `src_client_type` whenever `login_channel == "netease"`, `patchConfig` also injects `ad_platform_list` (`Build.ID` / `ro.build.id` / `"unknown"` -> `"MuMu"`) and `modules.login.force_use_platform = 2` when `OfficialIos` is active. Non-sticky `is_remember = false` ensures direct non-proxy cold starts safely revert to Android without losing login state.
   - **Single-packet responses & redirects**: Write HTTP status/headers/body in a single buffer with `Connection: close`, force `Accept-Encoding: identity` upstream, and preserve upstream `Location` headers on 3xx responses.

4. **Classic Mode Scope & Transport Rules**
   - Classic Mode stays strictly iOS-only (`IOS_CLIENT_TYPE = 2`, `DEFAULT_LOGIN_TYPE = 1`); never add per-game hardcoding or app-picker pre-filtering. Read `game_id` dynamically from `gameContextInfo` during `/prepare`.
   - Manual transport & compatibility toggles (`STANDARD` vs `SAF_MEDIA`, `nonEmptyToken`, `rememberAccount`) with no auto-fallback; SAF grants restricted to `com.android.externalstorage.documents` (`primary:Android/media` or `primary:Android/media/<pkg>`); delete only recorded `ntes_mpay_<32hex>.tmp` URIs; pass resolved primary-storage filesystem paths (never `content://` or hardcoded `/storage/emulated/0`).
   - Only treat explicit `errCode == 0` as SDK-confirmed (`submitted`); treat missing callbacks as `unconfirmed`.

5. **UX & Implementation Guardrails**
   - **No debug UI in normal builds**: Manual channel config editing, deeplink overrides, and live proxy logs MUST stay gated behind `ProxyDebugFlags.ENABLE_DEBUG_SETTINGS` (`false` by default; toggled in source code only).
   - **No OEM battery-optimization jump button**: Do not add `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` or clickable OEM battery-whitelist jump buttons (OEM paths vary too much); keep battery guidance as a text reminder, alongside the optional standard-Android `SYSTEM_ALERT_WINDOW` floating overlay toggle (`悬浮窗防冻结`).
   - **Clean user-facing copy**: Keep tab names short (`代理模式`, `经典模式`), official mode names simple (`安卓官服` 1st / default, `iOS 官服` 2nd), and avoid exposing internal protocol jargon in UI labels or `README.md`.
   - **Stale account popup warning (Classic Mode)**: Preserve the warning instructing users to close an already-open account-switcher popup via top-right `×` and reopen it before logging in.
   - **Compose icon state**: In `AsyncGameAppAvatar`, keep `remember(packageName) { mutableStateOf(cachedIcon) }` + `LaunchedEffect(packageName, cachedIcon)`. Do not replace with `produceState`.
   - **HTTP header splitting**: In `bridge/HttpRequest.kt`, keep `.removeSuffix("\r\n\r\n").split("\r\n")`.

## Build & Repository Conventions

- Build commands: `./gradlew assembleDebug` and `./gradlew assembleRelease` (uses JDK `25` per `gradle/gradle-daemon-jvm.properties`).
- Keep AGP 9.5 DSL conventions in `app/build.gradle.kts` (`compileSdk { version = release(37) }`, `optimization { enable = false }` on `release` to prevent R8 Compose/Coroutines stripping crashes, and optional `APP_VERSION_*` / `RELEASE_STORE_*` env vars for CI releases).
- Keep dependencies minimal (`gradle/libs.versions.toml` only unless strictly necessary).
- `README.md` should stay a user-facing usage tutorial only (no internal mechanism/protocol breakdown).
- `tmp/` is gitignored local scratch/handoff space; never stage or reference files under `tmp/`.

# AGENTS.md

Guidelines for AI coding agents working on `netease-ios`.

## Project Overview

`netease-ios` is an Android utility (**Kotlin + Jetpack Compose, Material 3**) for official NetEase Android games, offering two engines:

1. **代理模式 (Local MPay Proxy Engine, default tab)** — Launches unmodified official NetEase games via their exported `UniDeepLinkActivity` with `CHANNEL_MAIN_HOST=http://127.0.0.1:<port>&ENABLE_IP_V6=0` pointing at a local foreground-service HTTP proxy (`MpayProxyService` + `MpayProxyServer`). Supports:
   - **安卓官服 (`src_client_type = 1`, default) ↔ iOS 官服 (`src_client_type = 2`)** login and live same-account switching without deleting the account or re-entering credentials, plus permanent in-game QR login, mobile-linked Apple ID login, and in-game Apple web login (`type = 22`).
   - **16 channels** (`apple` and `ios_qq` first in the grid for catalog-enabled games, plus 14 third-party Android channels: `4399com`, `bilibili_sdk`, `huawei`, `honor_sdk`, `nearme_vivo`, `oppo`, `myapp`, `myapp_qq`, `uc_platform`, `baidu`, `iaround`, `m233`, `guopan`, `kuaishou_new`) with **multi-account management** per game/channel, where tapping in-game QR login automatically exchanges and injects the active account session (for `apple` and `ios_qq`, directly injecting raw MPay token + `login_channel = "netease"` + `login_type = 22` / `10` + `src_client_type = 2`).
2. **经典模式 (Classic GM Bridge Engine, fallback tab)** — Original single-pass iOS-only (`src_client_type = 2`) preparation via UniSDK (`GMWebviewActivity`) and MPay (`loadMpaySession`).

- **Application ID / Namespace**: `me.naptila.neteaseios`
- **SDK**: `minSdk = 28`, `compileSdk = 37`, `targetSdk = 37`
- **Toolchain**: AGP `9.5.1`, Gradle `9.6.0` (Daemon JVM `25`), Kotlin `2.2.10`, Compose BOM `2026.02.01`
- **Tests**: Unit and instrumented test suites are intentionally omitted. Do not re-add `app/src/test`, `app/src/androidTest`, or test dependencies unless explicitly requested.

## Source Layout

- `gradle.properties` - Holds `app.version` as the single source of truth for the semantic app version.
- `CHANGELOG.md` - Single source of truth for per-version release history (`## vX.Y.Z (YYYY-MM-DD)` sections); synced automatically into `channel_catalog.json` during builds (`:app:syncCatalogMetadata`) and extracted by `.github/workflows/release.yml` as the GitHub Release body.
- `app/src/main/assets/channel_catalog.json` - Bundled fallback per-game channel metadata catalog (49 games; pure `snake_case` schema including unified `package_name` across all channels; `version`, `mirror_url` (`https://dl.naptila.cc/netease-ios-v<version>.apk`), `updated_at`, and `changelog` auto-synced from `gradle.properties` + `CHANGELOG.md`; dedicated numeric `config_version` for silent hot-updates plus `min_app_version` for update enforcement; `xiaomi_app` excluded, no `name` fields, no `log_key` secrets). Synced from GitHub Contents API (`api.github.com/repos/Naptila/netease-ios/contents/app/src/main/assets/channel_catalog.json?ref=main`) with `raw.githubusercontent.com` and `https://dl.naptila.cc/netease-ios/channel_catalog.json` as fallbacks.
- `app/src/main/res/drawable/` & `drawable-nodpi/` - Adaptive app icons plus official brand icons (`ic_brand_android/apple/bilibili/huawei/honor/vivo/oppo/wechat/qq/baidu/kuaishou.xml` and `ic_brand_4399/uc/ewan/233/guopan.png`).
- `app/src/main/java/me/naptila/neteaseios/`
  - `MainActivity.kt` - Thin lifecycle shell hosting `BridgeUiState`, registering `ActivityResultContracts`, observing `MpayProxyService.runtimeState`, and wiring `ProxyChannelController` + `ClassicBridgeController` to `BridgeScreen` and `MainModalDialogs`.
  - `MainPreferences.kt` - Typed persistence and state hydration helper for `netease_mpay_bridge` `SharedPreferences`.
  - `bridge/` - Classic GM Bridge engine (keep core protocol/storage files untouched unless changing Classic Mode):
    - `ClassicBridgeController.kt` - Orchestrates Classic Mode SAF directory grants, `MpayBridgeSession` launch, `ClassicPrepareOverlay`, and classic compatibility toggles.
    - `ClassicPrepareOverlay.kt` - Temporary native-View `WindowManager` pill shown only during Classic Mode's prepare pass.
    - `BridgeProtocol.kt` - `GameSpec`, MPay protocol constants, and package/UID/`game_id` validation.
    - `GameTarget.kt` - Installed launcher app enumeration, `LruCache` app icon loader, and target path/URI helpers.
    - `SeedStorage.kt` - Manual dual-mode seed writer (`STANDARD` via `.widget_file_provider`, `SAF_MEDIA` via SAF `Android/media`), per-game preferences (`seed_mode_<pkg>`, `seed_non_empty_token_<pkg>`, `seed_is_remember_<pkg>`), pre-launch readiness checks, primary-storage path resolution, and temp-file cleanup.
    - `MpayBridgeSession.kt` - Single-pass `127.0.0.1:0` HTTP server (`/page`, `/prepare`, `/submitted`, `/failed`), `GMWebviewActivity` launcher, seed lifecycle, and callback status handling.
    - `BridgePage.kt` - Self-contained HTML/JS bridge page rendered inside `GMWebviewActivity` (`gameContextInfo` -> `/prepare` -> `loadMpaySession` -> `/submitted` or `/failed`).
    - `HttpRequest.kt` - Bounded HTTP/1.1 parser (8 KB header limit, 4 KB body limit).
  - `proxy/` - Local MPay Proxy engine:
    - `ProxyChannelController.kt` - Orchestrates Proxy Mode selection, channel auth & multi-account switching/removal, sub-account switching, overlay permission flow, deeplink overrides, proxy start/stop, and silent catalog/update checks.
    - `MpayProxyConfig.kt` - `ProxyDebugFlags.ENABLE_DEBUG_SETTINGS` (compile-time switch, MUST stay `false` for releases), `ProxyTargetMode` (`OfficialAndroid`, `OfficialIos`, `Channel`), `ActiveProxyTarget`, `ProxyRuntimeState` (including `accountRevision`).
    - `MpayProxyServer.kt` - Loopback `127.0.0.1` HTTP/1.1 proxy server declaring the route table (`proxyRouter { get / post / route / group / beforeForward / afterForward }`) and lifecycle (`ServerSocket` accept loop, armed channel QR interception, upstream forwarding to `https://service.mkey.163.com`).
    - `ProxyHttpRouter.kt` - Zero-dependency declarative Kotlin HTTP routing DSL (`ProxyRouter`, `PathMatcher`, `MutableForwardRequest`) and loopback HTTP/1.1 transport (`ProxyHttpTransport` request parser, chunked reader, `Accept-Encoding: identity` upstream forwarder preserving `Location`, single-packet `Connection: close` writer).
    - `MpayResponsePatchers.kt` - MPay protocol builders and JSON response patchers (config/login_methods QR patching + `type = 22` Apple web login injection in `OfficialIos`, legacy MPay `< 5.10` iOS fallback via `ad_platform_list` + `modules.login.force_use_platform = 2` on `/config` when `OfficialIos` or `ChannelType.APPLE`, armed channel / `ChannelType.APPLE` raw MPay token `src_client_type = 2` exchange payloads, non-destructive Android MPay field backfill on real 3rd-party channel QR `exchange_token` responses, and official `src_client_type` + optional QR `is_from_ticket_login` rewriting).
    - `MpayProxyService.kt` - Foreground `dataSync` service with `PARTIAL_WAKE_LOCK`, optional floating overlay hosting (`proxy_floating_overlay`), live mode & channel-account hot-swap (`updateTargetIfRunning`, `switchAccountFromOverlay`), and `DeepLinkLauncher`.
    - `ProxyFloatingOverlay.kt` - Lightweight native-View `WindowManager` overlay for Proxy Mode with brand icon pill (`BrandVisuals`), quick Android/iOS + logged-in channel switching, collapsible orientation-aware `MaxHeightScrollView` multi-account switcher, and stop action.
    - `AppManifestInspector.kt` - Dynamically reads target APK `AndroidManifest.xml` (`UniDeepLinkActivity` intent-filter URI, `usesCleartextTraffic`) and `assets/ntunisdk_common_data` / `netease_data` (`JF_GAMEID`) via `createPackageContext`.
    - `ProxyLog.kt` - In-memory rolling 150-line `StateFlow<List<String>>` diagnostic log.
  - `channel/` - Multi-channel authentication & session refresh subsystem:
    - `ChannelModels.kt` - `ChannelAuthKind`, `ChannelType` (16 channels, `APPLE` and `IOS_QQ` first), `ChannelConfig` (canonical `snake_case` keys + `normalizeKey` compatibility mapping for legacy locally saved custom overrides), `ChannelSession`, `ChannelSubAccount`, `ChannelSavedAccount`, `ChannelAccountSummary`, `Qr*`/`Sms*` models.
    - `BrandVisuals.kt` - Pure-Android ARGB/Drawable single source of truth for official & channel brand icons/accents shared by Compose UI and `ProxyFloatingOverlay`.
    - `GameChannelCatalog.kt` - Loads bundled `assets/channel_catalog.json` or newer cached `filesDir/channel_catalog_cloud.json` (by numeric `config_version`), silently checks GitHub Contents API (`Accept: application/vnd.github.raw+json`, with base64 envelope fallback) -> GitHub Raw -> `dl.naptila.cc` on every startup (reading `User-Agent` version dynamically from `PackageManager`) and atomically overwrites local cache when `remote.config_version > local.config_version`. Also provides `checkAppUpdate` (GitHub Releases `/releases/latest` for version/URL, catalog semantic `version` fallback, always reading `changelog` from `channel_catalog.json` rather than GitHub Release body, plus `min_app_version` forced-update detection and `mirror_url` download link) to drive the update dialog.
    - `ChannelStore.kt` - Multi-account credential store (`accts_<gameKey>_<channel>` with automatic atomic migration from legacy single-account `cred_<gameKey>_<channel>`), per-account `loadCredJsonForAccount` lookup, active account switching/removal, device states, and custom config overrides in `netease_channel_creds` `SharedPreferences`.
    - `ChannelSessionManager.kt` - Unified facade dispatching `prepareSession`, `startQr`, `pollQr`, `cancelQr`, `sendSms`, and `loginBySms`.
    - `net/ChannelCrypto.kt` - Shared MD5/SHA-256/HMAC-SHA256, AES-128-CBC/ECB, XXTEA, RSA PKCS#1 v1.5, random, and hex crypto utilities.
    - `net/ChannelHttp.kt` - Shared HTTP (`requestRaw`/`request`), gzip decompression, query/form, cookie, and XML utilities.
    - `net/QrBitmapGenerator.kt` - Pure-Kotlin QR code renderer (Versions 1–14) and Base64 PNG decoder.
    - `ui/ChannelWebLoginActivity.kt` - In-app WebView login (`exported="false"`) for Apple ID (`NeteaseMpayJSBridge` JSBridge shim capturing NetEase MPay `onUserLogin`/`onVerify` user JSON), 4399, VIVO, MyApp QQ, OPPO (`HeytapNativeApi` JS bridge + popup WebView), Baidu (Passport H5 cookie capture), 快手 (`<pkg>://login/result` OAuth `code` intercept), and Huawei/Honor same-device web QR login; clears WebView cookies & `WebStorage` before loading fresh sessions (`EXTRA_FRESH_SESSION`) so adding additional accounts never silently re-auths the previous account.
    - `provider/` - One self-contained provider per channel plus shared `GuopanBridge.kt` (`partner.guopan.cn` third-party login & realname sync): `AppleChannelProvider.kt`, `QQChannelProvider.kt`, `M4399ChannelProvider.kt`, `BilibiliChannelProvider.kt`, `HuaweiChannelProvider.kt`, `HonorChannelProvider.kt`, `VivoChannelProvider.kt`, `OppoChannelProvider.kt`, `MyAppWeChatChannelProvider.kt`, `MyAppQqChannelProvider.kt`, `UcChannelProvider.kt`, `BaiduChannelProvider.kt`, `EwanChannelProvider.kt`, `M233ChannelProvider.kt`, `GuopanChannelProvider.kt`, `KuaishouChannelProvider.kt`.
  - `ui/` - Compose Material 3 presentation layer:
    - `BridgeScreen.kt` - Main screen scaffold with responsive breakpoints (`< 600dp` phone, `600–699dp` medium centered, `>= 700dp` compact two-row header + two-column Proxy Mode workspace) and `safeDrawingPadding()`, status banner, centered `StatusPill`s, and `代理模式` / `经典模式` tab switcher.
    - `AppIcons.kt` - Custom Compose `ImageVector` icons (no `material-icons-extended` dependency).
    - `panel/` - Mode panels & cards:
      - `ProxyEngineCard.kt` - Proxy Mode orchestrator (`twoColumn` layout) and `ProxyControlCard` (`代理与登录`, official Android/iOS selector, `记住账号`, `悬浮窗防冻结`, launch/stop/force-stop controls).
      - `ProxyChannelPanel.kt` - `ProxyChannelsCard` (3-column channel grid) and `ChannelDetailBar` (collapsed-by-default expandable multi-account selector with per-account remove confirmation and VIVO/OPPO/Guopan sub-account chips).
      - `ProxyDebugCard.kt` - Debug-gated deeplink override and live proxy log card.
      - `ClassicBridgeCard.kt` - Classic Mode `PrepareIosCard` and transport/compatibility toggle controls.
    - `dialog/` - Width-capped modal dialogs:
      - `MainDialogs.kt` - Modal dialog host (`MainModalDialogs`), first-launch anti-theft security notice dialog (`SecurityNoticeDialog`), and app update dialog.
      - `ChannelAuthDialogs.kt` - Scrollable QR login dialog, unified SMS + multi-account + slider captcha dialog (UC / Ewan / Guopan / M233, with per-channel in-memory `SmsCooldownStore` preserving resend countdown across dialog dismissal), and debug-only channel config editor dialog.
      - `InstalledAppPickerDialog.kt` - Installed app picker dialog and `AsyncGameAppAvatar`.
    - `theme/` - Material 3 light/dark color schemes and typography.
- `.github/workflows/release.yml` - Tag-triggered Release APK build, GitHub Release publish, optional Cloudflare R2 mirror upload (`netease-ios-<tag>.apk`, `.sha256`, `netease-ios/channel_catalog.json` via pre-installed `aws` CLI with `AWS_REQUEST_CHECKSUM_CALCULATION=when_required`), and optional Cloudflare cache purge for APK, `.sha256`, and `channel_catalog.json` (derives `APP_VERSION_NAME` from git tag, lets Gradle derive monotonic semver `versionCode`, and extracts matching release notes from `CHANGELOG.md`).
- `.github/workflows/sync-catalog-r2.yml` - Lightweight workflow syncing `app/src/main/assets/channel_catalog.json` to Cloudflare R2 (`netease-ios/channel_catalog.json`) with optional Cloudflare single-URL cache purge on `main` catalog edits or manual `workflow_dispatch`.

## Architecture & Security Invariants

1. **Credential Hygiene & Backup Exclusions**
   - Never log passwords, SMS OTPs, cookies, active MPay/channel tokens, or account UIDs in `ProxyLog` or logcat.
   - Keep both `netease_mpay_bridge.xml` and `netease_channel_creds.xml` excluded in `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml`.
   - Do NOT set `FLAG_SECURE` on `MainActivity` (screen capture/recording must remain allowed, and the UI displays no credentials).
   - Never embed `log_key` secrets in `assets/channel_catalog.json`.
   - **Multi-account storage & backward compatibility**: Keep `ChannelStore.loadBucket` migrating legacy `cred_<gameKey>_<channel>` entries atomically into `accts_<gameKey>_<channel>` without data loss, and keep providers using `loadCredJsonForAccount` during login so new accounts never inherit another account's `udid` or refresh tokens.
   - **Classic Mode seed token strategy**: Default seed `"token"` MUST remain `""` (`nonEmptyToken = false`) so games like Sky and Identity V pass `!= null` in `LoginStore` while `TextUtils.isEmpty("")` blocks network validation locally (preventing server `1311` `LOGOUT_DEVICE` store wipes). Only send `"token": "0"` when the per-game `nonEmptyToken` toggle is enabled (e.g. Onmyoji `2.8.94+`). Always zero byte buffers (`bytes.fill(0)`, `request.body.fill(0)`) in `finally` blocks.

2. **Loopback Servers & Lifecycle Hardening**
   - Both `MpayBridgeSession` (port `0`) and `MpayProxyServer` (preferred `18439`, fallback `0`) MUST bind `ServerSocket` exclusively to `127.0.0.1` and reject non-loopback peers (`isLoopbackAddress`).
   - `MpayBridgeSession` must keep strict `Host`, `Origin` (when present), and 24-byte hex nonce prefix (`/bridge/<nonce>/`) verification.
   - Keep `android:configChanges="keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize"` on `MainActivity` so switching to landscape games does not destroy active sessions.
   - Keep `ChannelWebLoginActivity` and `MpayProxyService` set to `android:exported="false"`.

3. **Proxy Engine Protocol Rules**
   - **Manual QR trigger only**: `DeepLinkLauncher` MUST only append `CHANNEL_MAIN_HOST` and `ENABLE_IP_V6=0` (do NOT append `LOGIN_STYLE=2&AUTH_CHANNEL=qrcode` so users manually tap QR login in-game).
   - **Permanent QR entry & `cv` / per-game `qr_code_params` rewrite**: `MpayProxyServer` patches `/mpay/games/*/config` (both flat `modules["login.qrcode"]` and nested `modules.login.qrcode`) and `/mpay/games/*/login_methods` (`type = 17`; pinned to index 0 when a channel is armed). On forwarded `/api/qrcode/create_login` requests, it applies per-game `qr_code_params` from `channel_catalog.json` when configured (e.g. `g37` Onmyoji uses `cv=a5.21.0`, `app_channel=netease.mumumnqmacos_cps_dev`, `qrcode_channel_type=3`), and falls back to `cv=c3.15.0` for all other games.
   - **Same-account live platform switching (`OfficialAndroid` / `OfficialIos`), Apple ID login & legacy MPay compatibility**: Patch `user.pc_ext_info` (`src_client_type = 1` or `2`, `is_remember = false`, and `is_from_ticket_login = true` for direct logins or when `persistQrLogin` is enabled on `/api/users/login/qrcode/exchange_token`) on HTTP 200/201 JSON responses containing an official NetEase `user` object (`login_channel` blank / `"netease"` / `"external_netease"`). **Do NOT require `user.id` to be non-blank** — `GET /mpay/games/.../devices/.../users/<uid>` omits `user.id` from the JSON body while still carrying `login_channel` / `login_type`. In `OfficialIos` mode, inject `type = 22` («通过Apple登录») into `/login_methods` and rewrite `cv` (`a*` -> `i*`, fallback `i5.19.2`) + `app_channel = app_store` on `/mpay/api/users/login/(mobile/(verify_sms|verify_one_click|finish)|apple/auth)` so SMS/one-click linked Apple ID login and in-game Apple web login both work cleanly with Android MPay's native Apple icon (`C0694z` case `22`). For catalog-enabled external `ChannelType.APPLE` (`"apple": {"enabled": true}` in `channel_catalog.json`, prioritized first in the grid), `ChannelWebLoginActivity` captures the MPay `user` JSON via `NeteaseMpayJSBridge` and `MpayProxyServer` injects the raw MPay token directly with `login_channel = "netease"`, `login_type = 22`, and `src_client_type = 2` (honoring `persistQrLogin`). For legacy MPay builds (`cv < 5.10`, e.g. `5.0.1` in `com.netease.harrypotter` and `5.6.0` in `com.netease.yysbwp`) that discard `src_client_type` whenever `login_channel == "netease"` and do not recognize `is_from_ticket_login`, `patchConfig` injects `ad_platform_list` (`Build.ID` / `ro.build.id` / `"unknown"` -> `"MuMu"`) and `modules.login.force_use_platform = 2` when `OfficialIos` or `ChannelType.APPLE` is active, while skipping official `pc_ext_info` injection on user responses (and omitting `pc_ext_info` on persisted `ChannelType.APPLE`/`IOS_QQ` exchanges) so `LoginStore` cleanup (`pc_ext_info != null && !is_remember`) does not wipe saved mobile/URS tokens into `type = 17` — keep this gated to `cv < 5.10` (with `User-Agent` `NeteaseMobileGame/*` fallback, defaulting to `false` when unknown) so modern MPay (`>= 5.10`) does not treat the phone as an emulator (`K.a()`) and hide carrier one-click login (`QuickLogin`). With `is_from_ticket_login = true` (direct logins or QR with `persistQrLogin`), modern MPay (`>= 5.10`) persists `platform = 2` and `pc_ext_info` in `LoginStore` across non-proxy launches and account-list re-selection on non-MuMu phones (`storage.store.n#a` only resets `platform` when `login.a.i().r()` is true); users revert to Android either by selecting `OfficialAndroid` in the proxy and re-tapping the account in-game, or by deleting the saved account entry in-game and logging in again.
   - **Single-packet responses & redirects**: Write HTTP status/headers/body in a single buffer with `Connection: close`, force `Accept-Encoding: identity` upstream, and preserve upstream `Location` headers on 3xx responses.

4. **Classic Mode Scope & Transport Rules**
   - Classic Mode stays strictly iOS-only (`IOS_CLIENT_TYPE = 2`, `DEFAULT_LOGIN_TYPE = 1`); never add per-game hardcoding or app-picker pre-filtering. Read `game_id` dynamically from `gameContextInfo` during `/prepare`.
   - Manual transport & compatibility toggles (`STANDARD` vs `SAF_MEDIA`, `nonEmptyToken`, `rememberAccount`) with no auto-fallback; SAF grants restricted to `com.android.externalstorage.documents` (`primary:Android/media` or `primary:Android/media/<pkg>`); delete only recorded `ntes_mpay_<32hex>.tmp` URIs; pass resolved primary-storage filesystem paths (never `content://` or hardcoded `/storage/emulated/0`).
   - Only treat explicit `errCode == 0` as SDK-confirmed (`submitted`); treat missing callbacks as `unconfirmed`.

5. **UX & Implementation Guardrails**
   - **No debug UI in normal builds**: Manual channel config editing, deeplink overrides, and live proxy logs MUST stay gated behind `ProxyDebugFlags.ENABLE_DEBUG_SETTINGS` (`false` by default; toggled in source code only).
   - **No OEM battery-optimization jump button**: Do not add `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` or clickable OEM battery-whitelist jump buttons (OEM paths vary too much); keep battery guidance as a text reminder, alongside the optional standard-Android `SYSTEM_ALERT_WINDOW` floating overlay toggle (`悬浮窗防冻结`).
   - **Clean user-facing copy & icon consistency**: Keep tab names short (`代理模式`, `经典模式`), official mode names simple (`安卓官服` 1st / default, `iOS 官服` 2nd), avoid status dots (prefer semantic icons), keep channel multi-account selectors collapsed by default, and avoid exposing internal protocol jargon in UI labels or `README.md`.
   - **Stale account popup warning (Classic Mode)**: Preserve the warning instructing users to close an already-open account-switcher popup via top-right `×` and reopen it before logging in.
   - **Compose icon state**: In `ui/dialog/InstalledAppPickerDialog.kt` (`AsyncGameAppAvatar`), keep `remember(packageName) { mutableStateOf(cachedIcon) }` + `LaunchedEffect(packageName, cachedIcon)`. Do not replace with `produceState`.
   - **HTTP header splitting**: In `bridge/HttpRequest.kt`, keep `.removeSuffix("\r\n\r\n").split("\r\n")`.

## Build & Repository Conventions

- Build commands: `./gradlew assembleDebug` and `./gradlew assembleRelease` (uses JDK `25` per `gradle/gradle-daemon-jvm.properties`).
- **Release version & changelog workflow**: Update `app.version` in `gradle.properties` and add the matching `## vX.Y.Z (YYYY-MM-DD)` section to `CHANGELOG.md`; running Gradle (`preBuild` / `:app:syncCatalogMetadata`) automatically derives monotonic `versionCode = major * 10000 + minor * 100 + patch` and syncs `version`, `mirror_url`, `updated_at`, and `changelog` into `app/src/main/assets/channel_catalog.json`. Never hardcode app versions in Kotlin source files.
- Keep AGP 9.5 DSL conventions in `app/build.gradle.kts` (`compileSdk { version = release(37) }`, `optimization { enable = false }` on `release` to prevent R8 Compose/Coroutines stripping crashes, and optional `APP_VERSION_*` / `RELEASE_STORE_*` env vars for CI releases).
- Keep dependencies minimal (`gradle/libs.versions.toml` only unless strictly necessary).
- `README.md` should stay a user-facing usage tutorial only (no internal mechanism/protocol breakdown).
- `tmp/` is gitignored local scratch/handoff space; never stage or reference files under `tmp/`.

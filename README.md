# LocalHost

**A self-hosted, on-device HTTP/HTTPS web server, local backend, and edge runtime for Android.**

LocalHost turns any Android phone or tablet (Android 7.0 / API 24 through Android 16 / targetSdk 36) into a multi-site LAN/WAN web host with zero external dependencies. Serve static websites, Single Page Applications (SPAs), local REST/JSON backends, uploaded files, real-time Server-Sent Events (SSE), Web Push notifications, and embedded Python scripts directly from folders on your device.

- **Repository:** [https://github.com/sergio-isidoro/Localhost_APP](https://github.com/sergio-isidoro/Localhost_APP)
- **Application ID:** `com.aistudio.localhost.vxqrmk`
- **Current Version:** `1.0.1` (`versionCode = 2`)

---

## Table of Contents

- [Purpose & Use Cases](#purpose--use-cases)
- [Screenshots](#screenshots)
- [Key Features](#key-features)
  - [Multi-Server & Virtual Hosting](#multi-server--virtual-hosting)
  - [TLS / HTTPS & Certificate Management](#tls--https--certificate-management)
  - [Zero-Config LAN Discovery (mDNS)](#zero-config-lan-discovery-mdns)
  - [Built-in Local Backend API (`/_api/*`)](#built-in-local-backend-api-_api)
  - [App-Ready API & Web Push (`/api/*`)](#app-ready-api--web-push-api)
  - [Embedded Pure-Kotlin Python Runtime](#embedded-pure-kotlin-python-runtime)
  - [Security & Access Controls](#security--access-controls)
  - [24/7 Background Operation & Battery Efficiency](#247-background-operation--battery-efficiency)
  - [Modern Material 3 UI & Localization](#modern-material-3-ui--localization)
- [Architecture & Project Structure](#architecture--project-structure)
- [Tech Stack & Requirements](#tech-stack--requirements)
- [Building, Signing & Releasing](#building-signing--releasing)
  - [Android Studio](#android-studio)
  - [Windows CLI (`gradlew.bat`)](#windows-cli-gradlewbat)
  - [Automated Release & GitHub Publishing (`build_and_release.bat`)](#automated-release--github-publishing-build_and_releasebat)
- [Running Tests](#running-tests)
- [Permissions Overview](#permissions-overview)

---

## Purpose & Use Cases

Modern web apps, PWAs, home-lab dashboards, and mobile prototypes often need a reliable local server with HTTPS, authentication, data persistence, and background uptime—without relying on a cloud provider or a dedicated PC/Raspberry Pi.

**LocalHost** solves this directly on Android:

- Host static sites, documentation, media libraries, or SPAs on your Wi-Fi network or over the internet (with DuckDNS + Let's Encrypt).
- Run local-first web apps and PWAs backed by portable folder-scoped auth, JSON collections, file storage, SSE live updates, and Web Push notifications.
- Prototype and execute lightweight server-side `.py` scripts on-device without Termux or external binaries.
- Share files and web interfaces instantly across devices using `.local` mDNS hostnames and built-in QR codes.
- Keep servers running reliably 24/7 with configurable watchdog alarms, boot auto-restart, and quiet-hours scheduling.

---

## Screenshots

> *Personal LAN IP addresses, DuckDNS domains, folder names, usernames, sample JSON payloads, and CA fingerprints have been redacted.*

| Traffic Monitor (Dashboard) | Server Instances |
| :---: | :---: |
| ![Traffic Monitor](docs/screenshots/01-dashboard.png) | ![Server Instances](docs/screenshots/02-servers.png) |

| Data & Logins | SSL / TLS Manager |
| :---: | :---: |
| ![Data & Logins](docs/screenshots/03-storage.png) | ![SSL / TLS Manager](docs/screenshots/04-certificates.png) |

<p align="center">
  <strong>Settings &amp; Themes</strong><br />
  <img src="docs/screenshots/05-settings.png" alt="Settings & Themes" width="49%" />
</p>

---

## Key Features

### Multi-Server & Virtual Hosting

Powered by `HttpServerEngine` (`HttpRequestParser` + `HttpResponseWriter`):

- Run multiple concurrent **HTTP** and **HTTPS** server instances on distinct ports, or share a single port using `Host` header virtual hosting and TLS **SNI** (`Server Name Indication`).
- Serve content from Android **Storage Access Framework (`SAF_TREE`)** folders or app-internal **`LOCAL_DIR`** directories.
- Full static file pipeline:
  - Automatic MIME type detection (`MimeTypes`)
  - Automatic index resolution (`index.html`)
  - Optional directory listing UI
  - `301` trailing-slash redirects for directories
  - SPA fallback routing (`spaFallback`)
  - Optional HTTP → HTTPS redirection (`httpRedirectHttps`)
  - `HTTP/1.1` keep-alive connections
  - Byte-range streaming (`Range`, `If-Range`, `206 Partial Content`, `416 Range Not Satisfiable`)
  - Conditional caching (`ETag` / `If-None-Match` / `304 Not Modified`)
  - Streaming chunked **GZIP** compression for responses between `64 KB` and `2 MB`
- Built-in concurrency cap (`Semaphore(64)` returning `503 Service Unavailable` under overload) and CRLF header-injection sanitization.

### TLS / HTTPS & Certificate Management

Supports five SSL modes (`SslMode`):

| Mode | Description |
| :--- | :--- |
| `NONE` | Plain HTTP (no TLS) |
| `SELF_SIGNED` | Automatically issued certificate signed by the on-device LocalHost CA |
| `CUSTOM_PKCS12` | User-imported `.p12` / `.pfx` keystore |
| `CUSTOM_PEM` | User-imported PEM certificate chain and private key |
| `LETS_ENCRYPT` | Automated ACMEv2 certificate issued via DuckDNS DNS-01 challenge |

- **Built-in Local Certificate Authority** (`CertificateManager`, `X509SelfSignedGenerator`): generates a per-device random CA keystore password stored in `SecureSecretStore` (AES-256-GCM backed by `AndroidKeyStore`), supports multi-SAN certificates, and exposes `/ca.crt` so client devices can easily install and trust the root CA.
- **Automated Let's Encrypt (ACMEv2) + DuckDNS** (`AcmeDuckDnsManager`): DNS-01 issuance and renewal with multi-domain support, EC P-256 PKCS#10 CSR generation, encrypted DuckDNS token storage, and proactive renewal notifications (`AcmeRenewalNotifier`).

### Zero-Config LAN Discovery (mDNS)

Built-in multicast DNS responder (`MdnsAdvertiser`) broadcasts configured `.local` hostnames directly on the LAN:

- Supports both **IPv4 (`A`)** and **IPv6 (`AAAA`)** DNS records.
- Optional periodic announcements so devices on the same network can discover and open `http(s)://<hostname>.local:<port>` without manually typing IP addresses.

### Built-in Local Backend API (`/_api/*`)

Handled by `LocalBackendHandler` and persisted via `SiteDataStorage` inside a portable folder structure (`<site>/localhost-data/`) shared across any server instances pointing to the same folder (with automatic migration from legacy Room tables):

| Method & Endpoint | Description |
| :--- | :--- |
| `GET /_api` | Endpoint discovery and server status metadata |
| `POST /_api/auth/register` | Register a user account (PBKDF2-HMAC-SHA256, 210,000 iterations) |
| `POST /_api/auth/login` | Authenticate and receive a session token (stored hashed with SHA-256) |
| `GET /_api/auth/me` | Return the currently authenticated user profile |
| `POST /_api/auth/logout` | Invalidate the active session token |
| `GET /_api/data` | List collections in the site's local data store |
| `GET\|POST\|PUT\|PATCH\|DELETE /_api/data/{collection}` | Query, create, update, or delete records in a collection |
| `GET\|PUT\|PATCH\|DELETE /_api/data/{collection}/{key}` | Read, upsert, patch, or delete a specific record by key |
| `GET /_api/files` | List files uploaded by the authenticated user |
| `PUT\|GET\|DELETE /_api/files/{name}` | Upload (streaming), download, or delete per-user files with path-traversal protection |
| `GET /_api/events` | Real-time **Server-Sent Events (SSE)** stream (`SseEventBroker`) broadcasting data mutations |

Security highlights for `/_api/*`:
- Per-IP auth rate limiting (**10 failures / 15 min → `429 Too Many Requests`**) and dummy PBKDF2 computation to defend against timing-based user enumeration.
- Optional `requireAuthForDataApi` enforcement with owner/admin ACL checks (`401` / `403`).
- Session tokens are stored as SHA-256 hashes (with legacy plaintext compatibility).

### App-Ready API & Web Push (`/api/*`)

Handled by `BabyFeedApiHandler` and `WebPushManager`:

- **Endpoints:**
  - `GET /api/ping` — health check and active HTTPS port discovery
  - `POST /api/register`, `POST /api/login`, `POST /api/logout`
  - `POST /api/recover`, `POST /api/password`, `POST /api/recovery`
  - `GET /api/data`, `PUT /api/data`
  - `GET /api/files`, `PUT|GET|DELETE /api/files/{name}`
  - `POST /api/push/subscribe`, `POST /api/push/unsubscribe`, `POST /api/push/schedule`
- **Pure-Kotlin Web Push Engine** (`WebPushManager`):
  - Implements **RFC 8030** (Web Push protocol), **RFC 8291** (`aes128gcm` payload encryption), and **RFC 8292** (**VAPID ES256** authentication).
  - Stores per-site VAPID keys (`vapid.pem`) and push subscriptions/scheduled events (`state.json`) under `<site>/localhost-data/babycare/push/`.
  - Uses event-driven scheduling via `pushWakeSignal` (eliminating idle 5-second polling and idle WakeLocks).

### Embedded Pure-Kotlin Python Runtime

Powered by `PythonScriptEngine` and `PythonLexer`:

- Executes `.py` scripts server-side directly inside the Android JVM—no Termux, NDK Python bundle, or external processes required.
- Enforces a **3.5-second execution deadline** per request to protect server responsiveness.
- Injects `PythonRequestContext` (`method`, `path`, `rawQuery`, `queryParams`, `headers`, `body`, `host`, `port`, `clientIp`, `authenticatedUsername`).
- Provides `PythonStorageBridge` (CRUD access to the site's JSON collections) and `PythonFolderBridge` (safe read access to text files in the site folder).

### Security & Access Controls

- **Per-Server HTTP Basic Auth** (`basicAuthEnabled`, `basicAuthUsername`, salted PBKDF2 hash) with automatic bypass for `/ca.crt` and `/api/ping` so certificate onboarding and health checks continue to work.
- **Per-Server Client IP Allowlist** (`allowedClientIps`) — loopback addresses are always permitted.
- **Safe CORS Handling** (`corsEnabled`, `corsAllowedOrigins`) — wildcard `*` is never combined with `Access-Control-Allow-Credentials: true`; explicit allowlisted origins reflect the requesting origin with credentials enabled.
- **Encrypted Secret Storage** (`SecureSecretStore`) — AES-256-GCM encryption via `AndroidKeyStore` for the Local CA password and DuckDNS API tokens (with automatic migration of legacy plaintext tokens out of `config.json`).
- **Hardened Android Backup Rules** (`app/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml`) — excludes sensitive directories and files (`certs`, `acme`, `push`, `localhost_servers.db` / `-wal` / `-shm`, and `localhost_secure_secrets.xml`) from cloud backup and device-to-device transfer.
- **XSS-Safe Demo Assets** — built-in sample HTML avoids unsafe `innerHTML` usage and sample Python scripts escape HTML output.

### 24/7 Background Operation & Battery Efficiency

- **`FileServerForegroundService`** (`foregroundServiceType="specialUse"`) keeps HTTP/HTTPS listeners and mDNS active in the background with optional live links, lock-screen visibility, and stats inside the persistent notification (`NotificationContentFormatter`).
- **Watchdog & Recovery**: configurable exact-alarm keep-alive (`BackgroundKeepAliveReceiver`) and automatic restart on boot, package update, or time/timezone changes (`BootCompletedReceiver`).
- **Quiet-Hours Scheduler** (`QuietScheduleHelper`): automatically pauses and resumes servers during a configurable daily off-interval (e.g., `23:00–07:00`).
- **OEM Background Protection Guidance** (`BackgroundProtectionHelper`, `BatteryOptimizationHelper`): detects and links directly to battery/autostart managers for Samsung, Xiaomi/MIUI, Oppo/ColorOS, Huawei, Vivo/iQOO, Transsion, and MediaTek DuraSpeed.
- **Efficient Telemetry & Logging**:
  - `TrafficMonitor` throttles UI snapshot updates (250 ms when dirty / 1,000 ms when idle) while keeping live log buffers current.
  - `ServerRuntimeManager` batches traffic log inserts through a bounded `Channel` (flushing every 25 entries or 1.2 s) to minimize Room SQLite writes.

### Modern Material 3 UI & Localization

Built entirely with **Jetpack Compose** and **Material 3** across 6 screens:

- **Dashboard**: live throughput & request telemetry chart, quick start/stop controls, server status, and QR access codes.
- **Servers**: manage server instances, toggle running state, and share LAN/WAN URLs via QR code.
- **Server Editor**: configure folders, ports, hostnames, SSL modes, SPA/redirect flags, API toggles, and the Security Options section (CORS allowlist, Data API auth, Basic Auth, IP allowlist).
- **Storage**: browse and inspect configured site folders and `localhost-data/` storage.
- **Certificates**: manage the LocalHost CA, import custom PKCS#12/PEM certificates, and issue/renew Let's Encrypt + DuckDNS certificates.
- **Settings**: customize appearance, background/watchdog rules, TCP/GZIP/keep-alive/timeout tuning, mDNS announcements, log retention, and quiet-hours schedule.

Customization options (`AppSettings`):
- **5 Theme Palettes:** `Obsidian Emerald`, `Nordic Cobalt`, `Amber Terminal`, `Crimson Pulse`, `AMOLED Pure`
- **Theme Modes:** Dark, Light, System (+ Material You dynamic colors)
- **UI Density:** Comfortable or Compact
- **6 Languages + System:** `PT`, `EN`, `ES`, `FR`, `DE`, `IT`

---

## Architecture & Project Structure

```text
LocalHost/
├── app/
│   ├── build.gradle.kts              # Android/Compose/KSP/R8 build config (minSdk 24, targetSdk 36)
│   ├── proguard-rules.pro            # R8 keep rules (Room, reflected SNI/Conscrypt, coroutines)
│   ├── schemas/                      # Exported Room database schemas (up to v7)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── res/xml/              # backup_rules.xml, data_extraction_rules.xml, file_paths.xml
│       │   └── java/com/example/
│       │       ├── LocalHostApplication.kt
│       │       ├── MainActivity.kt
│       │       ├── data/
│       │       │   ├── local/        # AppDatabase (v7), DAOs, Converters, ServerRepository
│       │       │   ├── model/        # ServerInstance, TrafficLog, Backend & BabyFeed models
│       │       │   └── settings/     # AppSettings, SettingsRepository, QuietScheduleHelper
│       │       ├── security/         # SecureSecretStore, PasswordHasher, CertificateManager,
│       │       │                     # X509SelfSignedGenerator, AcmeDuckDnsManager
│       │       ├── server/           # HttpServerEngine, HttpRequestParser, HttpResponseWriter,
│       │       │                     # LocalBackendHandler, BabyFeedApiHandler, SiteDataStorage,
│       │       │                     # SseEventBroker, WebPushManager, EcP256KeyCodec,
│       │       │                     # PythonScriptEngine, PythonLexer, MdnsAdvertiser,
│       │       │                     # ServerRuntimeManager, TrafficMonitor, FolderSource,
│       │       │                     # MimeTypes, NetworkUtils
│       │       ├── service/          # FileServerForegroundService, BootCompletedReceiver,
│       │       │                     # BackgroundKeepAliveReceiver, AcmeRenewalNotifier,
│       │       │                     # BackgroundProtectionHelper, BatteryOptimizationHelper,
│       │       │                     # NotificationContentFormatter
│       │       └── ui/
│       │           ├── components/   # Charts, QR generator, formatters, reusable cards/dialogs
│       │           ├── i18n/         # AppStrings, AppStringsEsFr, AppStringsDeIt (6 languages)
│       │           ├── navigation/   # NavRoutes
│       │           ├── screens/      # Dashboard, Servers, ServerEditor, Storage,
│       │           │                 # Certificates, Settings
│       │           ├── theme/        # Color, Theme, Type
│       │           └── viewmodel/    # MainViewModel
│       └── test/java/com/example/    # ServerAndSslTest, SiteFolderStorageTest, ImprovementsTest
├── gradle/
│   ├── libs.versions.toml            # Version catalog
│   └── wrapper/                      # Gradle wrapper JAR and properties
├── scripts/
│   └── release_helper.ps1            # Version management, keystore helper & GitHub REST publisher
├── build_and_release.bat             # Interactive/CLI version bump, build, SHA-256 & release tool
├── gradlew.bat                       # Windows Gradle wrapper with auto JDK/SDK/keystore & dist copy
└── .env.example                      # Optional Secrets Gradle Plugin template
```

**Persistence model:**
- **Room Database (`AppDatabase`, schema v7)** stores server definitions, traffic logs, and legacy/fallback records with explicit migrations and exported JSON schemas in `app/schemas/`.
- **Portable Site Storage (`<site>/localhost-data/`)** stores backend users, sessions, JSON collections, uploaded files, and Web Push state right alongside the site files so data travels with the folder and is shared across server instances pointing to the same directory.

---

## Tech Stack & Requirements

| Component | Version / Spec |
| :--- | :--- |
| **Language** | Kotlin `2.2.10` (Java 11 bytecode target) |
| **Build System** | Android Gradle Plugin `9.1.1`, Gradle Wrapper, KSP `2.3.5` |
| **UI Framework** | Jetpack Compose (BOM `2024.09.00`), Material 3, Navigation Compose `2.8.9` |
| **State & Async** | Kotlin Coroutines `1.10.2`, AndroidX Lifecycle `2.8.7` |
| **Database** | Room `2.7.0` (`runtime`, `ktx`, `compiler` via KSP) |
| **Testing** | JUnit `4.13.2`, Robolectric `4.16.1`, Coroutines Test `1.10.2`, Compose UI Test |
| **Android SDK** | `minSdk = 24` (Android 7.0), `compileSdk = 36`, `targetSdk = 36` |
| **Build Toolchain** | JDK 21 |
| **Release Shrinking** | R8 code minification & resource shrinking enabled (`isMinifyEnabled = true`, `isShrinkResources = true`) with custom rules in `app/proguard-rules.pro` |

---

## Building, Signing & Releasing

### Android Studio

1. Open the repository folder in **Android Studio** and let Gradle sync.
2. Select a device or emulator running Android 7.0 (API 24) or higher and run the app.
3. Notes:
   - Do **not** remove or modify the `signingConfigs` blocks in `app/build.gradle.kts` (used for AI Studio compatibility).
   - A `google-services.json` file is optional; when absent, `:app:processReleaseGoogleServices` emits a non-blocking warning (`MissingGoogleServicesStrategy.WARN`).

### Windows CLI (`gradlew.bat`)

`gradlew.bat` enhances the standard Gradle Wrapper for Windows workflows:

- Auto-detects **JDK 21** (`%USERPROFILE%\AndroidBuild\jdk21`) and **Android SDK** (`%USERPROFILE%\AndroidBuild\sdk`) if `JAVA_HOME` / `ANDROID_HOME` are not already set.
- Automatically stops the Gradle daemon before `clean` tasks to avoid Windows file-lock errors on lint-cache JARs.
- For release builds, calls `scripts/release_helper.ps1 ensure-release-keystore` to load existing credentials from environment variables or `.release-keystore.env`, or automatically generate a new `my-upload-key.jks` + `.release-keystore.env` (both gitignored).
- Copies built APKs to `dist/` and generates matching `.sha256` checksum files.

```bat
:: Interactive prompt (asks whether to clean) and builds release APK + SHA-256 in dist\
gradlew.bat

:: Build signed, R8-minified release APK + SHA-256
gradlew.bat :app:assembleRelease --no-configuration-cache

:: Build debug APK + SHA-256
gradlew.bat :app:assembleDebug --no-configuration-cache
```

### Automated Release & GitHub Publishing (`build_and_release.bat`)

`build_and_release.bat` (backed by `scripts/release_helper.ps1`) automates versioning, building, checksum generation, Git tagging, and GitHub Release publishing to `https://github.com/sergio-isidoro/Localhost_APP`:

```bat
build_and_release.bat [tag] [--clean|--no-clean] [--publish|--no-publish] [--debug] [--keep-version] [--help]
```

What it does:
1. Reads current `versionCode` / `versionName` from `app/build.gradle.kts` and suggests the next patch tag (e.g., `v1.0.2`).
2. Validates the tag format and bumps `versionCode` / `versionName` (unless `--keep-version` is passed).
3. Ensures release signing credentials exist (via `ensure-release-keystore` or interactive menu).
4. Builds the APK (optionally cleaning first after stopping the Gradle daemon).
5. Outputs `dist\LocalHost-<tag>.apk` and `dist\LocalHost-<tag>.apk.sha256`.
6. Optionally commits the version bump, creates/updates the Git tag, pushes to `origin`, and creates/updates the GitHub Release using the `gh` CLI (if installed and authenticated) or the GitHub REST API (`GITHUB_TOKEN` / `GH_TOKEN`).

Examples:

```bat
:: Interactive release flow
build_and_release.bat

:: Local release build without pushing or publishing
build_and_release.bat v1.1.0 --no-clean --no-publish

:: Quick debug build keeping the current Gradle version
build_and_release.bat v1.0.1 --no-clean --no-publish --debug --keep-version
```

> **Important — Back up your signing keystore:** Keep a secure offline backup of `my-upload-key.jks` and `.release-keystore.env` outside of Git (both are ignored in `.gitignore`). Losing the upload key prevents installing updates over an existing release signed with that key on Android.

---

## Running Tests

Run the local JVM/Robolectric unit test suite with:

```bat
gradlew.bat :app:testDebugUnitTest --no-configuration-cache
```

(On macOS/Linux, run `./gradlew :app:testDebugUnitTest`.)

The project includes **3 test suites (56 unit tests)**:

- **`ServerAndSslTest`** — HTTP/HTTPS server engine, TLS/SNI, certificate generation, mDNS responder, Python script engine, and Web Push.
- **`SiteFolderStorageTest`** — portable `localhost-data/` storage layout, isolation, and automatic migration from legacy Room tables.
- **`ImprovementsTest`** — PBKDF2 hashing & backward compatibility, `SecureSecretStore`, CORS policy, HTTP Basic Auth, client IP allowlist, `301` directory redirect, `Range` / `416` handling, streaming GZIP, and SSE event broadcasting.

---

## Permissions Overview

| Permission | Purpose |
| :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Bind HTTP/HTTPS sockets, detect local IPv4/IPv6 addresses, and handle DuckDNS/ACME/Web Push outbound requests |
| `CHANGE_WIFI_MULTICAST_STATE` | Respond to mDNS (`.local`) multicast queries on Wi-Fi |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Keep local web servers and mDNS responder running reliably in the background |
| `WAKE_LOCK` | Maintain active execution during critical background/network events |
| `POST_NOTIFICATIONS` | Display persistent server status/URLs, renewal reminders, and watchdog notifications |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Allow users to exempt LocalHost from Android Doze throttling for 24/7 hosting |
| `SCHEDULE_EXACT_ALARM` | Power exact watchdog keep-alive checks and quiet-hours schedule boundaries |
| `RECEIVE_BOOT_COMPLETED` | Automatically restart configured servers after device reboot or app update |

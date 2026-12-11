# S3 Explorer for Android (`s3explorer`) — Canonical Specification

> **Status:** Canonical architectural and functional specification synthesized from `specs/01`–`23` and verified against the current codebase. Feature-level discovery and iteration notes live in `specs/`.

---

## 1. Overview & Non-Negotiables

`s3explorer` (`net.m21xx.s3explorer`) is an offline-first, multi-tenant Android file explorer and media viewer for S3-compatible object storage (AWS S3, MinIO, Cloudflare R2, etc.), licensed under **GPL-3.0**.

### Non-Negotiables
1. **Single Source of Truth (SSOT):** UI screens observe local Room/DataStore flows; network operations sync into Room asynchronously.
2. **Multi-Tenant Profile Isolation:** Cached S3 object rows and per-account preferences are strictly scoped by `profileId` (`(profileId, bucketName, objectKey)` primary key).
3. **Secret Hygiene:** Secret access keys and E2E passphrases are never stored in Room plaintext or passed in Compose Navigation route strings; they live exclusively in `EncryptedSharedPreferences` (`SecureStorage`).
4. **F-Droid Reproducible Builds:**
   - `dependenciesInfo` (`includeInApk`, `includeInBundle`) is disabled.
   - `META-INF/version-control-info.textproto` is excluded from APK packaging.
   - `ArtProfile` tasks are disabled when built with `-Pfdroid=true`.
   - R8 minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) are enabled in `release` with `app/proguard-rules.pro`.

---

## 2. Technology Stack & Build Configuration

| Layer | Technology | Version / Notes |
|---|---|---|
| **Language / JVM** | Kotlin, Java 17 | `minSdk = 26`, `compileSdk = 34`, `targetSdk = 34` |
| **UI** | Jetpack Compose + Material 3 | `compose-bom:2024.02.00`, `activity-compose:1.8.2`, `navigation-compose:2.7.7` |
| **DI** | Dagger Hilt + KSP | `2.60.1`, `hilt-navigation-compose:1.1.0`, `hilt-work:1.1.0` |
| **Persistence** | Room (`2.8.4`) + Paging 3 (`3.3.2`) | `AppDatabase` version `7` |
| **Preferences** | Preferences DataStore (`1.0.0`) | `settings` (global) + `profile_<profileId>` (per-account) |
| **Security** | AndroidX Security Crypto (`1.1.0-alpha06`), Biometric (`1.1.0`) | `EncryptedSharedPreferences` (AES256_SIV / AES256_GCM), `BiometricPrompt` |
| **S3 Client** | AWS SDK for Kotlin (`aws.sdk.kotlin:s3:1.0.42`) | Path-style forced (`forcePathStyle = true`) |
| **Media & Thumbnails** | Coil (`2.5.0`, `coil-compose`, `coil-video`), Media3 (`1.2.1`) | Custom `S3VideoThumbnailFetcher`, `SimpleCache`, `CacheDataSource` |
| **Background Work** | WorkManager (`2.9.0`), `TransferService` (`dataSync`) | Foreground service + coroutines |

### Verification Commands
- Kotlin compile check: `.\gradlew.bat compileDebugKotlin`
- Unit tests: `.\gradlew.bat testDebugUnitTest`
- F-Droid reproducible release build: `.\gradlew.bat assembleRelease -Pfdroid=true`

### CI Pipeline (`.github/workflows/android.yml`)
- **Least-Privilege & Node 24 Actions:** Top-level `permissions: contents: read`; uses `actions/checkout@v7`, `actions/setup-java@v5` (without duplicate `cache: gradle`), `gradle/actions/setup-gradle@v6`, and `actions/upload-artifact@v7` (`retention-days: 14`).
- **`check`:** Runs `./gradlew compileDebugKotlin testDebugUnitTest --build-cache` (gating) and `./gradlew lintDebug --build-cache` (`android.lint.abortOnError = false` so cosmetic lint warnings do not fail the step or emit exit-code failure annotations), then uploads `lint-results-debug.html` as `lint-report`.
- **`audit`:** Generates `app/gradle.lockfile` (`./gradlew :app:dependencies --configuration releaseRuntimeClasspath --write-locks -PdependencyLocking=true`) so transitive Maven/Android dependencies are resolved, then runs `aquasecurity/trivy-action` (`v0.36.0` SHA, `fs` scan, `vuln,secret`, `CRITICAL,HIGH`, `ignore-unfixed: true`).
- **`build` (`needs: [check, audit]`):** Runs `./gradlew assembleRelease --build-cache` and uploads `app/build/outputs/apk/release/*.apk` as `release-apk` (`retention-days: 14`).

---

## 3. Architecture & Package Layout

```text
net.m21xx.s3explorer/
├── S3ExplorerApp.kt              # Hilt @HiltAndroidApp + Coil ImageLoaderFactory
├── MainActivity.kt               # Single-activity host, SplashScreen, Biometric AppLock
├── data/
│   ├── local/
│   │   ├── AppDatabase.kt        # Room DB (v7)
│   │   ├── cache/                # MediaCacheManager (SimpleCache + DiskCache), S3VideoThumbnailFetcher
│   │   ├── dao/                  # ConnectionProfileDao, S3ObjectDao
│   │   ├── entity/               # ConnectionProfileEntity, S3ObjectEntity
│   │   ├── preferences/          # SettingsDataStore, ProfilePreferencesDataStore
│   │   └── security/             # SecureStorage (EncryptedSharedPreferences)
│   ├── model/                    # DTOs (e.g., ConnectionExportItem)
│   ├── remote/                   # S3ClientManager, S3NetworkDataSource, S3ListResult
│   └── repository/               # ConnectionRepository
├── di/                           # DatabaseModule (migrations 1->7), Hilt bindings
├── domain/                       # Use cases (Sync, Presign, Upload, Download, Rename, Delete, ClearCache, Rclone)
│   └── transfer/                 # TransferManager, TransferState, TransferStatus
├── service/                      # TransferService (foreground dataSync)
└── ui/
    ├── components/               # Shared UI widgets & watermarks
    ├── connection/               # ConnectionsListScreen, NewConnectionScreen
    ├── explorer/                 # FileExplorerScreen, FileExplorerItems, components/
    ├── navigation/               # S3NavHost & Destinations
    ├── settings/                 # GlobalSettingsScreen, AccountSettingsScreen, AboutScreen
    ├── theme/                    # Material 3 Light/Dark palette
    └── viewer/                   # MediaViewerScreen, InlineVideoPlayer, ZoomableMediaBox
```

---

## 4. Data Contracts & Persistence

### 4.1 Room Database (`AppDatabase`, version `7`)
Migrations `1 -> 2 -> 3 -> 4 -> 5 -> 6 -> 7` are defined in `DatabaseModule`:
- **`connection_profiles` (`ConnectionProfileEntity`):**
  - `profileId` (PK), `alias`, `endpointUrl`, `accessKey`, `defaultBucket`, `region` (default `"us-east-1"`), `lastUsedAt`, `storageSizeBytes`, `storageObjectCount`, `storageLastUpdated`.
- **`s3_objects` (`S3ObjectEntity`):**
  - Composite PK: `["profileId", "bucketName", "objectKey"]`.
  - Fields: `size`, `lastModified`, `isDirectory`, `parentPrefix`, `extension`, `eTag` (added in v7 via `migration6To7`).
  - Cache key helpers:
    - `stableCacheKey()`: `"s3://$profileId/$bucketName/$objectKey@${eTag.ifEmpty { "$size-$lastModified" }}"`
    - `thumbnailCacheKey()`: `"${stableCacheKey()}#thumb"`

### 4.2 Global Preferences (`SettingsDataStore`, `"settings"`)
- `enableSafMount` (`Boolean`, default `false`)
- `trustSslCertificate` (`Boolean`, default `false`)
- `enableLockScreen` (`Boolean`, default `false`)
- `lockGracePeriodSeconds` (`Int`, default `0`)
- `displayLongDateFormat` (`Boolean`, default `false`)
- `hideDotfiles` (`Boolean`, default `false`)
- `showImageThumbnails` (`Boolean`, default `true`)
- `showVideoThumbnails` (`Boolean`, default `true`)
- `thumbnailCacheSizeMB` (`Int`, default `512`, range `64..2048`)
- `videoCacheSizeMB` (`Int`, default `1024`, range `128..4096`)
- `themeMode` (`String`, `"Light" | "Dark" | "System"`, default `"System"`)
- `customUserAgent` (`String`, default `"S3Explorer/1.0 (Android)"`)
- `sortBy` (`SortBy`, default `NAME`), `sortDirection` (`SortDirection`, default `ASCENDING`), `viewMode` (`ExplorerViewMode`, default `DETAILED_LIST`)

### 4.3 Per-Profile Preferences (`ProfilePreferencesDataStore`, `"profile_<profileId>"`)
- `filenameEncryptionEnabled` (`false`), `e2eEncryptionEnabled` (`false`)
- `storageClass` (`""`), `skipSameFileUpload` (`false`)
- `multipartUploadThresholdMB` (`150`, slider `10..510`), `multipartConcurrentParts` (`5`, slider `1..15`), `multipartChunkSizeMB` (`10`, slider `5..100`), `uploadConcurrency` (`2`, slider `1..10`)
- `calculateMD5Enabled` (`false`)
- `generateThumbnailsLocally` (`true`), `uploadThumbnailsRemotely` (`false`)
- `uploadTimeoutMs` (`300000L`), `downloadTimeoutMs` (`300000L`)

---

## 5. Navigation Graph (`S3NavHost`)

All UI screens live inside `MainActivity` (`android:configChanges="orientation|screenSize|keyboardHidden"`):
- `connections_list` — Saved connection profiles, import/export `.dat`, Rclone `.ini` export, reuse credentials, delete/purge.
- `new_connection?reuseProfileId={reuseProfileId}` — Endpoint, Access Key, Secret Key, Region, Bucket (with validation and bucket listing modal).
- `file_explorer/{profileId}/{bucketName}` — Main S3 explorer with drawer, breadcrumbs, search, selection mode, pull-to-refresh, floating action drawer, and transfers sheet.
- `media_viewer/{profileId}/{bucketName}?parentPrefix={parentPrefix}&initialObjectKey={initialObjectKey}` — Full-screen `HorizontalPager` for images and inline video playback.
- `account_settings/{profileId}` — Per-profile settings & cache cleanup.
- `global_settings` — App-wide settings & cache size sliders.
- `about` — Branding, description, PIX QR donation, GitHub link, version.
- `trash/{profileId}` & `media_backup` — Reserved routes (currently placeholders).

---

## 6. Core Feature Specifications

### 6.1 Connection Management & Security
- **Display Name Fallback:** `alias` -> `defaultBucket` -> `endpointUrl`.
- **Safe Deletion:** Deleting an individual connection profile (as well as bulk "Clear List") requires an explicit confirmation dialog before erasing credentials and cached Room rows.
- **Biometric AppLock:** `MainActivity` + `ProcessLifecycleOwner` enforce `BiometricPrompt` on cold start (after 2000 ms splash screen) and foreground return when `enableLockScreen` is enabled and `lockGracePeriodSeconds` is exceeded.
- **Import / Export:** Base64-encoded JSON (`.dat`) via Storage Access Framework.

### 6.2 Bucket Explorer & Object Actions
- **View Modes:** `DETAILED_LIST`, `COMPACT_LIST`, `GALLERY_SMALL` (2-col), `GALLERY_LARGE` (1-col) inside a unified `LazyVerticalGrid` preserving scroll position.
- **Sorting & Filtering:** Dynamic SQLite `@RawQuery` in `S3ObjectDao` supporting `SortBy`, `SortDirection`, `foldersFirst`, `hideDotfiles`, and `LIKE` search queries.
- **Context Actions (`ObjectActionBottomSheet`):**
  - *Implemented in both Explorer and MediaViewer:* Share (`ShareObjectDialog`: 1h/24h/7d pre-signed link copy/share + popup-cached file `FileProvider` `ACTION_SEND` Intent), Rename (`CopyObject` + `DeleteObject`), Download (starts `TransferManager` + opens `TransfersBottomSheet`), Delete (confirmation dialog + sync), Properties & Recursive Folder Stats (`HeadObject` / `ListObjectsV2` crawl).
  - *Planned / Stubbed:* `Open with`, offline pinning, object versioning, Trash prefix (`.s3drive_trash/`), Media Backup worker, and SAF `DocumentsProvider`.

### 6.3 Media Thumbnails, Caching & Inline Video Player
- **Singleton Presigned URL Cache (`GetPresignedUrlUseCase`):** Caches 1-hour presigned URLs for 50 minutes and profile auth for 5 minutes in memory, shared across Explorer and MediaViewer.
- **Range-Based Video Thumbnails (`S3VideoThumbnailFetcher`):**
  - Checks Coil `thumbnailDiskCache` (`cacheDir/thumbnails_cache`) under `thumbnailCacheKey()` first.
  - On miss, uses `ChunkedCacheMediaDataSource` (256 KB blocks, capped at 8 MB, `Semaphore(3)` concurrency) backed by Media3 `CacheDataSource` (`SimpleCache` in `cacheDir/video_stream_cache`) + `MediaMetadataRetriever`, then stores a WebP thumbnail in `thumbnailDiskCache`.
- **Inline Video Player (`InlineVideoPlayer`):**
  - Embedded directly inside `MediaViewerScreen`'s `HorizontalPager` (no child `VideoPlayerActivity`).
  - Uses `player_view_texture.xml` (`surface_type="texture_view"`) so video fades cleanly with Compose navigation transitions.
  - Plays via `CacheDataSource.Factory` with `customCacheKey = streamCacheKey`, `DefaultLoadControl` (`bufferForPlaybackMs = 500`), poster overlay until `onRenderedFirstFrame()`, `FLAG_KEEP_SCREEN_ON` while playing on the active page, and auto-pause on page swipe or `ON_PAUSE`.
  - Axis-locked gestures (`ZoomableMediaBox` & `InlineVideoPlayer`): locks to `HORIZONTAL` or `VERTICAL` at `0.6 * touchSlop` to prevent diagonal drift; vertical swipe down (`> maxOf(4 * touchSlop, 80.dp)`) triggers `onSwipeDown` once, guarded in `S3Navigation` so it only pops `MEDIA_VIEWER`.

---

## 7. Spec Index (`specs/01`–`24`)

| Specs | Topic | Notes |
|---|---|---|
| `01`–`04`, `14`, `20` | Bootstrap, New Connection, Bucket Selection, Connections List, Refinements | `Import all` modal in `20` marked as deferred |
| `05`–`07`, `10`, `15`, `21` | Empty/Populated Explorer, Lazy Thumbs, Modes, Search, Selection | Superseded XML `RecyclerView` notes replaced by Compose `LazyVerticalGrid` |
| `08`, `13`, `22`, `24` | File/Folder Actions, Properties, Object Actions, Transfers & Share | `Share` implemented per `24`; `Open with` / offline pin / ZIP download remain pending |
| `09`, `11` | Navigation Drawer & Ongoing Transfers | In-memory `TransferManager` + `TransferService`; Room `TransferEntity` & pause/resume pending |
| `12`, `19` | Global & Account Settings, AppLock, About, Splash | Core settings implemented; SAF mount & remote thumb upload pending |
| `16`, `23` | Media Viewer, Inline Video Player, Range Thumbnails & `SimpleCache` | Merged inline player & implemented Phases 1–3 from `23` |
| `17`, `18` | Connection Drawer & Branding/Splash/Theme | Implemented with Material 3 palette & grayscale watermark |

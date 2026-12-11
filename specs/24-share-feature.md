# Share Object Feature Spec

This specification defines the **Share** feature for S3 file objects across the File Explorer and Media Viewer.

---

## 1. Entry Points
- Triggered by tapping **Share** inside `ObjectActionBottomSheet` for any non-directory file in both:
  - `FileExplorerScreen`
  - `MediaViewerScreen`
- Tapping **Share** closes the action bottom sheet and opens `ShareObjectDialog`.

---

## 2. Share Popup (`ShareObjectDialog`)
A Material 3 `AlertDialog` displaying the target file name and two independent sharing modes:

### 2.1 Mode A — Generate Pre-Signed Link
- **Network Notice:** Explicitly informs the user that the generated URL is *only accessible from networks that can reach this S3 endpoint* (e.g., local LAN / VPN / self-hosted MinIO).
- **Expiration Presets:** Selectable `FilterChip` presets for:
  - **1 hour** (default)
  - **24 hours**
  - **7 days** (AWS SigV4 maximum; `GetPresignedUrlUseCase` clamps durations to `1.seconds..7.days`).
- **Actions:**
  - **Copy link:** Generates the pre-signed URL, copies it to the system clipboard, displays a short Toast (`"Link copied to clipboard"`), and closes the dialog.
  - **Share link:** Generates the pre-signed URL and launches Android's `Intent.createChooser` with `Intent.ACTION_SEND` (`type = "text/plain"`, `Intent.EXTRA_TEXT = url`), then closes the dialog.
- **URL Caching:** `GetPresignedUrlUseCase` keeps the 50-minute in-memory `urlCache` exclusively for the default `1.hours` duration; custom durations (`24.hours`, `7.days`) are signed directly without polluting the 1-hour cache.

### 2.2 Mode B — Cache & Share File via Android Intent
- **Temporary Cache Storage (`PrepareShareFileUseCase`):**
  - Stores cached objects under `context.cacheDir/shared/<sha256Prefix24(stableCacheKey)>/<sanitizedFileName>`.
  - Uses `S3ObjectEntity.stableCacheKey()` so unchanged objects reuse an existing cached file immediately (`isReusableCachedFile` verifies file existence and matching `size`).
  - Streams S3 `GetObject` payload to `<fileName>.part` and atomically promotes to `<fileName>` on completion; deletes any partial `.part` file if cancelled or if an error occurs.
- **Popup-Only Progress & Cancellation:**
  - Progress indicator (`LinearProgressIndicator`) and a **Cancel** action are displayed **inside the Share popup only** (does not enqueue into `TransferManager` or open `TransfersBottomSheet`).
  - Dismissing the dialog or tapping Cancel aborts the active download coroutine and removes any `.part` file.
- **Android Intent Dispatch:**
  - Exposes `cacheDir/shared/` via `FileProvider` (`net.m21xx.s3explorer.fileprovider`) by adding `<cache-path name="shared_files" path="shared/" />` in `app/src/main/res/xml/file_paths.xml`.
  - Resolves MIME type via `MimeTypeMap` from the file extension, falling back to `"*/*"` for ordinary or unknown file types.
  - Launches `Intent.createChooser` with `Intent.ACTION_SEND`, `Intent.EXTRA_STREAM = contentUri`, `clipData = ClipData.newRawUri(fileName, contentUri)`, and `Intent.FLAG_GRANT_READ_URI_PERMISSION`.

---

## 3. Cache Lifecycle
- `MediaCacheManager.sharedCacheDir` points to `File(context.cacheDir, "shared")`.
- `MediaCacheManager.clearVideoAndDocumentCache()` (invoked by "Clear document cache" in Account Settings) recursively clears `sharedCacheDir` alongside Media3 `SimpleCache`.

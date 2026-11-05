# Video thumbnails & poster frames: why they're slow, and how to fix it

## TL;DR: root causes, worst first

| # | Root cause | Impact |
|---|---|---|
| 1 | **Coil's `VideoFrameDecoder` downloads the whole video** before it pulls out one frame. Coil 2.x hands `MediaMetadataRetriever` a *local file*, so `HttpUriFetcher` first streams the full response body to disk. | A 300 MB clip means 300 MB downloaded **per thumbnail**. This is the main source of latency. |
| 2 | **Cache keys change every time.** Coil keys its memory and disk caches by the request URL. A presigned URL carries `X-Amz-Date` and `X-Amz-Signature`, so it changes whenever it's re-signed (new ViewModel, new screen, app restart). | Coil's built-in caches almost never hit. Thumbnails are regenerated from scratch every time you enter a folder or reopen the app. |
| 3 | **Coil's default disk cache is too small for this.** It is capped at 2% of the disk (10 MB to 250 MB) and stores the *raw video*, not the small frame. | Large videos can't fit or get evicted right away, so nothing lasts. A few videos flush every cached image. |
| 4 | **The same file is downloaded up to three times.** The list thumbnail, the viewer's poster frame (`MediaViewerViewModel` re-signs, so the URL differs) and ExoPlayer each fetch it separately. | Opening a video in the viewer starts another full download just to show its first frame. |
| 5 | **Only 5 network requests run at once** (`maxRequests = 5`) in the single shared `OkHttpClient`, and each one is a full video download. | Image thumbnails queue up behind video downloads, so the whole grid stalls. |
| 6 | **ExoPlayer has no cache** (`MediaItem.fromUri(url)` uses the default HTTP data source). | Every replay or revisit re-buffers from the network. Nothing is shared with thumbnails. |
| 7 | **The viewer's poster request asks for full resolution and doesn't reuse the list thumbnail** (no `size`, no `placeholderMemoryCacheKey`). | The screen stays black or shows a spinner even though a thumbnail of the same file is already in memory. |

> [!NOTE]
> Item 1 is how Coil 2.x is documented and implemented: `VideoFrameDecoder` calls `ImageSource.file()`, and network sources get written to disk first. You can confirm it in about a minute: open a folder with one large video and watch the **Network Inspector** in Android Studio. The transfer size will equal the file size.

---

## 1. Current pipeline, layer by layer

```mermaid
sequenceDiagram
    participant UI as "FileExplorerItems (Compose)"
    participant VM as "FileExplorerViewModel"
    participant UC as "GetPresignedUrlUseCase"
    participant SEC as "SecureStorage + Room + DataStore"
    participant COIL as "Coil ImageLoader"
    participant NET as "OkHttp (max 5)"
    participant S3 as "S3 / MinIO"
    participant MMR as "MediaMetadataRetriever"

    UI->>VM: getThumbnailUrlSync(item) (miss after VM recreated)
    UI->>VM: getThumbnailUrl(item)
    VM->>UC: execute(profile, bucket, key)
    UC->>SEC: DAO profile + decrypt secret + settings.first()
    UC-->>VM: presigned URL (new signature every time)
    VM-->>UI: url
    UI->>COIL: ImageRequest(data=url, VideoFrameDecoder)
    COIL->>COIL: memory/disk lookup by URL -> MISS (new signature)
    COIL->>NET: GET full object
    NET->>S3: GET (whole file, no Range)
    S3-->>COIL: N MB body written to disk cache / temp file
    COIL->>MMR: setDataSource(localFile)
    MMR-->>COIL: frame at t=0 (closest sync)
    COIL-->>UI: bitmap (cached in memory under URL key)
```

### Presentation layer
- [FileExplorerItems.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/ui/explorer/FileExplorerItems.kt#L264-L320): there are three item composables (Detailed, Compact, Grid). Each builds its own `ImageRequest` with a URL-based key, and they request different sizes (`128`, `96`, `720`). Switching view mode therefore misses even the memory cache.
- The grid asks for **720 px** frames, which is far bigger than any cell needs.
- [MediaViewerScreen.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/ui/viewer/MediaViewerScreen.kt#L190-L215): the poster `AsyncImage` has no size limit, so it decodes the frame at full resolution. It has no placeholder from the list thumbnail, and `HorizontalPager` doesn't prefetch the next or previous page.
- [InlineVideoPlayer.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/ui/viewer/InlineVideoPlayer.kt#L46-L52): the player only starts after a tap, uses no cache, and shows a black shutter until the first frame renders.

### ViewModel layer
- [FileExplorerViewModel.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/ui/explorer/FileExplorerViewModel.kt#L56) and [MediaViewerViewModel.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/ui/viewer/MediaViewerViewModel.kt#L41) each keep a **separate in-memory `ConcurrentHashMap`** of presigned URLs:
  - The URLs differ between the list and the viewer, so the two screens never share Coil cache entries.
  - The URLs never expire in the map. Presigned URLs are only valid for 1 h, so a screen kept open longer gets 403 errors.

### Domain layer
- [GetPresignedUrlUseCase.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/domain/GetPresignedUrlUseCase.kt): every call does a Room lookup, an EncryptedSharedPreferences decrypt, a DataStore `first()` and a SigV4 signature. Each step is cheap, but it runs once per visible item. It is not the main bottleneck.

### Data / infrastructure layer
- [S3ExplorerApp.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/S3ExplorerApp.kt#L19-L33): the image loader is mostly default:
  - No explicit `diskCache` or `memoryCache` configuration.
  - `respectCacheHeaders` is left on. S3 sends no `Cache-Control`, which leads to revalidation or misses.
  - Just 5 network requests at a time, shared by images and videos.
  - The "trust SSL certificate" setting isn't applied to Coil's OkHttp, so self-signed MinIO endpoints fail to load thumbnails.
- [S3ObjectEntity.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/data/local/entity/S3ObjectEntity.kt): there is **no `eTag` column**. A stable cache key has to use `size + lastModified` instead, which works but is weaker than an ETag.
- [ClearCacheUseCase.kt](file:///c:/git/s3explorer/app/src/main/java/net/m21xx/s3explorer/domain/ClearCacheUseCase.kt): this is a **stub**. "Clear thumbnails cache" in settings does nothing.
- The `generateThumbnailsLocally` and `uploadThumbnailsRemotely` settings are stored but **nothing reads them**.

---

## 2. Android caching audit

| Mechanism | Native / library | Used today? | Notes |
|---|---|---|---|
| Coil memory cache (LRU, ~25% of app heap) | Coil | ⚠️ Present, rarely hits | The key is the presigned URL, which keeps changing. |
| Coil disk cache (`cacheDir/image_cache`) | Coil, using Android `cacheDir` | ⚠️ Present, default size | Stores *raw videos*, has a URL key, and is capped at 250 MB. |
| Stable `memoryCacheKey` / `diskCacheKey` | Coil API | ❌ | This is the single most important missing piece. |
| `placeholderMemoryCacheKey` (list thumbnail → viewer) | Coil API | ❌ | Would make the viewer's poster appear instantly. |
| OkHttp HTTP cache (`okhttp3.Cache`) | OkHttp | ❌ | Not needed if Coil's cache is keyed properly. Useful only for raw HTTP reuse. |
| **Media3 `SimpleCache` + `CacheDataSource`** | AndroidX Media3 | ❌ | The standard long-lived video cache: LRU on disk with partial or range caching and custom keys. |
| Media3 `CacheWriter` / `DefaultPreloadManager` | AndroidX Media3 | ❌ | Fetches the first N MB, or adjacent pager items, before the user taps play. |
| `MediaMetadataRetriever.setDataSource(MediaDataSource)` | Android platform (API 23+) | ❌ | Lets you extract a frame using range reads instead of a full download. |
| Persistent thumbnail store (files dir + Room index) | Android | ❌ | Unlike `cacheDir`, this survives OS cache trimming. "Long-lived" in the strongest sense. |
| Presigned URL cache with expiry (singleton) | App | ⚠️ Per-ViewModel, no expiry | Should live app-wide and refresh before the 1 h expiry. |
| `android:largeHeap` / `ComponentCallbacks2.onTrimMemory` | Android | ❌ | Optional: trim Coil's memory cache when the system is low on memory. |

---

## 3. Options

### Option A: Quick wins (low effort, big gain on repeat views)
1. **Stable keys:** pass `memoryCacheKey` and `diskCacheKey` built as `"$profileId/$bucket/$objectKey@$size-$lastModified#$variant"` in every request, list and viewer alike.
2. **Configure Coil explicitly:**
   - A dedicated `DiskCache`, e.g. 512 MB to 1 GB at `cacheDir/thumbs`.
   - `respectCacheHeaders(false)`: S3 objects are effectively immutable for a given key + version.
   - An explicit memory cache share.
3. **Reuse in the viewer:** `placeholderMemoryCacheKey(listThumbKey)` plus a size limit around screen width.
4. **One presigned-URL cache:** a `@Singleton PresignedUrlCache` with a TTL of about 50 min, shared by both ViewModels. It should also cache the profile and secret.
5. **Lower the grid size** from `720` to about `384`, and use one shared "thumb" size across view modes so they reuse each other's cache entries.
6. **Wire `ClearCacheUseCase`** to `imageLoader.diskCache?.clear()` and `memoryCache?.clear()`.

> [!WARNING]
> Option A alone still downloads the **whole video** the first time each thumbnail is made, and it still fills the disk cache with raw videos. It fixes repeat views, not the first view.

### Option B: Range-based frame extraction with a custom Coil `Fetcher` (recommended core fix)
A custom `VideoThumbnailFetcher` for a `S3VideoThumb(profileId, bucket, key, size, lastModified)` model:
1. Check Coil's disk cache under the stable key. If found, return the cached **JPEG/WebP** (a few KB).
2. Otherwise call `MediaMetadataRetriever.setDataSource(OkHttpRangeMediaDataSource(url))`. That class implements `MediaDataSource.readAt()` with HTTP `Range` requests and a small block buffer.
3. Call `getScaledFrameAtTime(t, OPTION_CLOSEST_SYNC, w, h)` (API 27+; use `getFrameAtTime` plus scaling on older versions).
4. Compress the bitmap to WebP or JPEG and **write the small image into the disk cache**, then return it.

What you get:
- For "fast-start" MP4s (the `moov` index at the start of the file), only the header and the first keyframe are fetched, typically **100 KB to 2 MB instead of the whole file**.
- For files with `moov` at the end, there is one extra range request to the tail. That is still tiny compared with a full download.
- The cache holds small images, so thousands of thumbnails fit in a few hundred MB.

Separate the dispatchers too: images keep a normal request limit, and video thumbnails get their own limited queue (2–3) so they never block images.

### Option C: Media3 `SimpleCache` for the player, shared with thumbnails (recommended alongside B)
- One `@Singleton SimpleCache`, e.g. `filesDir/media_cache` or `cacheDir/media_cache`:
  - `LeastRecentlyUsedCacheEvictor`, user-configurable size (default 1–2 GB).
  - `StandaloneDatabaseProvider` for the cache index.
- Inject `CacheDataSource.Factory`, ideally on top of `OkHttpDataSource` (`media3-datasource-okhttp`) so it shares connections with Coil. Then:
  - Build media items with `MediaItem.Builder().setUri(url).setCustomCacheKey(stableKey)`. The presigned signature then doesn't break caching.
  - Tune `DefaultLoadControl`: `bufferForPlaybackMs` around 1000 (default 2500) for faster start.
  - Show the cached thumbnail as a **poster overlay** until `onRenderedFirstFrame`, so there is no black frame.
- **Prefetch:** when the viewer opens or the pager settles, run a `CacheWriter` for roughly the first 2–5 MB of the current and adjacent videos. Tapping play then starts almost instantly, even on a fresh visit.
- *Optional:* Option B's `MediaDataSource` can read **through the same `CacheDataSource`**. Bytes fetched for the thumbnail are then already cached for playback, and vice versa.

### Option D: Persistent thumbnails that survive OS trimming
- Store generated thumbnails in `filesDir/thumbnails/<hash>.webp`, indexed by a Room table `(profileId, bucket, key, size, lastModified, path, createdAt)`.
- Purge them on object delete or rename, during sync (when `size` or `lastModified` changes), and from the "Clear thumbnails cache" setting.
- This is **long-lived**: Android may clear `cacheDir` when storage is low, but it never touches `filesDir`.

### Option E: Remote thumbnails, which the existing settings already anticipate
- When `uploadThumbnailsRemotely` is on, after generating a thumbnail, upload it as `.s3explorer/thumbs/<key>.webp`, hidden by the dotfiles filter.
- On listing, request the remote thumbnail first (a tiny image GET). Fall back to Option B if it isn't there.
- Other devices and fresh installs then load thumbnails instantly. The trade-off is write access to the bucket and some storage clutter.

### Option F (future): Media3 `ExperimentalFrameExtractor`
Media3 1.6+ can extract frames through the ExoPlayer pipeline, which means it uses `CacheDataSource` and the hardware decoders directly. Two reasons it's not first choice:
- It needs a Media3 upgrade from 1.2.1.
- The API is still marked experimental.

---

## 4. Recommended phased plan

| Phase | Scope | Effort | Expected result |
|---|---|---|---|
| **1** | Option A (stable keys, explicit Coil config, singleton URL cache, viewer placeholder, grid size, working "clear cache") | ~½ day | Repeat views near-instant. The viewer's poster shows immediately from the list thumbnail. |
| **2** | Option B (range-based `VideoThumbnailFetcher` storing small WebP files, separate video queue) | ~1–1.5 days | First-view thumbnail time drops from "download whole file" to "fetch about 1 MB". |
| **3** | Option C (Media3 `SimpleCache` + OkHttp data source + custom cache key + prefetch + poster overlay + LoadControl tuning) | ~1 day | Instant replay, fast start on adjacent videos, long-lived video cache. |
| 4 (optional) | Option D (persistent store in `filesDir` + Room index), Option E (remote thumbnails), add `eTag` to `S3ObjectEntity` | 1–2 days | Thumbnails survive OS trimming and are shared across devices. |

```mermaid
flowchart LR
    REQ["Thumb request (stable key)"] --> MEM{"Coil memory cache"}
    MEM -- hit --> SHOW["Display"]
    MEM -- miss --> DISK{"Thumb disk cache (WebP)"}
    DISK -- hit --> SHOW
    DISK -- miss --> REMOTE{"Remote thumb? (opt. E)"}
    REMOTE -- hit --> SAVE["Save to disk cache"]
    REMOTE -- miss --> RANGE["Range-read via CacheDataSource -> MMR frame"]
    RANGE --> SAVE
    SAVE --> SHOW
    RANGE -. "shared bytes" .-> SC[("Media3 SimpleCache")]
    PLAYER["ExoPlayer"] --> SC
```

---

## 5. Decisions needed from you
1. **Cache budget:** what defaults for the thumbnail cache (suggested 512 MB) and the video cache (suggested 1 GB)? Should they be user-adjustable in Settings?
2. **Location:** `cacheDir` (the OS may clear it when storage is low, and it shows as "Cache" in app info) or `filesDir` (long-lived, shows as "Data")?
3. **Remote thumbnails (Option E):** should I build them now behind the existing `uploadThumbnailsRemotely` toggle, or postpone?
4. **Schema change:** OK to add an `eTag` column to `S3ObjectEntity` (a Room migration) for stronger cache invalidation?
5. **Scope for this round:** Phases 1–3 together, or Phase 1 first so you can measure the gain?

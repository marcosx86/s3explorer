package net.m21xx.s3explorer.data.local.cache

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.Dimension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.FileSystem
import kotlin.math.min
import kotlin.math.roundToInt

data class VideoThumbnailRequest(
    val url: String,
    val thumbnailCacheKey: String,
    val streamCacheKey: String,
    val contentSize: Long
)

class S3VideoThumbnailFetcher(
    private val data: VideoThumbnailRequest,
    private val options: Options,
    private val mediaCacheManager: MediaCacheManager
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        // 1. Fast path: check if compressed WebP thumbnail is already in disk cache
        mediaCacheManager.thumbnailDiskCache.openSnapshot(data.thumbnailCacheKey)?.let { snapshot ->
            return@withContext SourceResult(
                source = ImageSource(
                    file = snapshot.data,
                    fileSystem = FileSystem.SYSTEM,
                    diskCacheKey = data.thumbnailCacheKey,
                    closeable = snapshot
                ),
                mimeType = "image/webp",
                dataSource = DataSource.DISK
            )
        }

        // 2. Slow path: limit concurrent hardware MediaMetadataRetriever instances
        extractionSemaphore.withPermit {
            // Re-check disk cache in case another request just populated it
            mediaCacheManager.thumbnailDiskCache.openSnapshot(data.thumbnailCacheKey)?.let { snapshot ->
                return@withPermit SourceResult(
                    source = ImageSource(
                        file = snapshot.data,
                        fileSystem = FileSystem.SYSTEM,
                        diskCacheKey = data.thumbnailCacheKey,
                        closeable = snapshot
                    ),
                    mimeType = "image/webp",
                    dataSource = DataSource.DISK
                )
            }

            val targetWidth = ((options.size.width as? Dimension.Pixels)?.px ?: 384).coerceIn(128, 768)
            val targetHeight = ((options.size.height as? Dimension.Pixels)?.px ?: 384).coerceIn(128, 768)

            val bitmap = extractFrameViaRangeCache(targetWidth, targetHeight)
                ?: throw IllegalStateException("Unable to extract video frame for ${data.streamCacheKey}")

            // Persist compact WebP thumbnail to DiskCache under stable key
            val editor = mediaCacheManager.thumbnailDiskCache.openEditor(data.thumbnailCacheKey)
            if (editor != null) {
                try {
                    editor.data.toFile().outputStream().buffered().use { out ->
                        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                        bitmap.compress(format, 80, out)
                    }
                    editor.commit()
                } catch (_: Exception) {
                    try {
                        editor.abort()
                    } catch (_: Exception) {
                    }
                }
            }

            DrawableResult(
                drawable = BitmapDrawable(options.context.resources, bitmap),
                isSampled = true,
                dataSource = DataSource.NETWORK
            )
        }
    }

    private fun extractFrameViaRangeCache(targetWidth: Int, targetHeight: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        val mediaDataSource = ChunkedCacheMediaDataSource(
            url = data.url,
            streamCacheKey = data.streamCacheKey,
            contentSize = data.contentSize,
            cacheDataSourceFactory = mediaCacheManager.cacheDataSourceFactory
        )
        return try {
            retriever.setDataSource(mediaDataSource)
            val rawFrame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetWidth,
                    targetHeight
                ) ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null

            scaleDownIfNeeded(rawFrame, maxOf(targetWidth, targetHeight))
        } catch (_: Exception) {
            null
        } finally {
            try {
                mediaDataSource.close()
            } catch (_: Exception) {
            }
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDimension && height <= maxDimension) return bitmap

        val ratio = min(maxDimension.toFloat() / width, maxDimension.toFloat() / height)
        val newWidth = (width * ratio).roundToInt().coerceAtLeast(1)
        val newHeight = (height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }

    class Factory(
        private val mediaCacheManager: MediaCacheManager
    ) : Fetcher.Factory<VideoThumbnailRequest> {
        override fun create(
            data: VideoThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher {
            return S3VideoThumbnailFetcher(data, options, mediaCacheManager)
        }
    }

    companion object {
        private val extractionSemaphore = Semaphore(3)
    }
}

/**
 * A [MediaDataSource] that reads remote S3 video objects in 256 KB blocks through Media3's
 * [CacheDataSource]. Any bytes fetched during thumbnail generation (such as the MP4 `moov`
 * header and initial keyframe) are automatically stored in [SimpleCache] under [streamCacheKey]
 * and reused immediately when the user plays the video in ExoPlayer.
 */
@OptIn(UnstableApi::class)
private class ChunkedCacheMediaDataSource(
    private val url: String,
    private val streamCacheKey: String,
    private val contentSize: Long,
    private val cacheDataSourceFactory: CacheDataSource.Factory
) : MediaDataSource() {

    private val blockCache = LruCache<Long, ByteArray>(8) // Up to 2 MB in RAM per active extraction
    private var blocksFetched = 0

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (contentSize > 0 && position >= contentSize) return -1

        var totalRead = 0
        var currentPos = position

        while (totalRead < size) {
            if (contentSize > 0 && currentPos >= contentSize) break

            val blockIndex = currentPos / BLOCK_SIZE
            val block = getOrFetchBlock(blockIndex) ?: break
            val offsetInBlock = (currentPos % BLOCK_SIZE).toInt()
            if (offsetInBlock >= block.size) break

            val bytesToCopy = min(size - totalRead, block.size - offsetInBlock)
            System.arraycopy(block, offsetInBlock, buffer, offset + totalRead, bytesToCopy)
            totalRead += bytesToCopy
            currentPos += bytesToCopy
        }

        return if (totalRead == 0) -1 else totalRead
    }

    override fun getSize(): Long {
        return if (contentSize > 0) contentSize else -1L
    }

    @Synchronized
    override fun close() {
        blockCache.evictAll()
    }

    private fun getOrFetchBlock(blockIndex: Long): ByteArray? {
        blockCache.get(blockIndex)?.let { return it }

        if (blocksFetched >= MAX_BLOCKS_TO_FETCH) return null

        val blockStart = blockIndex * BLOCK_SIZE
        if (contentSize > 0 && blockStart >= contentSize) return null

        val expectedLength = if (contentSize > 0) {
            min(BLOCK_SIZE.toLong(), contentSize - blockStart).toInt()
        } else {
            BLOCK_SIZE
        }
        if (expectedLength <= 0) return null

        val dataSource = cacheDataSourceFactory.createDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setKey(streamCacheKey)
            .setPosition(blockStart)
            .setLength(expectedLength.toLong())
            .build()

        return try {
            blocksFetched++
            dataSource.open(dataSpec)
            val data = ByteArray(expectedLength)
            var totalBytesRead = 0
            while (totalBytesRead < expectedLength) {
                val read = dataSource.read(data, totalBytesRead, expectedLength - totalBytesRead)
                if (read == C.RESULT_END_OF_INPUT) break
                totalBytesRead += read
            }
            if (totalBytesRead <= 0) {
                null
            } else {
                val finalBlock = if (totalBytesRead == expectedLength) {
                    data
                } else {
                    data.copyOf(totalBytesRead)
                }
                blockCache.put(blockIndex, finalBlock)
                finalBlock
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                dataSource.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val BLOCK_SIZE = 256 * 1024 // 256 KB per range chunk
        private const val MAX_BLOCKS_TO_FETCH = 32 // 8 MB safety cap per thumbnail
    }
}


package net.m21xx.s3explorer.data.local.cache

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import coil.disk.DiskCache
import coil.imageLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.m21xx.s3explorer.data.local.preferences.SettingsDataStore
import okio.Path.Companion.toOkioPath
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(UnstableApi::class)
class MediaCacheManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var currentUserAgent: String = "S3Explorer/1.0 (Android)"

    val thumbnailCacheDir: File by lazy {
        File(context.cacheDir, "thumbnails_cache").apply { mkdirs() }
    }

    val videoCacheDir: File by lazy {
        File(context.cacheDir, "video_stream_cache").apply { mkdirs() }
    }

    val sharedCacheDir: File by lazy {
        File(context.cacheDir, "shared").apply { mkdirs() }
    }

    val thumbnailDiskCache: DiskCache by lazy {
        val initialSizeMB = runBlocking(Dispatchers.IO) {
            try {
                settingsDataStore.globalPreferences.first().thumbnailCacheSizeMB
            } catch (e: Exception) {
                512
            }
        }
        DiskCache.Builder()
            .directory(thumbnailCacheDir.toOkioPath())
            .maxSizeBytes(initialSizeMB.toLong() * 1024L * 1024L)
            .build()
    }

    val videoSimpleCache: SimpleCache by lazy {
        val initialSizeMB = runBlocking(Dispatchers.IO) {
            try {
                settingsDataStore.globalPreferences.first().videoCacheSizeMB
            } catch (e: Exception) {
                1024
            }
        }
        SimpleCache(
            videoCacheDir,
            LeastRecentlyUsedCacheEvictor(initialSizeMB.toLong() * 1024L * 1024L),
            StandaloneDatabaseProvider(context)
        )
    }

    private val upstreamHttpFactory: DefaultHttpDataSource.Factory by lazy {
        DefaultHttpDataSource.Factory()
            .setUserAgent(currentUserAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
    }

    val cacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(videoSimpleCache)
            .setUpstreamDataSourceFactory(upstreamHttpFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    init {
        scope.launch {
            settingsDataStore.globalPreferences.collect { prefs ->
                currentUserAgent = prefs.customUserAgent.ifBlank { "S3Explorer/1.0 (Android)" }
                upstreamHttpFactory.setUserAgent(currentUserAgent)

                val maxVideoBytes = prefs.videoCacheSizeMB.toLong() * 1024L * 1024L
                trimVideoCacheIfNeeded(maxVideoBytes)
            }
        }
    }

    private fun trimVideoCacheIfNeeded(maxBytes: Long) {
        try {
            if (videoSimpleCache.cacheSpace <= maxBytes) return
            val allSpans = videoSimpleCache.keys.flatMap { key ->
                videoSimpleCache.getCachedSpans(key)
            }.filter { it.isCached }.sortedBy { it.lastTouchTimestamp }

            for (span in allSpans) {
                if (videoSimpleCache.cacheSpace <= maxBytes) break
                try {
                    videoSimpleCache.removeSpan(span)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun clearThumbnailCache() = withContext(Dispatchers.IO) {
        try {
            context.imageLoader.memoryCache?.clear()
        } catch (_: Exception) {
        }
        try {
            thumbnailDiskCache.clear()
        } catch (_: Exception) {
        }
    }

    suspend fun clearVideoAndDocumentCache() = withContext(Dispatchers.IO) {
        try {
            val keys = videoSimpleCache.keys.toList()
            for (key in keys) {
                val spans = videoSimpleCache.getCachedSpans(key).toList()
                for (span in spans) {
                    try {
                        videoSimpleCache.removeSpan(span)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        try {
            sharedCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {
        }
    }
}


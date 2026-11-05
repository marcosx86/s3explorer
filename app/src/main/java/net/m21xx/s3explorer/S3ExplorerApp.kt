package net.m21xx.s3explorer

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import coil.memory.MemoryCache
import dagger.hilt.android.HiltAndroidApp
import net.m21xx.s3explorer.data.local.cache.MediaCacheManager
import net.m21xx.s3explorer.data.local.cache.S3VideoThumbnailFetcher
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class S3ExplorerApp : Application(), ImageLoaderFactory {

    @Inject
    lateinit var mediaCacheManager: MediaCacheManager

    override fun onCreate() {
        super.onCreate()
    }

    override fun newImageLoader(): ImageLoader {
        val okHttpClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            })
            .build()

        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                mediaCacheManager.thumbnailDiskCache
            }
            .respectCacheHeaders(false)
            .components {
                add(S3VideoThumbnailFetcher.Factory(mediaCacheManager))
                add(VideoFrameDecoder.Factory())
            }
            .okHttpClient(okHttpClient)
            .build()
    }
}

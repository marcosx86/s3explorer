package net.m21xx.s3explorer.domain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.m21xx.s3explorer.data.local.cache.MediaCacheManager
import javax.inject.Inject

enum class CacheType {
    DOCUMENTS,
    THUMBNAILS
}

class ClearCacheUseCase @Inject constructor(
    private val mediaCacheManager: MediaCacheManager
) {
    /**
     * Clears the local cache in Android cache storage.
     * Note: This does not affect remote bucket data.
     */
    suspend fun execute(profileId: String, cacheType: CacheType): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            when (cacheType) {
                CacheType.THUMBNAILS -> mediaCacheManager.clearThumbnailCache()
                CacheType.DOCUMENTS -> mediaCacheManager.clearVideoAndDocumentCache()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

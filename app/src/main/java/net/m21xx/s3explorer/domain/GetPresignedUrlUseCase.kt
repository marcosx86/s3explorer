package net.m21xx.s3explorer.domain

import aws.sdk.kotlin.services.s3.model.GetObjectRequest
import aws.sdk.kotlin.services.s3.presigners.presignGetObject
import net.m21xx.s3explorer.data.local.dao.ConnectionProfileDao
import net.m21xx.s3explorer.data.local.entity.ConnectionProfileEntity
import net.m21xx.s3explorer.data.remote.S3ClientManager
import net.m21xx.s3explorer.data.repository.ConnectionRepository
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

@Singleton
class GetPresignedUrlUseCase @Inject constructor(
    private val connectionProfileDao: ConnectionProfileDao,
    private val connectionRepository: ConnectionRepository,
    private val s3ClientManager: S3ClientManager
) {
    private data class CachedUrl(
        val url: String,
        val expiresAtMs: Long
    )

    private data class CachedProfileAuth(
        val profile: ConnectionProfileEntity,
        val secretKey: String,
        val expiresAtMs: Long
    )

    private val urlCache = ConcurrentHashMap<String, CachedUrl>()
    private val profileAuthCache = ConcurrentHashMap<String, CachedProfileAuth>()

    companion object {
        // Presigned URLs are valid for 1 hour; reuse cached URLs for up to 50 minutes
        private const val URL_TTL_MS = 50L * 60L * 1000L
        private const val PROFILE_AUTH_TTL_MS = 5L * 60L * 1000L
    }

    private fun cacheKey(profileId: String, bucketName: String, objectKey: String): String {
        return "$profileId|$bucketName|$objectKey"
    }

    fun getCached(profileId: String, bucketName: String, objectKey: String): String? {
        val key = cacheKey(profileId, bucketName, objectKey)
        val cached = urlCache[key] ?: return null
        if (System.currentTimeMillis() < cached.expiresAtMs) {
            return cached.url
        }
        urlCache.remove(key)
        return null
    }

    fun invalidateProfile(profileId: String) {
        profileAuthCache.remove(profileId)
        val prefix = "$profileId|"
        urlCache.keys.removeIf { it.startsWith(prefix) }
    }

    suspend fun execute(
        profileId: String,
        bucketName: String,
        objectKey: String,
        expiration: Duration = 1.hours
    ): String? {
        val clampedExpiration = ShareFileUtils.clampPresignExpiration(expiration)
        val useDefaultCache = (clampedExpiration == 1.hours)
        if (useDefaultCache) {
            getCached(profileId, bucketName, objectKey)?.let { return it }
        }

        val now = System.currentTimeMillis()
        val auth = profileAuthCache[profileId]?.takeIf { now < it.expiresAtMs } ?: run {
            val profile = connectionProfileDao.getProfileById(profileId) ?: return null
            val secretKey = connectionRepository.getProfileSecretKey(profileId) ?: return null
            CachedProfileAuth(profile, secretKey, now + PROFILE_AUTH_TTL_MS).also {
                profileAuthCache[profileId] = it
            }
        }

        val s3Client = s3ClientManager.getClient(
            profileId = profileId,
            endpoint = auth.profile.endpointUrl,
            accessKey = auth.profile.accessKey,
            secretKey = auth.secretKey,
            regionName = auth.profile.region
        )

        val request = GetObjectRequest {
            bucket = bucketName
            key = objectKey
        }
        val presignedRequest = s3Client.presignGetObject(request, clampedExpiration)
        val url = presignedRequest.url.toString()

        if (useDefaultCache) {
            urlCache[cacheKey(profileId, bucketName, objectKey)] = CachedUrl(
                url = url,
                expiresAtMs = System.currentTimeMillis() + URL_TTL_MS
            )
        }

        return url
    }
}

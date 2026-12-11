package net.m21xx.s3explorer.domain

import aws.smithy.kotlin.runtime.content.writeToFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.m21xx.s3explorer.data.local.cache.MediaCacheManager
import net.m21xx.s3explorer.data.local.entity.S3ObjectEntity
import net.m21xx.s3explorer.data.remote.S3NetworkDataSource
import net.m21xx.s3explorer.data.repository.ConnectionRepository
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

object ShareFileUtils {
    fun clampPresignExpiration(duration: Duration): Duration {
        return duration.coerceIn(1.seconds, 7.days)
    }

    fun computeCacheDirName(stableCacheKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(stableCacheKey.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    fun sanitizeFileName(objectKey: String): String {
        val rawName = objectKey.substringAfterLast('/')
        if (rawName.isBlank()) return "shared_file"
        val sanitized = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return sanitized.ifBlank { "shared_file" }
    }

    fun resolveMimeType(fileName: String, mimeLookup: (String) -> String?): String {
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= fileName.length - 1) {
            return "*/*"
        }
        val ext = fileName.substring(dotIndex + 1).lowercase()
        val resolved = mimeLookup(ext)
        return if (!resolved.isNullOrBlank()) resolved else "*/*"
    }

    fun isReusableCachedFile(file: File, expectedSize: Long): Boolean {
        if (!file.exists() || !file.isFile) return false
        return if (expectedSize > 0L) {
            file.length() == expectedSize
        } else {
            file.length() > 0L
        }
    }
}

class PrepareShareFileUseCase @Inject constructor(
    private val s3NetworkDataSource: S3NetworkDataSource,
    private val connectionRepository: ConnectionRepository,
    private val mediaCacheManager: MediaCacheManager
) {
    /**
     * Ensures the given S3 object is cached under `cacheDir/shared/<stableKeyHash>/<fileName>`,
     * reusing any intact cached copy and cleaning up partial downloads on error or cancellation.
     */
    suspend fun execute(item: S3ObjectEntity): File = withContext(Dispatchers.IO) {
        val entryDir = File(
            mediaCacheManager.sharedCacheDir,
            ShareFileUtils.computeCacheDirName(item.stableCacheKey())
        ).apply { mkdirs() }
        val destFile = File(entryDir, ShareFileUtils.sanitizeFileName(item.objectKey))

        if (ShareFileUtils.isReusableCachedFile(destFile, item.size)) {
            return@withContext destFile
        }

        val profile = connectionRepository.getProfileById(item.profileId)
            ?: throw IllegalArgumentException("Profile not found")
        val secretKey = connectionRepository.getProfileSecretKey(item.profileId)
            ?: throw IllegalArgumentException("Secret key not found")

        val tempFile = File(entryDir, "${destFile.name}.part")
        try {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            s3NetworkDataSource.getObject(
                profileId = item.profileId,
                endpoint = profile.endpointUrl,
                accessKey = profile.accessKey,
                secretKey = secretKey,
                bucketName = item.bucketName,
                objectKey = item.objectKey,
                regionName = profile.region
            ) { response ->
                val body = response.body ?: throw IllegalStateException("Empty object response")
                body.writeToFile(tempFile)
            }

            if (destFile.exists()) {
                destFile.delete()
            }
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
            destFile
        } catch (t: Throwable) {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            throw t
        }
    }
}

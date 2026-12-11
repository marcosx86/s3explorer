package net.m21xx.s3explorer.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class ShareFeatureTest {

    @Test
    fun clampPresignExpiration_boundsToOneSecondThroughSevenDays() {
        assertEquals(1.seconds, ShareFileUtils.clampPresignExpiration(0.seconds))
        assertEquals(1.hours, ShareFileUtils.clampPresignExpiration(1.hours))
        assertEquals(24.hours, ShareFileUtils.clampPresignExpiration(24.hours))
        assertEquals(7.days, ShareFileUtils.clampPresignExpiration(7.days))
        assertEquals(7.days, ShareFileUtils.clampPresignExpiration(14.days))
    }

    @Test
    fun computeCacheDirName_isDeterministicAndDistinctPerVersion() {
        val dirA1 = ShareFileUtils.computeCacheDirName("s3://p1/bucket/video.mp4@etag1")
        val dirA2 = ShareFileUtils.computeCacheDirName("s3://p1/bucket/video.mp4@etag1")
        val dirB = ShareFileUtils.computeCacheDirName("s3://p1/bucket/video.mp4@etag2")

        assertEquals(24, dirA1.length)
        assertTrue(dirA1.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(dirA1, dirA2)
        assertNotEquals(dirA1, dirB)
    }

    @Test
    fun sanitizeFileName_handlesNestedPathsUnsafeCharsAndBlanks() {
        assertEquals(
            "my_video__1_.mp4",
            ShareFileUtils.sanitizeFileName("folder/sub/my video (1).mp4")
        )
        assertEquals("shared_file", ShareFileUtils.sanitizeFileName("folder/"))
        assertEquals("shared_file", ShareFileUtils.sanitizeFileName("   "))
    }

    @Test
    fun resolveMimeType_returnsMatchedTypeOrWildcardFallback() {
        val fakeLookup: (String) -> String? = { ext ->
            when (ext) {
                "mp4" -> "video/mp4"
                "jpg" -> "image/jpeg"
                "pdf" -> "application/pdf"
                else -> null
            }
        }

        assertEquals("video/mp4", ShareFileUtils.resolveMimeType("clip.MP4", fakeLookup))
        assertEquals("image/jpeg", ShareFileUtils.resolveMimeType("photo.jpg", fakeLookup))
        assertEquals("application/pdf", ShareFileUtils.resolveMimeType("doc.pdf", fakeLookup))
        assertEquals("*/*", ShareFileUtils.resolveMimeType("archive.custombin", fakeLookup))
        assertEquals("*/*", ShareFileUtils.resolveMimeType("README", fakeLookup))
    }

    @Test
    fun isReusableCachedFile_checksExistenceAndSizeMatch() {
        val tempDir = Files.createTempDirectory("share_test").toFile()
        try {
            val missing = File(tempDir, "missing.bin")
            assertFalse(ShareFileUtils.isReusableCachedFile(missing, 10L))

            val partial = File(tempDir, "partial.bin").apply { writeBytes(ByteArray(5)) }
            assertFalse(ShareFileUtils.isReusableCachedFile(partial, 10L))

            val complete = File(tempDir, "complete.bin").apply { writeBytes(ByteArray(10)) }
            assertTrue(ShareFileUtils.isReusableCachedFile(complete, 10L))

            val empty = File(tempDir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            assertFalse(ShareFileUtils.isReusableCachedFile(empty, 0L))
            assertTrue(ShareFileUtils.isReusableCachedFile(complete, 0L))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

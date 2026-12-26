package com.offlinepdf.app.data.security

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileIntegrityHelperZeroCopyTest {

    @Test
    fun `computeSha256 streams URI without creating work_temp or session_cache files`() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val payload = ByteArray(24 * 1024) { idx -> (idx % 251).toByte() }
        val sourceFile = File(context.filesDir, "integrity_source.pdf").apply {
            writeBytes(payload)
        }
        val expectedHex = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        val workTempDir = File(context.cacheDir, "work_temp")
        val sessionCacheDir = File(workTempDir, "session_cache")

        try {
            val result = FileIntegrityHelper.computeSha256(context, Uri.fromFile(sourceFile))
            assertTrue(result.isSuccess)
            assertEquals(expectedHex, result.getOrThrow())

            assertTrue(
                "work_temp should not be created/populated by streaming hash",
                !workTempDir.exists() || workTempDir.listFiles().isNullOrEmpty()
            )
            assertTrue(
                "session_cache should not be created/populated by streaming hash",
                !sessionCacheDir.exists() || sessionCacheDir.listFiles().isNullOrEmpty()
            )
        } finally {
            sourceFile.delete()
        }
    }
}

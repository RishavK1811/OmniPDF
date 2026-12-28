package com.offlinepdf.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.offlinepdf.app.data.engine.ImageToPdfEngine
import com.offlinepdf.app.data.local.AppLockPreferences
import com.offlinepdf.app.data.local.PinVerificationResult
import com.offlinepdf.app.data.repository.FileStorageHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecurityHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sanitizeSafeFileName strips traversal sequences null bytes and unsafe chars`() {
        val sanitized1 = FileStorageHelper.sanitizeSafeFileName("../../../evil/passwd\u0000.pdf")
        assertFalse(sanitized1.contains(".."))
        assertFalse(sanitized1.contains("/"))
        assertFalse(sanitized1.contains("\\"))
        assertFalse(sanitized1.contains("\u0000"))
        assertTrue(sanitized1.matches(Regex("[A-Za-z0-9._-]+")))

        val sanitized2 = FileStorageHelper.sanitizeSafeFileName("...\\..\\secret<script>.pdf")
        assertFalse(sanitized2.startsWith("."))
        assertFalse(sanitized2.contains(".."))
        assertTrue(sanitized2.endsWith(".pdf"))

        assertEquals("document.pdf", FileStorageHelper.sanitizeSafeFileName("..."))
    }

    @Test
    fun `assertCanonicalChild blocks parent directory escape`() {
        val sandbox = tempFolder.newFolder("sandbox")
        val inside = File(sandbox, "valid.pdf")
        FileStorageHelper.assertCanonicalChild(sandbox, inside)

        val escaped = File(sandbox, "../outside.pdf")
        try {
            FileStorageHelper.assertCanonicalChild(sandbox, escaped)
            fail("Expected SecurityException for directory escape")
        } catch (_: SecurityException) {
            // Expected
        }
    }

    @Test
    fun `hasPdfMagicHeader validates PDF signature and rejects disguised payloads`() {
        val validPdf = File(tempFolder.root, "valid.pdf").apply {
            writeBytes("%PDF-1.7\n%...".toByteArray(Charsets.US_ASCII))
        }
        assertTrue(FileStorageHelper.hasPdfMagicHeader(validPdf))

        val bomPdf = File(tempFolder.root, "bom.pdf").apply {
            writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "%PDF-1.4".toByteArray())
        }
        assertTrue(FileStorageHelper.hasPdfMagicHeader(bomPdf))

        val htmlFake = File(tempFolder.root, "fake.pdf").apply {
            writeText("<html><script>alert(1)</script></html>")
        }
        assertFalse(FileStorageHelper.hasPdfMagicHeader(htmlFake))

        val empty = File(tempFolder.root, "empty.pdf").apply { writeBytes(byteArrayOf()) }
        assertFalse(FileStorageHelper.hasPdfMagicHeader(empty))
    }

    @Test
    fun `image dimensions exceeding 25000px bomb threshold are rejected`() {
        assertTrue(ImageToPdfEngine.isWithinAllowedDimensions(4000, 3000))
        assertTrue(ImageToPdfEngine.isWithinAllowedDimensions(25_000, 25_000))
        assertFalse(ImageToPdfEngine.isWithinAllowedDimensions(25_001, 100))
        assertFalse(ImageToPdfEngine.isWithinAllowedDimensions(100, 50_000))
        assertFalse(ImageToPdfEngine.isWithinAllowedDimensions(0, 100))
    }

    @Test
    fun `PIN rate limiter enforces persisted 30s lockout after 5 wrong attempts across restarts`() = runTest {
        var nowMs = 1_000_000L
        val prefsFile = File(tempFolder.root, "lock_ratelimit.preferences_pb")

        val ds1 = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile }
        )
        val lockPrefs1 = AppLockPreferences(
            dataStore = ds1,
            monotonicClockMs = { nowMs },
            bootCountProvider = { 1 },
            wallClockMs = { nowMs }
        )
        lockPrefs1.setPin("2580")

        repeat(4) { idx ->
            val res = lockPrefs1.verifyPinWithStatus("0000")
            assertTrue(res is PinVerificationResult.Incorrect)
            assertEquals(idx + 1, (res as PinVerificationResult.Incorrect).failedAttempts)
        }

        // 5th consecutive failure triggers 30s cooldown
        val fifth = lockPrefs1.verifyPinWithStatus("0000")
        assertTrue(fifth is PinVerificationResult.LockedOut)
        assertEquals(30, (fifth as PinVerificationResult.LockedOut).remainingSeconds)
        assertEquals(nowMs + 30_000L, lockPrefs1.lockoutUntilMs.first())

        // Simulate app restart (new AppLockPreferences instance pointing at the same DataStore)
        nowMs += 10_000L
        val lockPrefsAfterRestart = AppLockPreferences(
            dataStore = ds1,
            monotonicClockMs = { nowMs },
            bootCountProvider = { 1 },
            wallClockMs = { nowMs }
        )
        // Even the correct PIN is blocked during cooldown
        val blockedEvenCorrect = lockPrefsAfterRestart.verifyPinWithStatus("2580")
        assertTrue(blockedEvenCorrect is PinVerificationResult.LockedOut)
        assertEquals(20, (blockedEvenCorrect as PinVerificationResult.LockedOut).remainingSeconds)

        // Advance past 30s cooldown -> correct PIN succeeds and resets attempt counter
        nowMs += 20_001L
        val unlocked = lockPrefsAfterRestart.verifyPinWithStatus("2580")
        assertEquals(PinVerificationResult.Success, unlocked)
        assertEquals(0L, lockPrefsAfterRestart.lockoutUntilMs.first())

        // Fresh failure after reset starts back at attempt 1 (no immediate lockout)
        val freshWrong = lockPrefsAfterRestart.verifyPinWithStatus("9999")
        assertEquals(PinVerificationResult.Incorrect(1, 4), freshWrong)
    }
}

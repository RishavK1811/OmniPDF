package com.offlinepdf.app.data.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class FileIntegrityHelperTest {

    @Test
    fun `computeSha256 matches known SHA-256 test vectors across single and multi-chunk streams`() {
        // Empty input vector
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            FileIntegrityHelper.computeSha256(ByteArrayInputStream(ByteArray(0)))
        )

        // "abc" vector
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            FileIntegrityHelper.computeSha256(ByteArrayInputStream("abc".toByteArray(Charsets.US_ASCII)))
        )

        // Multi-chunk stream (> 8 KB) of repeated 'a' (20,000 bytes)
        val largePayload = ByteArray(20_000) { 'a'.code.toByte() }
        var chunkChecks = 0
        val digest = FileIntegrityHelper.computeSha256(ByteArrayInputStream(largePayload)) {
            chunkChecks++
        }
        assertTrue("Expected streaming reads across multiple 8 KB chunks, got $chunkChecks", chunkChecks >= 3)
        // Cross-check against MessageDigest directly
        val expected = java.security.MessageDigest.getInstance("SHA-256")
            .digest(largePayload)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, digest)
    }

    @Test
    fun `hashesMatch normalizes case whitespace colons and hyphens and rejects mismatches`() {
        val actual = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

        assertTrue(FileIntegrityHelper.hashesMatch(actual, actual))
        assertTrue(FileIntegrityHelper.hashesMatch(actual, actual.uppercase()))
        assertTrue(FileIntegrityHelper.hashesMatch(actual, "  BA78:16BF 8F01-CFEA 4141 40DE 5DAE 2223 B003 61A3 9617 7A9C B410 FF61 F200 15AD  "))

        val tampered = "ca7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertFalse(FileIntegrityHelper.hashesMatch(actual, tampered))
        assertFalse(FileIntegrityHelper.hashesMatch(actual, ""))
        assertFalse(FileIntegrityHelper.hashesMatch(actual, "ba7816bf"))
        assertFalse(FileIntegrityHelper.hashesMatch(actual, "z".repeat(64)))
    }
}

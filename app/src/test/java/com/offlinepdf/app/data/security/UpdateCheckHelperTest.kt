package com.offlinepdf.app.data.security

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateCheckHelperTest {

    @Test
    fun `buildUpdateCheckUrl appends normal numeric version`() {
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=1.2.0",
            UpdateCheckHelper.buildUpdateCheckUrl("1.2.0")
        )
    }

    @Test
    fun `buildUpdateCheckUrl strips leading v prefix case insensitively`() {
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=1.2.0",
            UpdateCheckHelper.buildUpdateCheckUrl("v1.2.0")
        )
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=2.10.4",
            UpdateCheckHelper.buildUpdateCheckUrl("V2.10.4")
        )
    }

    @Test
    fun `buildUpdateCheckUrl trims surrounding whitespace`() {
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=1.10.0",
            UpdateCheckHelper.buildUpdateCheckUrl("  v1.10.0  ")
        )
    }

    @Test
    fun `buildUpdateCheckUrl falls back to base url for blank or invalid versions`() {
        assertEquals(
            UpdateCheckHelper.UPDATE_CHECK_BASE_URL,
            UpdateCheckHelper.buildUpdateCheckUrl("")
        )
        assertEquals(
            UpdateCheckHelper.UPDATE_CHECK_BASE_URL,
            UpdateCheckHelper.buildUpdateCheckUrl("   ")
        )
        assertEquals(
            UpdateCheckHelper.UPDATE_CHECK_BASE_URL,
            UpdateCheckHelper.buildUpdateCheckUrl("v")
        )
        assertEquals(
            UpdateCheckHelper.UPDATE_CHECK_BASE_URL,
            UpdateCheckHelper.buildUpdateCheckUrl("<script>alert(1)</script>")
        )
    }

    @Test
    fun `buildUpdateCheckUrl ignores trailing non-numeric suffix`() {
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=1.2.0",
            UpdateCheckHelper.buildUpdateCheckUrl("1.2.0-debug")
        )
        assertEquals(
            "${UpdateCheckHelper.UPDATE_CHECK_BASE_URL}?v=1.2.0",
            UpdateCheckHelper.buildUpdateCheckUrl("1.2.0<script>")
        )
    }
}

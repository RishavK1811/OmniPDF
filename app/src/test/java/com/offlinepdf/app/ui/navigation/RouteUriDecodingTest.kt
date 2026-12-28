package com.offlinepdf.app.ui.navigation

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RouteUriDecodingTest {

    @Test
    fun `decodeRouteUri handles encoded special characters`() {
        val original = "content://com.android.providers.downloads/document/report 100% #2?a=1&b=2.pdf"
        val encoded = Uri.encode(original)

        val decoded = AppRoutes.decodeRouteUri(encoded)
        assertNotNull(decoded)
        assertEquals(original, decoded.toString())
        assertEquals("content", decoded?.scheme)
    }

    @Test
    fun `decodeRouteUri preserves already-decoded content uri without double decoding`() {
        val alreadyDecoded = "content://com.android.providers.downloads/document/file%20name.pdf?v=1&x=2#p3"

        val result = AppRoutes.decodeRouteUri(alreadyDecoded)
        assertNotNull(result)
        assertEquals(alreadyDecoded, result.toString())
    }

    @Test
    fun `decodeRouteUri rejects blank, schemeless, and malformed inputs`() {
        assertNull(AppRoutes.decodeRouteUri(null))
        assertNull(AppRoutes.decodeRouteUri(""))
        assertNull(AppRoutes.decodeRouteUri("   "))
        assertNull(AppRoutes.decodeRouteUri("not-a-uri"))
        assertNull(AppRoutes.decodeRouteUri("content%ZZbroken"))
        assertNull(AppRoutes.decodeRouteUri("%3A%2F%2Fmissing-scheme"))
    }
}

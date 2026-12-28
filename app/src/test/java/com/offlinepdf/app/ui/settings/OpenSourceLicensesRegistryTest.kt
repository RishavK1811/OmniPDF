package com.offlinepdf.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSourceLicensesRegistryTest {

    @Test
    fun `registry is non-empty, has no duplicate names, and has non-blank fields`() {
        val entries = OpenSourceLicensesRegistry.entries
        assertTrue("License registry must not be empty", entries.isNotEmpty())

        val names = entries.map { it.name.trim() }
        assertEquals("License entries must not contain duplicate names", names.size, names.toSet().size)

        for (entry in entries) {
            assertTrue("Entry name must not be blank", entry.name.isNotBlank())
            assertTrue("Entry credit must not be blank for ${entry.name}", entry.credit.isNotBlank())
            assertTrue("Entry license must not be blank for ${entry.name}", entry.license.isNotBlank())
            assertTrue("Entry noticeText must not be blank for ${entry.name}", entry.noticeText.isNotBlank())
        }
    }
}

package com.offlinepdf.app.ui.components

import com.offlinepdf.app.ui.tools.security.PasswordStrength
import com.offlinepdf.app.ui.tools.security.SecurityToolMode
import com.offlinepdf.app.ui.tools.security.SecurityToolViewModel
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersAndPasswordTest {

    @Test
    fun `formatFileSize formats bytes kilobytes megabytes and gigabytes cleanly`() {
        assertEquals("0 B", formatFileSize(0L))
        assertEquals("0 B", formatFileSize(-50L))
        assertEquals("512 B", formatFileSize(512L))
        assertEquals("412 KB", formatFileSize(412L * 1024L))
        assertEquals("2.4 MB", formatFileSize((2.4 * 1024.0 * 1024.0).toLong()))
        assertEquals("1.50 GB", formatFileSize((1.5 * 1024.0 * 1024.0 * 1024.0).toLong()))
    }

    @Test
    fun `evaluatePasswordStrength classifies empty weak medium and strong passwords`() {
        assertEquals(PasswordStrength.EMPTY, SecurityToolViewModel.evaluatePasswordStrength(""))
        assertEquals(PasswordStrength.WEAK, SecurityToolViewModel.evaluatePasswordStrength("abc"))
        assertEquals(PasswordStrength.MEDIUM, SecurityToolViewModel.evaluatePasswordStrength("abcdef1"))
        assertEquals(PasswordStrength.STRONG, SecurityToolViewModel.evaluatePasswordStrength("Str0ng!Pass12"))
    }

    @Test
    fun `SecurityToolMode fromArg parses valid names and defaults safely`() {
        assertEquals(SecurityToolMode.LOCK, SecurityToolMode.fromArg("LOCK"))
        assertEquals(SecurityToolMode.UNLOCK, SecurityToolMode.fromArg("unlock"))
        assertEquals(SecurityToolMode.CLEAN_METADATA, SecurityToolMode.fromArg("CLEAN_METADATA"))
        assertEquals(SecurityToolMode.LOCK, SecurityToolMode.fromArg(null))
        assertEquals(SecurityToolMode.LOCK, SecurityToolMode.fromArg("unknown"))
    }
}

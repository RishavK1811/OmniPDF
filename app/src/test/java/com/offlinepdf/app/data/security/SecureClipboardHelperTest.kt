package com.offlinepdf.app.data.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SecureClipboardHelperTest {

    private lateinit var clipboardManager: ClipboardManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.clearPrimaryClip()
    }

    @Test
    fun `clearIfHashMatches clears only when clipboard content still matches`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val helper = SecureClipboardHelper(
            clipboardManager = clipboardManager,
            isAutoClearEnabled = { true },
            appScope = scope,
            mainDispatcher = dispatcher
        )

        val secretText = "Confidential contract clause"
        val secretHash = SecureClipboardHelper.sha256Bytes(secretText)

        clipboardManager.setPrimaryClip(ClipData.newPlainText("test", secretText))
        assertTrue(helper.clearIfHashMatches(secretHash))
        val afterClear = clipboardManager.primaryClip
        assertTrue(afterClear == null || afterClear.itemCount == 0)

        // User subsequently copies unrelated text -> must NOT be erased
        val newerText = "Shopping list"
        clipboardManager.setPrimaryClip(ClipData.newPlainText("other", newerText))
        assertFalse(helper.clearIfHashMatches(secretHash))
        assertEquals(newerText, clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `copyText auto-clears after 45s when enabled and preserves if user replaced clip`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val helper = SecureClipboardHelper(
            clipboardManager = clipboardManager,
            isAutoClearEnabled = { true },
            appScope = this,
            mainDispatcher = dispatcher
        )

        val scheduled = helper.copyText("Sensitive PDF excerpt")
        assertTrue(scheduled)
        assertEquals("Sensitive PDF excerpt", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())

        // Still present before 45s
        advanceTimeBy(44_000L)
        runCurrent()
        assertEquals("Sensitive PDF excerpt", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())

        // Cleared at 45s
        advanceTimeBy(1_500L)
        runCurrent()
        val clip = clipboardManager.primaryClip
        assertTrue(clip == null || clip.itemCount == 0)

        // Now test when user copies newer content before 45s elapses
        assertTrue(helper.copyText("First secret"))
        advanceTimeBy(10_000L)
        runCurrent()
        clipboardManager.setPrimaryClip(ClipData.newPlainText("user", "User replacement"))
        advanceTimeBy(40_000L)
        runCurrent()
        assertEquals("User replacement", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `copyText skips auto-clear timer when setting is disabled`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val helper = SecureClipboardHelper(
            clipboardManager = clipboardManager,
            isAutoClearEnabled = { false },
            appScope = this,
            mainDispatcher = dispatcher
        )

        val scheduled = helper.copyText("Keep in clipboard")
        assertFalse(scheduled)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals("Keep in clipboard", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `copySensitiveText with forceAutoClear clears after 45s even when setting is disabled`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val helper = SecureClipboardHelper(
            clipboardManager = clipboardManager,
            isAutoClearEnabled = { false },
            appScope = this,
            mainDispatcher = dispatcher
        )

        val scheduled = helper.copySensitiveText(
            text = "ABCD-EFGH-JKLM-NPQR",
            label = "OmniPDF Recovery Key",
            forceAutoClear = true
        )
        assertTrue(scheduled)
        val extras = clipboardManager.primaryClip?.description?.extras
        assertTrue(extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true)
        assertEquals("ABCD-EFGH-JKLM-NPQR", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())

        advanceTimeBy(44_000L)
        runCurrent()
        assertEquals("ABCD-EFGH-JKLM-NPQR", clipboardManager.primaryClip?.getItemAt(0)?.text?.toString())

        advanceTimeBy(1_500L)
        runCurrent()
        val clearedClip = clipboardManager.primaryClip
        assertTrue(clearedClip == null || clearedClip.itemCount == 0)
    }
}

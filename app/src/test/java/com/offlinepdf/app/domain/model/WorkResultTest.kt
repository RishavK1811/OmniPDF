package com.offlinepdf.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class WorkResultTest {

    @Test
    fun `progress holds percent and message`() {
        val result: WorkResult<String> = WorkResult.Progress(percent = 45, message = "Merging pages...")
        val progress = result as WorkResult.Progress

        assertEquals(45, progress.percent)
        assertEquals("Merging pages...", progress.message)
    }

    @Test
    fun `success holds typed payload`() {
        val result: WorkResult<Int> = WorkResult.Success(data = 12)
        val success = result as WorkResult.Success

        assertEquals(12, success.data)
    }

    @Test
    fun `error holds message and optional throwable`() {
        val cause = IllegalStateException("Corrupt PDF")
        val withCause: WorkResult<Unit> = WorkResult.Error(message = "Failed to parse", throwable = cause)
        val withoutCause: WorkResult<Unit> = WorkResult.Error(message = "Cancelled")

        assertEquals("Failed to parse", (withCause as WorkResult.Error).message)
        assertSame(cause, withCause.throwable)
        assertEquals("Cancelled", (withoutCause as WorkResult.Error).message)
        assertNull(withoutCause.throwable)
    }
}

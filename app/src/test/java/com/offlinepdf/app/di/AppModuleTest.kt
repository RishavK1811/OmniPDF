package com.offlinepdf.app.di

import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AppModuleTest {

    @Test
    fun `provideIoDispatcher returns Dispatchers IO`() {
        val dispatcher = AppModule.provideIoDispatcher()

        assertSame(Dispatchers.IO, dispatcher)
    }

    @Test
    fun `IoDispatcher qualifier has binary retention`() {
        val retention = IoDispatcher::class.java.getAnnotation(Retention::class.java)

        assertEquals(AnnotationRetention.BINARY, retention?.value)
    }
}

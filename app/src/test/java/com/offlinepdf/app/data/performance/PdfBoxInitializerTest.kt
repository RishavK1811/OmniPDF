package com.offlinepdf.app.data.performance

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class PdfBoxInitializerTest {

    @Before
    fun setUp() {
        PdfBoxInitializer.resetForTest()
    }

    @After
    fun tearDown() {
        PdfBoxInitializer.resetForTest()
    }

    @Test
    fun `awaitInitialized is a safe no-op when initialization was never scheduled`() = runBlocking {
        assertFalse(PdfBoxInitializer.isInitialized())
        PdfBoxInitializer.awaitInitialized()
        assertFalse(PdfBoxInitializer.isInitialized())
    }

    @Test
    fun `ensureInitializedInternal is idempotent across repeated calls`() {
        val calls = AtomicInteger(0)

        PdfBoxInitializer.ensureInitializedInternal { calls.incrementAndGet() }
        PdfBoxInitializer.ensureInitializedInternal { calls.incrementAndGet() }
        PdfBoxInitializer.ensureInitializedInternal { calls.incrementAndGet() }

        assertTrue(PdfBoxInitializer.isInitialized())
        assertEquals(1, calls.get())
    }

    @Test
    fun `concurrent callers execute initialization strictly once`() = runBlocking {
        val calls = AtomicInteger(0)
        val startGate = CountDownLatch(1)

        val jobs = (1..8).map {
            async(Dispatchers.Default) {
                startGate.await()
                PdfBoxInitializer.ensureInitializedInternal {
                    Thread.sleep(25)
                    calls.incrementAndGet()
                }
            }
        }
        startGate.countDown()
        jobs.awaitAll()

        assertTrue(PdfBoxInitializer.isInitialized())
        assertEquals(1, calls.get())
    }

    @Test
    fun `async initialization awaits cleanly and retries after transient failure`() = runBlocking {
        val calls = AtomicInteger(0)

        // First attempt throws; state must remain uninitialized so retry succeeds.
        val firstJob = PdfBoxInitializer.ensureInitializedAsyncInternal(this, Dispatchers.Default) {
            calls.incrementAndGet()
            throw IllegalStateException("Transient failure")
        }
        firstJob?.join()
        PdfBoxInitializer.awaitInitialized()
        assertFalse(PdfBoxInitializer.isInitialized())
        assertEquals(1, calls.get())

        val secondJob = PdfBoxInitializer.ensureInitializedAsyncInternal(this, Dispatchers.Default) {
            calls.incrementAndGet()
        }
        PdfBoxInitializer.awaitInitialized()
        secondJob?.join()
        assertTrue(PdfBoxInitializer.isInitialized())
        assertEquals(2, calls.get())

        // Subsequent async call is a no-op.
        val thirdJob = PdfBoxInitializer.ensureInitializedAsyncInternal(this, Dispatchers.Default) {
            calls.incrementAndGet()
        }
        assertEquals(null, thirdJob)
        assertEquals(2, calls.get())
    }
}

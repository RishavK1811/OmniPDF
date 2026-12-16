package com.offlinepdf.app.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRangeParserTest {

    @Test
    fun `parses valid single pages and ranges into zero-based IntRanges`() {
        val result = PdfBoxEngine.parsePageRanges("1-3, 5, 7-9", totalPages = 10)

        assertTrue(result.isSuccess)
        assertEquals(
            listOf(0..2, 4..4, 6..8),
            result.getOrThrow()
        )
    }

    @Test
    fun `trims extra whitespace around tokens and hyphens`() {
        val result = PdfBoxEngine.parsePageRanges("  1 - 2 ,  4 , 6 - 6  ", totalPages = 6)

        assertTrue(result.isSuccess)
        assertEquals(
            listOf(0..1, 3..3, 5..5),
            result.getOrThrow()
        )
    }

    @Test
    fun `rejects blank expression`() {
        val result = PdfBoxEngine.parsePageRanges("   ", totalPages = 5)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects empty comma segment`() {
        val result = PdfBoxEngine.parsePageRanges("1-2, , 4", totalPages = 5)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects reversed range`() {
        val result = PdfBoxEngine.parsePageRanges("5-2", totalPages = 10)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects non-numeric tokens`() {
        val result = PdfBoxEngine.parsePageRanges("1-3, abc", totalPages = 10)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects malformed multi-hyphen range`() {
        val result = PdfBoxEngine.parsePageRanges("1-2-3", totalPages = 10)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects page numbers below 1`() {
        val result = PdfBoxEngine.parsePageRanges("0-2", totalPages = 5)

        assertTrue(result.isFailure)
    }

    @Test
    fun `rejects out-of-bounds page numbers`() {
        val singleOut = PdfBoxEngine.parsePageRanges("6", totalPages = 5)
        val rangeOut = PdfBoxEngine.parsePageRanges("3-7", totalPages = 5)

        assertTrue(singleOut.isFailure)
        assertTrue(rangeOut.isFailure)
    }

    @Test
    fun `rejects invalid totalPages below 1`() {
        val result = PdfBoxEngine.parsePageRanges("1", totalPages = 0)

        assertTrue(result.isFailure)
    }
}

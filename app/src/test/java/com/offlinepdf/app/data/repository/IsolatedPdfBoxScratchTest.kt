package com.offlinepdf.app.data.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IsolatedPdfBoxScratchTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `concurrent isolated pdfbox scratch dirs do not delete each other on cleanup`() {
        val scratchRoot = File(tempFolder.root, "work_temp/pdfbox_scratch")
        val opDirA = FileStorageHelper.createIsolatedPdfBoxScratchDirUnder(scratchRoot)
        val opDirB = FileStorageHelper.createIsolatedPdfBoxScratchDirUnder(scratchRoot)

        assertTrue(opDirA.name.startsWith("op_"))
        assertTrue(opDirB.name.startsWith("op_"))
        assertTrue(opDirA.canonicalPath != opDirB.canonicalPath)

        val tmpA1 = File(opDirA, "PDFBox111.tmp").apply { writeBytes(ByteArray(2048)) }
        val tmpA2 = File(opDirA, "nested/PDFBox222.tmp").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024))
        }
        val tmpB1 = File(opDirB, "PDFBox333.tmp").apply { writeBytes(ByteArray(4096)) }

        try {
            // Operation A finishes and cleans up its isolated op_* directory in finally.
            FileStorageHelper.deleteIsolatedPdfBoxScratchDir(scratchRoot, opDirA)

            assertFalse(opDirA.exists())
            assertFalse(tmpA1.exists())
            assertFalse(tmpA2.exists())

            // Operation B's concurrent scratch directory and files must remain intact.
            assertTrue(opDirB.exists())
            assertTrue(tmpB1.exists())
            assertTrue(tmpB1.length() == 4096L)
        } finally {
            FileStorageHelper.deleteIsolatedPdfBoxScratchDir(scratchRoot, opDirB)
        }

        assertFalse(opDirB.exists())
        assertFalse(tmpB1.exists())
        assertTrue(scratchRoot.listFiles().isNullOrEmpty())
    }
}

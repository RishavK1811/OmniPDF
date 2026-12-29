package com.offlinepdf.app.data.nativebridge

import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.omnipdf_core.rustEngineVersion

class RustBridgeSmokeTest {

    @Test
    fun rustEngineVersion_returnsExpectedPrefix() {
        val version = rustEngineVersion()
        assertTrue(
            "Expected version starting with 'omnipdf-core/', got '$version'",
            version.startsWith("omnipdf-core/")
        )
    }
}

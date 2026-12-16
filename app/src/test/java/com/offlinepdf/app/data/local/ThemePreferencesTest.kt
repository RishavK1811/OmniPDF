package com.offlinepdf.app.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ThemePreferencesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parseThemePreference falls back cleanly to SYSTEM for null or unknown values`() {
        assertEquals(ThemePreference.SYSTEM, ThemePreferences.parseThemePreference(null))
        assertEquals(ThemePreference.SYSTEM, ThemePreferences.parseThemePreference(""))
        assertEquals(ThemePreference.SYSTEM, ThemePreferences.parseThemePreference("NEON"))
        assertEquals(ThemePreference.SYSTEM, ThemePreferences.parseThemePreference("SYSTEM"))
        assertEquals(ThemePreference.DARK, ThemePreferences.parseThemePreference("DARK"))
        assertEquals(ThemePreference.LIGHT, ThemePreferences.parseThemePreference("LIGHT"))
    }

    @Test
    fun `ThemePreference exposes expected editorial labels`() {
        assertEquals(
            listOf("System", "Dark", "Light"),
            ThemePreference.entries.map { it.label }
        )
    }

    @Test
    fun `ThemePreferences persists and emits selected theme preference`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "theme_test.preferences_pb") }
        )
        val prefs = ThemePreferences(dataStore)

        assertEquals(ThemePreference.SYSTEM, prefs.themePreference.first())

        prefs.setThemePreference(ThemePreference.LIGHT)
        assertEquals(ThemePreference.LIGHT, prefs.themePreference.first())

        prefs.setThemePreference(ThemePreference.DARK)
        assertEquals(ThemePreference.DARK, prefs.themePreference.first())
    }
}

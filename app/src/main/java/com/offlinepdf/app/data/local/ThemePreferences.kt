package com.offlinepdf.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light")
}

private val Context.themeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "theme_prefs"
)

@Singleton
class ThemePreferences internal constructor(
    private val dataStore: DataStore<Preferences>
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context.themeDataStore)

    val themePreference: Flow<ThemePreference> = dataStore.data.map { prefs ->
        parseThemePreference(prefs[KEY_THEME_PREF])
    }

    suspend fun setThemePreference(preference: ThemePreference) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_PREF] = preference.name
        }
    }

    companion object {
        private val KEY_THEME_PREF = stringPreferencesKey("theme_preference")

        fun parseThemePreference(raw: String?): ThemePreference {
            return ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.SYSTEM
        }
    }
}

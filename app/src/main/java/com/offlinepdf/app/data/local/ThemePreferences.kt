package com.offlinepdf.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.offlinepdf.app.ui.theme.AppFontOption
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
    name = "theme_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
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

    val appFontOption: Flow<AppFontOption> = dataStore.data.map { prefs ->
        parseAppFontOption(prefs[KEY_APP_FONT_OPTION])
    }

    val keepScreenOn: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_KEEP_SCREEN_ON] ?: false
    }

    val horizontalPageMode: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_HORIZONTAL_PAGE_MODE] ?: false
    }

    suspend fun setThemePreference(preference: ThemePreference) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_PREF] = preference.name
        }
    }

    suspend fun setAppFontOption(option: AppFontOption) {
        dataStore.edit { prefs ->
            prefs[KEY_APP_FONT_OPTION] = option.name
        }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_KEEP_SCREEN_ON] = enabled
        }
    }

    suspend fun setHorizontalPageMode(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HORIZONTAL_PAGE_MODE] = enabled
        }
    }

    companion object {
        private val KEY_THEME_PREF = stringPreferencesKey("theme_preference")
        private val KEY_APP_FONT_OPTION = stringPreferencesKey("app_font_option")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val KEY_HORIZONTAL_PAGE_MODE = booleanPreferencesKey("horizontal_page_mode")

        fun parseThemePreference(raw: String?): ThemePreference {
            return ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.SYSTEM
        }

        fun parseAppFontOption(raw: String?): AppFontOption {
            return AppFontOption.entries.firstOrNull { it.name == raw }
                ?: AppFontOption.PLUS_JAKARTA_SANS
        }
    }
}

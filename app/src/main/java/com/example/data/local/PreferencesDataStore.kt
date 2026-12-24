package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.local.entity.AppSettingsEntity
import com.example.data.model.DateFormatOption
import com.example.data.model.ThemeMode
import com.example.util.CrashLogHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "rohan_edits_prefs")

class PreferencesDataStore(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DATE_FORMAT = stringPreferencesKey("date_format")
        val CURRENCY_SYMBOL = stringPreferencesKey("currency_symbol")
        val CONFIRM_BEFORE_DELETE = booleanPreferencesKey("confirm_before_delete")
        val DEADLINE_REMINDERS_ENABLED = booleanPreferencesKey("deadline_reminders_enabled")
    }

    val settingsFlow: Flow<AppSettingsEntity> = context.settingsDataStore.data
        .catch { err ->
            if (err is IOException) {
                CrashLogHelper.recordError(
                    context = context,
                    category = "PREFS_READ_ERROR",
                    message = "Failed reading DataStore preferences; using safe defaults.",
                    throwable = err
                )
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs ->
            AppSettingsEntity(
                id = 1,
                themeMode = ThemeMode.fromName(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name).name,
                dateFormat = DateFormatOption.fromName(prefs[Keys.DATE_FORMAT]).name,
                currencySymbol = prefs[Keys.CURRENCY_SYMBOL]?.takeIf { it.isNotBlank() }?.take(6) ?: "₹",
                confirmBeforeDelete = prefs[Keys.CONFIRM_BEFORE_DELETE] ?: true,
                deadlineRemindersEnabled = prefs[Keys.DEADLINE_REMINDERS_ENABLED] ?: false
            )
        }

    suspend fun updateSettings(settings: AppSettingsEntity) {
        val validTheme = ThemeMode.fromName(settings.themeMode).name
        val validDateFormat = DateFormatOption.fromName(settings.dateFormat).name
        val validCurrency = settings.currencySymbol.trim().ifBlank { "₹" }.take(6)
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = validTheme
            prefs[Keys.DATE_FORMAT] = validDateFormat
            prefs[Keys.CURRENCY_SYMBOL] = validCurrency
            prefs[Keys.CONFIRM_BEFORE_DELETE] = settings.confirmBeforeDelete
            prefs[Keys.DEADLINE_REMINDERS_ENABLED] = settings.deadlineRemindersEnabled
        }
    }
}

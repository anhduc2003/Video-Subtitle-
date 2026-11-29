package dev.videosub.vi.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.videosub.vi.pipeline.MaskStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "videosub_settings")

data class AppSettings(
    val providerId: String,
    val baseUrl: String,
    val model: String,
    val maskStyle: MaskStyle = MaskStyle.SOLID,
    val hasApiKey: Boolean = false,
)

data class CloudEndpoint(val baseUrl: String, val model: String)

/**
 * Preferences for the translation backend, keyed per provider so switching between an
 * OpenAI-compatible endpoint and a Kiro gateway keeps each one's URL and model.
 *
 * Defaults come from the app container, which reads them off the provider registry; this package
 * never names a concrete provider.
 */
class SettingsRepository(
    private val context: Context,
    private val providerDefaults: Map<String, CloudEndpoint>,
    private val defaultProviderId: String,
) {

    private val secrets = SecretStore(context)

    val initial: AppSettings = AppSettings(
        providerId = defaultProviderId,
        baseUrl = providerDefaults[defaultProviderId]?.baseUrl.orEmpty(),
        model = providerDefaults[defaultProviderId]?.model.orEmpty(),
        hasApiKey = secrets.hasApiKey(),
    )

    val settings: Flow<AppSettings> = context.settingsDataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { preferences ->
        val providerId = preferences[KEY_PROVIDER] ?: defaultProviderId
        val defaults = providerDefaults[providerId] ?: CloudEndpoint("", "")
        AppSettings(
            providerId = providerId,
            baseUrl = preferences[baseUrlKey(providerId)] ?: defaults.baseUrl,
            model = preferences[modelKey(providerId)] ?: defaults.model,
            maskStyle = preferences[KEY_MASK_STYLE]
                ?.let { runCatching { MaskStyle.valueOf(it) }.getOrNull() }
                ?: MaskStyle.SOLID,
            hasApiKey = secrets.hasApiKey(),
        )
    }

    suspend fun setProvider(providerId: String) {
        runCatching { context.settingsDataStore.edit { it[KEY_PROVIDER] = providerId } }
    }

    suspend fun setEndpoint(providerId: String, baseUrl: String, model: String) {
        runCatching {
            context.settingsDataStore.edit { preferences ->
                preferences[baseUrlKey(providerId)] = baseUrl.trim()
                preferences[modelKey(providerId)] = model.trim()
            }
        }
    }

    suspend fun setMaskStyle(style: MaskStyle) {
        runCatching { context.settingsDataStore.edit { it[KEY_MASK_STYLE] = style.name } }
    }

    suspend fun saveApiKey(value: String) {
        runCatching { secrets.saveApiKey(value) }
        touchSecretVersion()
    }

    fun apiKey(): String = runCatching { secrets.apiKey() }.getOrDefault("")

    suspend fun clearApiKey() {
        runCatching { secrets.clear() }
        touchSecretVersion()
    }

    /** DataStore cannot see SharedPreferences, so a key change nudges the flow to re-emit. */
    private suspend fun touchSecretVersion() {
        runCatching {
            context.settingsDataStore.edit { preferences ->
                preferences[KEY_SECRET_VERSION] = System.currentTimeMillis().toString()
            }
        }
    }

    private fun baseUrlKey(providerId: String): Preferences.Key<String> =
        stringPreferencesKey("base_url_$providerId")

    private fun modelKey(providerId: String): Preferences.Key<String> =
        stringPreferencesKey("model_$providerId")

    private companion object {
        val KEY_PROVIDER = stringPreferencesKey("provider_id")
        val KEY_MASK_STYLE = stringPreferencesKey("mask_style")
        val KEY_SECRET_VERSION = stringPreferencesKey("secret_version")
    }
}

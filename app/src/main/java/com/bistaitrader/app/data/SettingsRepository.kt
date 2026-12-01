package com.bistaitrader.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.bistaitrader.app.security.KeyCipher
import com.bistaitrader.core.backtest.DailyRules
import com.bistaitrader.core.bot.BotSettings
import com.bistaitrader.core.data.DataSettings
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import com.bistaitrader.core.strategy.StrategyId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class NotifyMode(val title: String) { SOUND("Sesli"), SILENT("Sessiz"), OFF("Kapalı") }

@Serializable
data class AppSettings(
    val watchlist: List<String> = Watchlists.DEFAULT,
    val timeframe: Timeframe = Timeframe.D1,
    val costs: CostModel = CostModel(),
    val rules: BistRules = BistRules.DEFAULT,
    val bot: BotSettings = BotSettings(),
    /** Manual strategy choice per symbol (overrides the validation choice). */
    val strategyOverride: Map<String, StrategyId> = emptyMap(),
    val initialBalance: Double = 100_000.0,
    val notifyMode: NotifyMode = NotifyMode.SOUND,
    /** Notifications muted until this time (UTC ms); Long.MAX_VALUE = indefinitely. */
    val mutedUntil: Long = 0,
    val foregroundWatch: Boolean = false,
    val licensedUrl: String = "",
    val publicFallbackApproved: Boolean = false,
) {
    val dailyRules: DailyRules get() = DailyRules(bot.dailyTargetPct, bot.dailyLossLimitPct, bot.flattenBeforeClose)
}

/** DataStore-backed settings. The API key is stored only encrypted (Android Keystore). */
class SettingsRepository(private val store: DataStore<Preferences>, private val cipher: KeyCipher) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val K_SETTINGS = stringPreferencesKey("settings_json")
    private val K_KEY = stringPreferencesKey("api_key_encrypted")
    private val K_LAST_CHECK = longPreferencesKey("last_check")
    private val K_ONBOARDED = booleanPreferencesKey("battery_hint_seen")

    val settings: Flow<AppSettings> = store.data.map { p -> decode(p[K_SETTINGS]) }
    val hasApiKey: Flow<Boolean> = store.data.map { !it[K_KEY].isNullOrBlank() }
    val lastCheck: Flow<Long> = store.data.map { it[K_LAST_CHECK] ?: 0L }
    val batteryHintSeen: Flow<Boolean> = store.data.map { it[K_ONBOARDED] ?: false }

    private fun decode(s: String?): AppSettings = s?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() } ?: AppSettings()

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(f: (AppSettings) -> AppSettings) {
        store.edit { p -> p[K_SETTINGS] = json.encodeToString(f(decode(p[K_SETTINGS]))) }
    }

    suspend fun setApiKey(key: String?) {
        store.edit { p -> if (key.isNullOrBlank()) p.remove(K_KEY) else p[K_KEY] = cipher.encrypt(key) }
    }

    suspend fun dataSettings(): DataSettings {
        val s = current()
        val key = store.data.first()[K_KEY]?.let { cipher.decrypt(it) }.orEmpty()
        return DataSettings(s.licensedUrl, key, s.publicFallbackApproved)
    }

    suspend fun markChecked(now: Long) { store.edit { it[K_LAST_CHECK] = now } }
    suspend fun markBatteryHintSeen() { store.edit { it[K_ONBOARDED] = true } }
}

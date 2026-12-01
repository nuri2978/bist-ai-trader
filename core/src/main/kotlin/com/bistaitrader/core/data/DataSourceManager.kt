package com.bistaitrader.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the user has configured for data. */
data class DataSettings(
    /** Licensed API address; blank = not configured. */
    val licensedUrl: String = "",
    /** Decrypted key (kept only in memory; stored encrypted with Android Keystore). */
    val licensedKey: String = "",
    /**
     * The user explicitly allowed using the public sites while the licensed API is failing.
     * Never set automatically.
     */
    val publicFallbackApproved: Boolean = false,
) {
    val licensedConfigured: Boolean get() = licensedUrl.isNotBlank() && licensedKey.isNotBlank()
}

sealed interface SelectionState {
    data object Public : SelectionState
    data object Licensed : SelectionState
    /** The licensed API failed: the app asks the user instead of silently switching to sites. */
    data class LicensedFailing(val error: DataSourceException) : SelectionState
    data object PublicByUserChoice : SelectionState
}

/**
 * Automatic source selection:
 *  1) a licensed API is configured → ONLY that API is used;
 *  2) otherwise → "Personal use – public sites" mode ([PublicWebProvider] with failover).
 * If the licensed API fails, the state becomes [SelectionState.LicensedFailing] and the caller
 * must ask the user; the public sites are used only after [DataSettings.publicFallbackApproved].
 */
class DataSourceManager(
    private val publicProvider: PublicWebProvider,
    private val licensedFactory: (url: String, key: String) -> LicensedApiProvider,
) {
    private val _state = MutableStateFlow<SelectionState>(SelectionState.Public)
    val state: StateFlow<SelectionState> = _state.asStateFlow()
    private var licensed: Pair<String, LicensedApiProvider>? = null

    /** Provider to use now, or null when the user has to decide first. */
    fun provider(settings: DataSettings): MarketDataProvider? {
        if (!settings.licensedConfigured) {
            licensed = null
            _state.value = SelectionState.Public
            return publicProvider
        }
        val cur = _state.value
        if (cur is SelectionState.LicensedFailing) {
            return if (settings.publicFallbackApproved) { _state.value = SelectionState.PublicByUserChoice; publicProvider } else null
        }
        if (cur is SelectionState.PublicByUserChoice && settings.publicFallbackApproved) return publicProvider
        val id = settings.licensedUrl + "#" + settings.licensedKey.hashCode()
        val p = licensed?.takeIf { it.first == id }?.second ?: licensedFactory(settings.licensedUrl, settings.licensedKey).also { licensed = id to it }
        _state.value = SelectionState.Licensed
        return p
    }

    /** Called by the repository when the licensed API throws. */
    fun reportLicensedFailure(e: DataSourceException) { _state.value = SelectionState.LicensedFailing(e) }

    /** "Tekrar dene": go back to the licensed API. */
    fun retryLicensed() { _state.value = SelectionState.Licensed }
}

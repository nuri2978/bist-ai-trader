package com.bistaitrader.app.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bistaitrader.app.AppContainer
import com.bistaitrader.app.background.SessionWatchService
import com.bistaitrader.app.data.AppSettings
import com.bistaitrader.app.data.SignalView
import com.bistaitrader.app.data.TradingRepository
import com.bistaitrader.core.backtest.EvaluationReport
import com.bistaitrader.core.data.DataSourceException
import com.bistaitrader.core.data.LicensedApiProvider
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import com.bistaitrader.core.portfolio.OrderRequest
import com.bistaitrader.core.portfolio.PortfolioEvent
import com.bistaitrader.core.portfolio.PortfolioState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DetailState(
    val symbol: String = "",
    val timeframe: Timeframe = Timeframe.D1,
    val candles: List<Candle> = emptyList(),
    val signal: SignalView? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

class AppViewModel(private val c: AppContainer) : ViewModel() {
    /** App clock (System time in production, fixed in tests). */
    fun now(): Long = c.clock()

    private val repo: TradingRepository = c.trading

    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val hasApiKey = c.settings.hasApiKey.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val lastCheck = c.settings.lastCheck.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)
    val portfolio: StateFlow<PortfolioState> = repo.portfolio.stateIn(viewModelScope, SharingStarted.Eagerly, PortfolioState())
    val reports: StateFlow<Map<String, EvaluationReport>> = repo.reports.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val quotes = repo.quotes
    val source = repo.source
    val selection = repo.selection
    val botStatus = repo.botStatus
    val signalEvents = repo.signalEvents.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val sourceEvents = repo.sourceEvents.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    fun clearMessage() { _message.value = null }

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _detail = MutableStateFlow(DetailState())
    val detail: StateFlow<DetailState> = _detail.asStateFlow()

    private fun launchSafe(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: TradingRepository.NeedsDecision) { _message.value = "Lisanslı API hata veriyor. Ayarlar'dan tekrar deneyin veya site moduna izin verin." }
        catch (e: DataSourceException) { _message.value = e.userMessage() }
        catch (e: IllegalArgumentException) { _message.value = e.message }
        catch (e: Exception) { _message.value = "Hata: ${e.message ?: e.javaClass.simpleName}" }
    }

    fun refreshWatchlist() = launchSafe {
        _busy.value = true
        try { repo.refreshQuotes(settings.value.watchlist) } finally { _busy.value = false }
    }

    fun openDetail(symbol: String, tf: Timeframe? = null) = launchSafe {
        val t = tf ?: settings.value.timeframe
        _detail.value = DetailState(symbol, t, loading = true)
        try {
            val bars = repo.bars(symbol, t)
            _detail.value = DetailState(symbol, t, bars, if (Watchlists.isIndex(symbol)) null else repo.signal(symbol, t, bars))
        } catch (e: Exception) {
            _detail.value = DetailState(symbol, t, error = (e as? DataSourceException)?.userMessage() ?: e.message)
            if (e is CancellationException) throw e
        }
    }

    fun evaluate(symbol: String, tf: Timeframe) = launchSafe {
        _busy.value = true
        try {
            val r = repo.evaluate(symbol, tf)
            _message.value = "${r.symbol}: değerlendirme tamamlandı (${r.bars} mum)"
        } finally { _busy.value = false }
    }

    fun placeOrder(req: OrderRequest, after: () -> Unit = {}) = launchSafe {
        val ev = repo.placeOrder(req)
        _message.value = ev.firstOrNull()?.let {
            when (it) {
                is PortfolioEvent.Rejected -> "Emir reddedildi: ${it.reason}"
                is PortfolioEvent.Filled -> "Emir gerçekleşti: ${it.trade.qty} lot @ ${com.bistaitrader.core.format.Fmt.price(it.trade.price)} ₺"
                else -> null
            }
        } ?: "Emir bekliyor (seans dışında veya limit fiyatına ulaşılmadı)"
        after()
    }

    fun cancelOrder(id: Long) = launchSafe { repo.cancelOrder(id); _message.value = "Emir iptal edildi" }
    fun resetPortfolio(balance: Double) = launchSafe { repo.resetPortfolio(balance); _message.value = "Portföy sıfırlandı" }

    fun updateSettings(f: (AppSettings) -> AppSettings) = launchSafe { c.settings.update(f) }

    /** Turning automatic trading on runs the check immediately (it does not wait 15 minutes). */
    fun setBotEnabled(on: Boolean) = launchSafe {
        c.settings.update { it.copy(bot = it.bot.copy(enabled = on)) }
        if (on) runCheckNow()
    }

    fun runCheckNow() = launchSafe {
        _busy.value = true
        try { _message.value = repo.runCycle() } finally { _busy.value = false }
    }

    fun setForegroundWatch(context: Context, on: Boolean) = launchSafe {
        c.settings.update { it.copy(foregroundWatch = on) }
        val s = c.settings.current()
        if (on) {
            SessionWatchService.startIfInSession(context, s)
            if (s.rules.calendar.phase(c.clock()) == com.bistaitrader.core.market.SessionPhase.CLOSED)
                _message.value = "Seans kapalı; izleme seans saatlerinde uygulama açıldığında başlar"
        } else SessionWatchService.stop(context)
    }

    fun saveLicensed(url: String, key: String?) = launchSafe {
        c.settings.update { it.copy(licensedUrl = url.trim(), publicFallbackApproved = false) }
        if (key != null) c.settings.setApiKey(key.trim())
        c.manager.retryLicensed()
        _message.value = if (url.isBlank()) "Lisanslı API kaldırıldı: herkese açık site modu" else "Lisanslı API kaydedildi"
    }

    fun clearLicensed() = launchSafe {
        c.settings.update { it.copy(licensedUrl = "", publicFallbackApproved = false) }
        c.settings.setApiKey(null)
        _message.value = "Lisanslı API kaldırıldı: herkese açık site modu"
    }

    /** "Bağlantıyı test et". */
    fun testLicensed() = launchSafe {
        val ds = c.settings.dataSettings()
        if (!ds.licensedConfigured) { _message.value = "Önce API adresi ve anahtarı girin"; return@launchSafe }
        val r = LicensedApiProvider(ds.licensedUrl, ds.licensedKey, c.http).ping()
        _message.value = "Bağlantı başarılı: ${r.source} · ${if (r.realtime) "gerçek zamanlı" else "${r.delayMinutes} dk gecikmeli"}"
    }

    fun retryLicensed() = launchSafe { c.settings.update { it.copy(publicFallbackApproved = false) }; repo.retryLicensed() }
    fun approvePublicFallback() = launchSafe { c.settings.update { it.copy(publicFallbackApproved = true) } }

    class Factory(private val c: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(c) as T
    }
}

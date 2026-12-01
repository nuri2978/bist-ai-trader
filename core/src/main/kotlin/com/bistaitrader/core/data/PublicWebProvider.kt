package com.bistaitrader.core.data

import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.DataMode
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** One public website that serves delayed prices through the JSON its own pages use. */
interface PublicSource {
    val name: String
    /** Site's own statement of the delay (BIST data for the public is usually 15 min). */
    val delayMinutes: Int
    fun supports(tf: Timeframe): Boolean
    suspend fun bars(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): List<Candle>
    suspend fun quote(symbol: String): Quote
}

sealed interface SourceEvent {
    data class Switched(val from: String?, val to: String) : SourceEvent
    data class Failed(val source: String, val error: DataSourceException) : SourceEvent
    data class StructureChanged(val source: String) : SourceEvent
}

/**
 * "Kişisel kullanım – açık kaynak" mode: tries [sources] in order (the last one that worked
 * first) and fails over like the crypto app's exchange failover. A source answering 429/403
 * backs off exponentially and the next one is used; a source whose response no longer parses
 * is reported as "changed" — the app never crashes on it.
 */
class PublicWebProvider(
    private val sources: List<PublicSource>,
    private val limiter: RateLimiter = RateLimiter(),
) : MarketDataProvider {
    private val _active = MutableStateFlow<PublicSource?>(null)
    val active: StateFlow<PublicSource?> = _active.asStateFlow()
    private val _events = MutableSharedFlow<SourceEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<SourceEvent> = _events.asSharedFlow()
    private val changed = HashSet<String>()

    val sourceNames: List<String> get() = sources.map { it.name }
    fun changedSources(): Set<String> = changed.toSet()

    override val sourceName: String get() = _active.value?.name ?: sources.firstOrNull()?.name ?: "—"
    override val mode = DataMode.PUBLIC_WEB
    override val isRealtime = false
    override val delayMinutes: Int get() = (_active.value ?: sources.firstOrNull())?.delayMinutes ?: 15

    private fun ordered(tf: Timeframe?): List<PublicSource> {
        val cur = _active.value
        return sources.filter { tf == null || it.supports(tf) }.sortedBy { if (it === cur) -1 else sources.indexOf(it) }
    }

    private suspend fun <T> withSource(symbol: String, tf: Timeframe?, block: suspend (PublicSource) -> T): T {
        val errors = LinkedHashMap<String, DataSourceException>()
        val candidates = ordered(tf)
        if (candidates.isEmpty()) throw DataSourceException.NotSupported("bu zaman dilimini sunan kaynak yok (${tf?.label})")
        for (s in candidates) {
            if (limiter.isBackingOff(s.name)) { errors[s.name] = DataSourceException.RateLimited(429, null); continue }
            val wait = limiter.waitMs(s.name, symbol)
            // Short waits (gap between requests) are slept; a repeated request for the same symbol
            // inside its window is refused so that the caller serves its cache instead.
            if (wait > MAX_SLEEP_MS) throw DataSourceException.Throttled(wait)
            if (wait > 0) delay(wait)
            limiter.recordRequest(s.name, symbol)
            try {
                val r = block(s)
                limiter.recordSuccess(s.name)
                changed.remove(s.name)
                if (_active.value !== s) {
                    val from = _active.value?.name
                    _active.value = s
                    _events.tryEmit(SourceEvent.Switched(from, s.name))
                }
                return r
            } catch (e: CancellationException) {
                throw e
            } catch (e: DataSourceException) {
                errors[s.name] = e
                when (e) {
                    is DataSourceException.RateLimited -> limiter.recordRateLimited(s.name, e.retryAfterSec)
                    is DataSourceException.SourceChanged -> { changed += s.name; _events.tryEmit(SourceEvent.StructureChanged(s.name)) }
                    else -> {}
                }
                _events.tryEmit(SourceEvent.Failed(s.name, e))
            } catch (e: Exception) {
                // Any unexpected parsing problem is treated as a structure change, never a crash.
                val sc = DataSourceException.SourceChanged(s.name, e.javaClass.simpleName)
                errors[s.name] = sc
                changed += s.name
                _events.tryEmit(SourceEvent.StructureChanged(s.name))
            }
        }
        throw DataSourceException.AllSourcesFailed(errors)
    }

    override suspend fun bars(symbol: String, timeframe: Timeframe, fromMs: Long, toMs: Long): List<Candle> =
        withSource(symbol, timeframe) { it.bars(symbol, timeframe, fromMs, toMs) }

    override suspend fun quote(symbol: String): Quote = withSource(symbol, null) { it.quote(symbol) }

    companion object { const val MAX_SLEEP_MS = 5_000L }

    /** Fetches the same window from two sources (if available) to compare them. */
    suspend fun crossCheck(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): Double? {
        val two = ordered(tf).filter { !limiter.isBackingOff(it.name) }.take(2)
        if (two.size < 2) return null
        val a = runCatching { two[0].bars(symbol, tf, fromMs, toMs) }.getOrNull() ?: return null
        val b = runCatching { two[1].bars(symbol, tf, fromMs, toMs) }.getOrNull() ?: return null
        return BarValidator.maxDifferencePct(a, b)
    }
}

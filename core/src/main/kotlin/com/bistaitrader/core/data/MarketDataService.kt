package com.bistaitrader.core.data

import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.SourceStatus
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Bar cache (Room on the phone, in-memory in tests). Keyed by source, so sources never mix. */
interface BarStore {
    suspend fun lastTime(source: String, symbol: String, tf: Timeframe): Long?
    suspend fun firstTime(source: String, symbol: String, tf: Timeframe): Long?
    suspend fun upsert(source: String, symbol: String, tf: Timeframe, bars: List<Candle>)
    suspend fun latest(source: String, symbol: String, tf: Timeframe, limit: Int): List<Candle>
    suspend fun trim(source: String, symbol: String, tf: Timeframe, keep: Int)
    suspend fun clear(source: String, symbol: String, tf: Timeframe)
}

class InMemoryBarStore : BarStore {
    private val map = ConcurrentHashMap<String, java.util.TreeMap<Long, Candle>>()
    private fun k(s: String, sym: String, tf: Timeframe) = "$s|$sym|${tf.code}"
    private fun m(s: String, sym: String, tf: Timeframe) = map.getOrPut(k(s, sym, tf)) { java.util.TreeMap() }
    override suspend fun lastTime(source: String, symbol: String, tf: Timeframe) = synchronized(this) { m(source, symbol, tf).lastEntry()?.key }
    override suspend fun firstTime(source: String, symbol: String, tf: Timeframe) = synchronized(this) { m(source, symbol, tf).firstEntry()?.key }
    override suspend fun upsert(source: String, symbol: String, tf: Timeframe, bars: List<Candle>) = synchronized(this) { bars.forEach { m(source, symbol, tf)[it.time] = it } }
    override suspend fun latest(source: String, symbol: String, tf: Timeframe, limit: Int) = synchronized(this) { m(source, symbol, tf).values.toList().takeLast(limit) }
    override suspend fun trim(source: String, symbol: String, tf: Timeframe, keep: Int) = synchronized(this) {
        val t = m(source, symbol, tf); while (t.size > keep) t.pollFirstEntry()
    }
    override suspend fun clear(source: String, symbol: String, tf: Timeframe) = synchronized(this) { m(source, symbol, tf).clear() }
}

/**
 * Cache-first access to bars:
 *  - history is downloaded once; afterwards only bars newer than the newest stored bar are fetched;
 *  - a symbol/timeframe is fetched at most once per [minIntervalMs] (default 1 min) —
 *    inside that window the cached bars are returned;
 *  - only closed, validated bars are stored (see [BarValidator]).
 */
class MarketDataService(
    private val store: BarStore,
    private val rules: () -> BistRules,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minIntervalMs: Long = 60_000L,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val lastFetch = ConcurrentHashMap<String, Long>()
    private val lastIssues = ConcurrentHashMap<String, List<String>>()

    fun issues(symbol: String, tf: Timeframe): List<String> = lastIssues["$symbol|${tf.code}"].orEmpty()

    /** Days of history requested on the first download. */
    fun historyDays(tf: Timeframe) = when (tf) {
        Timeframe.M15 -> 60
        Timeframe.H1 -> 365
        Timeframe.D1 -> 365 * 5
    }

    /**
     * Returns up to [limit] closed bars from the cache after refreshing it from [provider]
     * when allowed. Network errors are rethrown only when nothing is cached.
     */
    suspend fun bars(provider: MarketDataProvider, symbol: String, tf: Timeframe, limit: Int, force: Boolean = false): List<Candle> {
        val src = provider.sourceKey()
        val key = "$src|$symbol|${tf.code}"
        return locks.getOrPut(key) { Mutex() }.withLock {
            val now = clock()
            val recently = (lastFetch[key] ?: 0L) + minIntervalMs > now
            if (!recently || force) {
                try {
                    refresh(provider, src, symbol, tf, now)
                    lastFetch[key] = now
                } catch (e: DataSourceException) {
                    lastFetch[key] = now
                    if (store.lastTime(src, symbol, tf) == null) throw e
                }
            }
            store.latest(src, symbol, tf, limit)
        }
    }

    private suspend fun refresh(provider: MarketDataProvider, src: String, symbol: String, tf: Timeframe, now: Long) {
        // A bar is complete in the source once its end + the source delay has passed.
        val visibleNow = now - provider.delayMinutes * 60_000L
        val last = store.lastTime(src, symbol, tf)
        if (last != null && tf.intraday && last + 2 * tf.millis > visibleNow) return // no newer bar can be closed yet
        // Re-request a few stored bars as overlap: it detects a switch to a source whose prices
        // differ (e.g. dividend-adjusted vs. raw), in which case history is downloaded again.
        val overlap = store.latest(src, symbol, tf, OVERLAP)
        val from = overlap.firstOrNull()?.time ?: (now - historyDays(tf) * 86_400_000L)
        val raw = provider.bars(symbol, tf, from, visibleNow)
        val v = BarValidator.validate(raw, tf, rules(), closedBefore = visibleNow, checkTicks = !Watchlists.isIndex(symbol))
        val issues = v.issues.toMutableList()
        val diff = if (overlap.isNotEmpty()) BarValidator.maxDifferencePct(overlap, v.bars) else null
        if (diff != null && diff > BarValidator.CROSS_SOURCE_WARN_PCT) {
            issues += "Kaynaklar arası fiyat farkı %${"%.1f".format(diff)}: geçmiş yeniden indirildi"
            store.clear(src, symbol, tf)
            val full = provider.bars(symbol, tf, now - historyDays(tf) * 86_400_000L, visibleNow)
            val v2 = BarValidator.validate(full, tf, rules(), closedBefore = visibleNow, checkTicks = !Watchlists.isIndex(symbol))
            if (v2.bars.isNotEmpty()) store.upsert(src, symbol, tf, v2.bars)
        } else if (v.bars.isNotEmpty()) {
            store.upsert(src, symbol, tf, v.bars)
        }
        lastIssues["$symbol|${tf.code}"] = issues
        store.trim(src, symbol, tf, keep = 20_000)
    }

    companion object {
        const val OVERLAP = 3
    }

    fun status(provider: MarketDataProvider, lastBar: Candle?, tf: Timeframe, warning: String? = null) = SourceStatus(
        sourceName = provider.sourceName,
        mode = provider.mode.title,
        isRealtime = provider.isRealtime,
        delayMinutes = provider.delayMinutes,
        lastDataTime = lastBar?.let { BarValidator.endOf(it, tf, rules()) },
        warning = warning,
    )
}

/** Cache key of a provider: licensed data and site data are never mixed. */
fun MarketDataProvider.sourceKey(): String = when (this) {
    is PublicWebProvider -> "public"
    else -> "licensed"
}

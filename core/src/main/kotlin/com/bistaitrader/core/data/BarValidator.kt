package com.bistaitrader.core.data

import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.TradingCalendar
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import kotlin.math.abs

/**
 * Checks incoming bars before they are stored:
 *  - non-finite / non-positive prices, negative volume  → dropped
 *  - OHLC inconsistency (high < max(open, close, low) or low > min(open, close)) → dropped
 *  - unsorted order → sorted; duplicates → the last copy wins
 *  - intraday bars outside the trading session / on holidays → dropped
 *  - bars that are not closed yet (open + timeframe > [closedBefore]) → dropped (never stored)
 *  - prices off the tick grid → kept (sites often show dividend/split-adjusted prices) but counted
 */
object BarValidator {
    data class Result(val bars: List<Candle>, val issues: List<String>, val offTick: Int)

    /** [checkTicks] = false for index values, which are not traded on the tick grid. */
    fun validate(raw: List<Candle>, tf: Timeframe, rules: BistRules, closedBefore: Long, checkTicks: Boolean = true): Result {
        val issues = ArrayList<String>()
        var bad = 0; var outside = 0; var forming = 0
        val ok = raw.filter { c ->
            val finite = listOf(c.open, c.high, c.low, c.close).all { it.isFinite() && it > 0 } && c.volume.isFinite() && c.volume >= 0 && c.time > 0
            val consistent = finite && c.high >= maxOf(c.open, c.close, c.low) && c.low <= minOf(c.open, c.close)
            if (!consistent) { bad++; return@filter false }
            if (tf.intraday && !rules.calendar.barInSession(c.time, tf.minutes)) { outside++; return@filter false }
            if (!tf.intraday && !rules.calendar.isTradingDay(TradingCalendar.localDate(c.time))) { outside++; return@filter false }
            if (endOf(c, tf, rules) > closedBefore) { forming++; return@filter false }
            true
        }
        val sorted = raw.zipWithNext().any { (a, b) -> b.time < a.time }
        if (sorted) issues += "Mumlar sırasız geldi, sıralandı"
        val dedup = ok.associateBy { it.time }.values.sortedBy { it.time }
        if (dedup.size < ok.size) issues += "${ok.size - dedup.size} tekrar eden mum çıkarıldı"
        if (bad > 0) issues += "$bad tutarsız OHLC mumu çıkarıldı"
        if (outside > 0) issues += "$outside seans dışı mum çıkarıldı"
        if (forming > 0) issues += "$forming oluşmakta olan mum alınmadı"
        if (tf.intraday) {
            val misaligned = dedup.count { (it.time / 60_000L) % tf.minutes != 0L }
            if (misaligned > 0) issues += "$misaligned mum zaman dilimine hizalı değil"
        }
        val offTick = if (checkTicks) dedup.count { !rules.ticks.isOnTick(it.close) } else 0
        if (offTick > 0) issues += "$offTick mum kapanışı fiyat adımına uymuyor (düzeltilmiş fiyat olabilir)"
        return Result(dedup, issues, offTick)
    }

    /** Moment a bar is complete: open + timeframe (intraday) or the day's closing-session end (daily). */
    fun endOf(c: Candle, tf: Timeframe, rules: BistRules): Long =
        if (tf.intraday) c.time + tf.millis
        else rules.calendar.closingEndMs(TradingCalendar.localDate(c.time))

    /**
     * Compares the closes of bars present in both series. Returns the largest relative
     * difference in %, or null if they do not overlap.
     */
    fun maxDifferencePct(a: List<Candle>, b: List<Candle>): Double? {
        val bm = b.associateBy { it.time }
        val diffs = a.mapNotNull { x -> bm[x.time]?.let { y -> abs(x.close / y.close - 1) * 100 } }
        return diffs.maxOrNull()
    }

    const val CROSS_SOURCE_WARN_PCT = 2.0
}

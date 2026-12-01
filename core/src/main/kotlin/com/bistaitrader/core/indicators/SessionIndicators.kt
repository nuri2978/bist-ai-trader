package com.bistaitrader.core.indicators

import com.bistaitrader.core.market.TradingCalendar
import com.bistaitrader.core.model.Candle

/** Indicators that depend on the trading day (intraday bars). */
object SessionIndicators {

    /** Day index of each bar (bars of the same Istanbul trading day share a key). */
    fun dayKeys(candles: List<Candle>): List<Long> = candles.map { TradingCalendar.localDate(it.time).toEpochDay() }

    /**
     * Session-anchored VWAP using the typical price (H+L+C)/3, reset every trading day.
     * Bars with zero volume contribute nothing; the VWAP is null until volume appears.
     */
    fun vwap(candles: List<Candle>): List<Double?> {
        val keys = dayKeys(candles)
        val out = MutableList<Double?>(candles.size) { null }
        var pv = 0.0
        var v = 0.0
        for (i in candles.indices) {
            if (i == 0 || keys[i] != keys[i - 1]) { pv = 0.0; v = 0.0 }
            val c = candles[i]
            pv += (c.high + c.low + c.close) / 3 * c.volume
            v += c.volume
            out[i] = if (v > 0) pv / v else null
        }
        return out
    }

    /**
     * Opening range of each day: high/low of the first [bars] bars of the day. Values are
     * null for the bars INSIDE the range (not yet known) and set from the bar after it.
     */
    fun openingRange(candles: List<Candle>, bars: Int): Pair<List<Double?>, List<Double?>> {
        val keys = dayKeys(candles)
        val hi = MutableList<Double?>(candles.size) { null }
        val lo = MutableList<Double?>(candles.size) { null }
        var start = 0
        var rh = Double.NaN
        var rl = Double.NaN
        for (i in candles.indices) {
            if (i == 0 || keys[i] != keys[i - 1]) { start = i; rh = Double.NaN; rl = Double.NaN }
            val k = i - start
            if (k < bars) {
                rh = if (rh.isNaN()) candles[i].high else maxOf(rh, candles[i].high)
                rl = if (rl.isNaN()) candles[i].low else minOf(rl, candles[i].low)
            } else {
                hi[i] = rh; lo[i] = rl
            }
        }
        return hi to lo
    }

    /** Index of the bar within its day (0 = first bar of the day). */
    fun barOfDay(candles: List<Candle>): IntArray {
        val keys = dayKeys(candles)
        val out = IntArray(candles.size)
        for (i in candles.indices) out[i] = if (i == 0 || keys[i] != keys[i - 1]) 0 else out[i - 1] + 1
        return out
    }

    /** True for the last bar of each trading day present in the data. */
    fun lastBarOfDay(candles: List<Candle>): BooleanArray {
        val keys = dayKeys(candles)
        return BooleanArray(candles.size) { i -> i == candles.lastIndex || keys[i + 1] != keys[i] }
    }
}

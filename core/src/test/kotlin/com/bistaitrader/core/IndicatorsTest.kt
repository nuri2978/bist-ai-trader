package com.bistaitrader.core

import com.bistaitrader.core.indicators.Indicators
import com.bistaitrader.core.indicators.SessionIndicators
import com.bistaitrader.core.model.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndicatorsTest {
    // Series from Wilder's RSI worked example (StockCharts ChartSchool). Their table rounds the
    // intermediate averages (→ 70.53); the expected values below are the exact Wilder results,
    // cross-checked with an independent Python implementation, and stay within 0.1 of the table.
    private val closes = listOf(
        44.34, 44.09, 44.15, 43.61, 44.33, 44.83, 45.10, 45.42, 45.84, 46.08, 45.89, 46.03, 45.61, 46.28, 46.28,
        46.00, 46.03, 46.41, 46.22, 45.64, 46.21, 46.25, 45.71, 46.45, 45.78, 45.35, 44.03, 44.18, 44.22, 44.57,
        43.42, 42.66, 43.13,
    )

    @Test fun rsiMatchesWilderReference() {
        val r = Indicators.rsi(closes, 14)
        assertNull(r[13])
        assertEquals(70.4641, r[14]!!, 1e-4)
        assertEquals(66.2496, r[15]!!, 1e-4)
        assertEquals(66.4809, r[16]!!, 1e-4)
        assertEquals(37.7888, r[32]!!, 1e-4)
        assertEquals(70.53, r[14]!!, 0.1) // published (rounded) table value
    }

    @Test fun smaAndEma() {
        val v = listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
        assertEquals(listOf(null, null, 2.0, 3.0, 4.0, 5.0), Indicators.sma(v, 3))
        val e = Indicators.ema(v, 3) // seed = SMA(1,2,3)=2, k=0.5
        assertEquals(2.0, e[2]!!, 1e-12)
        assertEquals(3.0, e[3]!!, 1e-12)
        assertEquals(4.0, e[4]!!, 1e-12)
    }

    @Test fun bollingerUsesPopulationStdDev() {
        val v = listOf(2.0, 4.0, 4.0, 4.0, 5.0, 5.0, 7.0, 9.0) // mean 5, population sd 2
        val b = Indicators.bollinger(v, 8, 2.0)
        assertEquals(5.0, b.middle[7]!!, 1e-12)
        assertEquals(9.0, b.upper[7]!!, 1e-12)
        assertEquals(1.0, b.lower[7]!!, 1e-12)
    }

    @Test fun macdOfLinearSeriesConverges() {
        val v = (0 until 200).map { 100.0 + it }
        val m = Indicators.macd(v)
        // For a straight line EMA lag = (n−1)/2 · slope → MACD = (25−11)/2 = 7, histogram → 0.
        assertEquals(7.0, m.macd.last()!!, 1e-6)
        assertEquals(0.0, m.histogram.last()!!, 1e-6)
    }

    @Test fun vwapResetsEachDay() {
        val d1 = TestData.ms("2026-11-02", "10:00"); val d2 = TestData.ms("2026-11-03", "10:00")
        val c = listOf(
            Candle(d1, 10.0, 12.0, 8.0, 10.0, 100.0),
            Candle(d1 + 900_000, 10.0, 22.0, 18.0, 20.0, 300.0),
            Candle(d2, 50.0, 51.0, 49.0, 50.0, 10.0),
        )
        val v = SessionIndicators.vwap(c)
        assertEquals(10.0, v[0]!!, 1e-9)
        assertEquals((10 * 100 + 20 * 300) / 400.0, v[1]!!, 1e-9)
        assertEquals(50.0, v[2]!!, 1e-9)
    }

    @Test fun openingRangeKnownAfterFirstBars() {
        val c = TestData.intraday("2026-11-02", 2) { 100.0 + it }
        val (hi, lo) = SessionIndicators.openingRange(c, 2)
        assertNull(hi[0]); assertNull(hi[1])
        assertEquals(c[1].high, hi[2]!!, 1e-9)
        assertEquals(c[0].low, lo[2]!!, 1e-9)
        assertNull(hi[32]) // new day
    }
}

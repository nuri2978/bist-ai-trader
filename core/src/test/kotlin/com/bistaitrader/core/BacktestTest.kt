package com.bistaitrader.core

import com.bistaitrader.core.backtest.BacktestConfig
import com.bistaitrader.core.backtest.Backtester
import com.bistaitrader.core.backtest.DailyRules
import com.bistaitrader.core.backtest.Evaluator
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.strategy.StrategyContext
import com.bistaitrader.core.strategy.StrategyId
import com.bistaitrader.core.strategy.Strategies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BacktestTest {
    private val noCost = CostModel(commissionRate = 0.0, bsmvRate = 0.0, exchangeFeeRate = 0.0, slippageTicks = 0)
    private val rules = BistRules.DEFAULT

    private fun cfg(tf: Timeframe = Timeframe.D1, costs: CostModel = noCost, tp: Double = 0.0, sl: Double = 0.0, delay: Int = 0, daily: DailyRules = DailyRules(0.0, 0.0, false)) =
        BacktestConfig(tf, costs, rules, delay, daily, tp, sl, initialCapital = 100_000.0)

    private fun day(i: Int) = TestData.ms("2026-11-02") + i * 86_400_000L // 2–6 Nov 2026 are weekdays

    @Test fun signalExecutesAtNextOpenAndCostsAreNet() {
        val c = listOf(
            Candle(day(0), 100.0, 100.0, 100.0, 100.0, 1.0),
            Candle(day(1), 100.0, 110.0, 100.0, 110.0, 1.0),
            Candle(day(2), 110.0, 110.0, 110.0, 110.0, 1.0),
        )
        val r = Backtester(cfg()).run(c, intArrayOf(1, 1, 1))
        assertEquals(10.0, r.totalReturnPct, 1e-9)
        val costs = CostModel(commissionRate = 0.002, bsmvRate = 0.05, exchangeFeeRate = 0.000025, slippageTicks = 0)
        val rc = Backtester(cfg(costs = costs)).run(c, intArrayOf(1, 1, 1))
        assertEquals(costs.netReturnPct(100.0, 110.0), rc.totalReturnPct, 0.01)
        assertTrue(rc.feesPaid > 0)
        assertEquals(1, rc.trades)
    }

    @Test fun takeProfitAndStopLossAreNetAndStopFirst() {
        val c = listOf(
            Candle(day(0), 100.0, 100.0, 100.0, 100.0, 1.0),
            Candle(day(1), 100.0, 100.0, 100.0, 100.0, 1.0),  // entry at 100
            Candle(day(2), 100.0, 106.0, 94.0, 100.0, 1.0),   // both TP 5 % and SL 5 % touched → stop assumed
            Candle(day(3), 100.0, 100.0, 100.0, 100.0, 1.0),
        )
        val r = Backtester(cfg(tp = 5.0, sl = 5.0)).run(c, intArrayOf(1, 1, 1, 1))
        assertEquals(-5.0, r.totalReturnPct, 0.01)
        val tpOnly = Backtester(cfg(tp = 5.0)).run(c, intArrayOf(1, 1, 1, 1))
        assertEquals(5.0, tpOnly.totalReturnPct, 0.01)
    }

    @Test fun gapOpenFillsAtTheOpenNotAtTheLevel() {
        val c = listOf(
            Candle(day(0), 100.0, 100.0, 100.0, 100.0, 1.0),
            Candle(day(1), 100.0, 100.0, 100.0, 100.0, 1.0),
            Candle(day(2), 90.0, 91.0, 89.0, 90.0, 1.0),     // gaps through the 5 % stop
            Candle(day(3), 90.0, 90.0, 90.0, 90.0, 1.0),
        )
        val r = Backtester(cfg(sl = 5.0)).run(c, intArrayOf(1, 1, 1, 1))
        assertEquals(-10.0, r.totalReturnPct, 0.01)
    }

    @Test fun afterTpExitWaitsForANewSignal() {
        val c = (0 until 6).map { Candle(day(it), 100.0 + it * 3, 100.0 + it * 3 + 6, 100.0 + it * 3, 100.0 + it * 3, 1.0) }
        val r = Backtester(cfg(tp = 2.0)).run(c, intArrayOf(1, 1, 1, 1, 1, 1))
        assertEquals(1, r.trades) // stays out for the rest of the same BUY zone
    }

    @Test fun dataDelayPostponesExecution() {
        val c = TestData.intraday("2026-11-02", 1) { 100.0 + it * 0.5 }
        val desired = IntArray(c.size) { if (it >= 3) 1 else 0 }
        val fast = Backtester(cfg(Timeframe.M15)).run(c, desired)
        val slow = Backtester(cfg(Timeframe.M15, delay = 15)).run(c, desired)
        // 15-minute delay on 15-minute bars → entry one bar later at a higher price in a rising market.
        assertTrue(slow.totalReturnPct < fast.totalReturnPct)
    }

    @Test fun dailyTargetStopsNewEntriesAndLossLimitCloses() {
        // Day 1: price jumps +3 % right after entry → target reached; strategy flips 0/1 but no re-entry that day.
        val c = TestData.intraday("2026-11-02", 2) { i -> if (i in 2..31) 103.0 else 100.0 }
        val desired = IntArray(c.size) { i -> if (i % 4 == 0 || i % 4 == 1) 1 else 0 }
        val withTarget = Backtester(cfg(Timeframe.M15, daily = DailyRules(1.0, 0.0, true))).run(c, desired)
        val without = Backtester(cfg(Timeframe.M15, daily = DailyRules(0.0, 0.0, true))).run(c, desired)
        assertTrue(withTarget.trades < without.trades)

        val drop = TestData.intraday("2026-11-02", 1) { i -> if (i >= 3) 97.0 - i * 0.01 else 100.0 }
        val hold = IntArray(drop.size) { 1 }
        val limited = Backtester(cfg(Timeframe.M15, daily = DailyRules(0.0, 1.0, true))).run(drop, hold)
        assertEquals(1, limited.trades)
        assertTrue(limited.exposurePct < 50)
    }

    @Test fun intradayPositionsAreFlatAtTheClose() {
        val c = TestData.intraday("2026-11-02", 2) { 100.0 + (it % 32) * 0.1 }
        val r = Backtester(cfg(Timeframe.M15, daily = DailyRules(0.0, 0.0, true))).run(c, IntArray(c.size) { 1 })
        assertEquals(2, r.trades) // one round trip per day
        assertEquals(2, r.tradingDays)
    }

    @Test fun targetHitRateCountsDays() {
        val c = (0 until 5).map { i -> val p = 100.0 * Math.pow(1.02, i.toDouble()); Candle(day(i).let { if (i >= 5) it else it }, p, p, p, p, 1.0) }
        val r = Backtester(cfg().copy(buyAndHold = true, daily = DailyRules(1.0, 0.0, false))).run(c, IntArray(5) { 1 })
        assertTrue(r.targetHitRatePct > 50)
        assertEquals(5, r.tradingDays)
    }

    @Test fun evaluatorChoosesOnValidationAndReportsTest() {
        val c = TestData.daily("2023-01-02", 900) { TestData.wave(it, 100.0, 8.0, 30.0, 0.02) }
        val idx = TestData.daily("2023-01-02", 900) { 10_000.0 + it }
        val costs = CostModel()
        val rep = Evaluator.evaluate("TEST", c, idx, BacktestConfig(Timeframe.D1, costs, rules), "test", 0L)
        assertEquals(c[(900 * 0.8).toInt()].time, rep.testFrom)
        assertTrue(rep.strategies.isNotEmpty())
        assertNotNull(rep.buyHoldIndex)
        rep.selected?.let { sel ->
            val best = rep.strategies.filter { it.validation.trades >= Evaluator.MIN_TRADES && it.validation.avgDailyReturnPct > 0 }
                .maxBy { it.validation.avgDailyReturnPct }
            assertEquals(best.id, sel)
            assertNotNull(rep.exit)
        }
        assertTrue(rep.verdict().contains("garanti etmez") || rep.selected == null)
    }

    @Test fun evaluatorStaysInCashWhenNothingIsPositive() {
        val c = TestData.daily("2023-01-02", 900) { 200.0 * Math.pow(0.998, it.toDouble()) } // steady decline
        val rep = Evaluator.evaluate("DOWN", c, null, BacktestConfig(Timeframe.D1, CostModel(), rules), "test", 0L,
            listOf(StrategyId.EMA_TREND, StrategyId.MACD))
        assertNull(rep.selected)
        assertTrue(rep.verdict().contains("nakitte"))
    }

    @Test fun strategiesUseOnlyPastBars() {
        val c = TestData.daily("2023-01-02", 400) { TestData.wave(it) }
        val full = StrategyContext.of(c, Timeframe.D1, null)
        val part = StrategyContext.of(c.subList(0, 300), Timeframe.D1, null)
        for (id in listOf(StrategyId.EMA_TREND, StrategyId.MACD, StrategyId.RSI_REVERSION, StrategyId.BOLLINGER_REVERSION)) {
            val a = Strategies.positions(id, full); val b = Strategies.positions(id, part)
            for (i in 0 until 300) assertEquals("$id @ $i", b[i], a[i])
        }
    }
}

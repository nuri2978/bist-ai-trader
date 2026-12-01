package com.bistaitrader.core.backtest

import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.market.RoundMode
import com.bistaitrader.core.market.TradingCalendar
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.sqrt

/** Daily target logic, all values in NET % of the equity at the start of the day. */
@Serializable
data class DailyRules(
    /** Stop opening new positions once the day's net result reaches this (e.g. 1.0 = %1). 0 = off. */
    val targetPct: Double = 1.0,
    /** Close everything and stop for the day once the day's net result falls to −this. 0 = off. */
    val lossLimitPct: Double = 1.0,
    /** Close intraday positions in the last bar before the session close. */
    val flattenAtClose: Boolean = true,
)

@Serializable
data class BacktestConfig(
    val timeframe: Timeframe,
    val costs: CostModel,
    val rules: BistRules,
    /** Data delay of the source: a signal is acted on only once the bar is visible. */
    val delayMinutes: Int = 0,
    val daily: DailyRules = DailyRules(),
    /** Net % take-profit / stop-loss after both sides' costs (0 = none). */
    val takeProfitPct: Double = 0.0,
    val stopLossPct: Double = 0.0,
    val initialCapital: Double = 100_000.0,
    /** Treat the strategy as buy-and-hold (enter at the first bar, never exit). */
    val buyAndHold: Boolean = false,
)

@Serializable
data class DayResult(val date: String, val returnPct: Double)

@Serializable
data class BacktestResult(
    val totalReturnPct: Double,
    val trades: Int,
    val winRatePct: Double,
    val maxDrawdownPct: Double,
    val exposurePct: Double,
    val tradingDays: Int,
    /** Share of trading days whose NET return reached [DailyRules.targetPct]. */
    val targetHitRatePct: Double,
    val avgDailyReturnPct: Double,
    val worstDayPct: Double,
    val bestDayPct: Double,
    val dailySharpe: Double,
    val feesPaid: Double,
    val days: List<DayResult> = emptyList(),
    val equityCurve: List<Double> = emptyList(),
) {
    companion object {
        val EMPTY = BacktestResult(0.0, 0, 0.0, 0.0, 0.0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }
}

/**
 * Bar-by-bar simulation of one long-only position with whole shares.
 *
 * Execution model (all prices on the tick grid):
 *  - A signal decided at the close of bar i becomes visible [BacktestConfig.delayMinutes] later.
 *    The order fills at the OPEN of the first bar that starts at or after that moment, moved
 *    by [CostModel.slippageTicks] ticks against us (buy up / sell down).
 *  - Take-profit / stop-loss are resting orders at the gross prices that give the requested
 *    NET %; they are checked inside every bar with its high/low. If the bar opens beyond the
 *    level (gap) the fill is the open. If both could trigger in one bar, the stop is assumed first.
 *  - After a TP/SL exit the strategy must turn flat (0) before it may enter again.
 *  - Daily target / loss limit / end-of-day flattening as in [DailyRules] (intraday frames).
 *  - Equity is marked at liquidation value (close × qty − selling costs), so every number is NET.
 */
class Backtester(private val cfg: BacktestConfig) {
    private val cal: TradingCalendar get() = cfg.rules.calendar
    private val ticks get() = cfg.rules.ticks

    fun run(candles: List<Candle>, desired: IntArray, from: Int = 0, to: Int = candles.size, curvePoints: Int = 150): BacktestResult {
        if (to - from < 2) return BacktestResult.EMPTY
        val intraday = cfg.timeframe.intraday
        val costs = cfg.costs
        var cash = cfg.initialCapital
        var qty = 0L
        var entryPrice = 0.0
        var entryCash = 0.0
        var fees = 0.0
        var trades = 0
        var wins = 0
        var armed = true
        var barsIn = 0
        var pending: Int? = null          // desired state waiting for execution
        var pendingAt = Long.MAX_VALUE    // earliest bar open time at which it may execute
        var peak = cfg.initialCapital
        var maxDd = 0.0
        val curve = ArrayList<Double>()
        val every = max(1, (to - from) / curvePoints)
        val days = ArrayList<DayResult>()
        var dayKey = TradingCalendar.localDate(candles[from].time)
        var dayStartEquity = cfg.initialCapital
        var dayBlocked = false   // target reached or loss limit hit → no new entries today
        val tpPct = cfg.takeProfitPct
        val slPct = cfg.stopLossPct

        fun equityAt(price: Double) = cash + if (qty > 0) costs.sellCash(price, qty) else 0.0

        fun buy(price: Double) {
            val px = ticks.round(price, RoundMode.UP)
            val q = costs.maxQty(cash, px)
            if (q <= 0) return
            val paid = costs.buyCash(px, q)
            fees += costs.cost(px * q)
            cash -= paid
            qty = q
            entryPrice = px
            entryCash = paid
        }

        fun sell(price: Double) {
            if (qty <= 0) return
            val px = ticks.round(price, RoundMode.DOWN)
            val got = costs.sellCash(px, qty)
            fees += costs.cost(px * qty)
            cash += got
            trades++
            if (got > entryCash) wins++
            qty = 0
        }

        fun slip(price: Double, up: Boolean) = ticks.shift(price, if (up) costs.slippageTicks else -costs.slippageTicks)

        for (i in from until to) {
            val c = candles[i]
            val d = TradingCalendar.localDate(c.time)
            if (d != dayKey) {
                // close the books of the previous day (equity at the previous close)
                val prevClose = candles[i - 1].close
                val eq = equityAt(prevClose)
                days += DayResult(dayKey.toString(), (eq / dayStartEquity - 1) * 100)
                dayKey = d
                dayStartEquity = eq
                dayBlocked = false
            }

            // 1) pending market order executes at this bar's open
            if (pending != null && c.time >= pendingAt) {
                if (pending == 1 && qty == 0L && !dayBlocked) buy(slip(c.open, true))
                else if (pending == 0 && qty > 0) sell(slip(c.open, false))
                pending = null
                pendingAt = Long.MAX_VALUE
            }

            // 2) resting TP / SL inside the bar
            if (qty > 0 && (tpPct > 0 || slPct > 0)) {
                var exitPx: Double? = null
                if (slPct > 0) {
                    val sl = ticks.round(costs.exitPriceForNet(entryPrice, -slPct), RoundMode.DOWN)
                    if (c.open <= sl) exitPx = c.open else if (c.low <= sl) exitPx = sl
                }
                if (exitPx == null && tpPct > 0) {
                    val tp = ticks.round(costs.exitPriceForNet(entryPrice, tpPct), RoundMode.UP)
                    if (c.open >= tp) exitPx = c.open else if (c.high >= tp) exitPx = tp
                }
                if (exitPx != null) {
                    sell(exitPx)
                    armed = false
                    pending = null
                }
            }
            if (qty > 0) barsIn++

            // 3) daily target / loss limit at the bar close (intraday frames)
            val eqClose = equityAt(c.close)
            if (intraday && !cfg.buyAndHold) {
                val dayPct = (eqClose / dayStartEquity - 1) * 100
                if (cfg.daily.lossLimitPct > 0 && dayPct <= -cfg.daily.lossLimitPct && !dayBlocked) {
                    dayBlocked = true
                    if (qty > 0) { pending = 0; pendingAt = visibleAt(c) }
                }
                if (cfg.daily.targetPct > 0 && dayPct >= cfg.daily.targetPct) dayBlocked = true
            }

            // 4) strategy decision at the close
            if (!armed && desired[i] == 0) armed = true
            val lastBar = i == to - 1
            val lastOfDay = intraday && (i + 1 >= candles.size || TradingCalendar.localDate(candles[i + 1].time) != d)
            val want = when {
                cfg.buyAndHold -> 1
                !armed -> 0
                else -> desired[i]
            }
            if (lastBar) {
                if (qty > 0) sell(c.close)   // evaluation period ends: close at the last close
            } else if (intraday && cfg.daily.flattenAtClose && lastOfDay && !cfg.buyAndHold) {
                // Market-on-close order placed in advance for the closing session.
                if (qty > 0) sell(slip(c.close, false))
                pending = null
            } else if (want == 1 && qty == 0L && pending == null && !dayBlocked) {
                pending = 1; pendingAt = visibleAt(c)
            } else if (want == 0 && qty > 0 && pending == null) {
                pending = 0; pendingAt = visibleAt(c)
            }

            val eq = equityAt(c.close)
            peak = max(peak, eq)
            maxDd = max(maxDd, (peak - eq) / peak)
            if ((i - from) % every == 0 || lastBar) curve += eq / cfg.initialCapital
        }
        val finalEq = cash + if (qty > 0) costs.sellCash(candles[to - 1].close, qty) else 0.0
        days += DayResult(dayKey.toString(), (finalEq / dayStartEquity - 1) * 100)

        val rets = days.map { it.returnPct }
        val mean = rets.average()
        val sd = sqrt(rets.sumOf { (it - mean) * (it - mean) } / rets.size)
        return BacktestResult(
            totalReturnPct = (finalEq / cfg.initialCapital - 1) * 100,
            trades = trades,
            winRatePct = if (trades > 0) wins * 100.0 / trades else 0.0,
            maxDrawdownPct = maxDd * 100,
            exposurePct = barsIn * 100.0 / (to - from),
            tradingDays = days.size,
            targetHitRatePct = days.count { it.returnPct >= cfg.daily.targetPct - 1e-9 } * 100.0 / days.size,
            avgDailyReturnPct = mean,
            worstDayPct = rets.min(),
            bestDayPct = rets.max(),
            dailySharpe = if (sd > 0) mean / sd * sqrt(252.0) else 0.0,
            feesPaid = fees,
            days = days,
            equityCurve = curve,
        )
    }

    /** Earliest open time of a bar at which a decision taken at the close of [c] can execute. */
    private fun visibleAt(c: Candle): Long {
        val closeTime = if (cfg.timeframe.intraday) c.time + cfg.timeframe.millis else c.time + 1
        return closeTime + cfg.delayMinutes * 60_000L
    }

    companion object {
        /** Index (or benchmark) buy-and-hold over the same bars WITHOUT costs, for comparison. */
        fun passive(candles: List<Candle>, from: Int, to: Int, targetPct: Double): BacktestResult {
            if (to - from < 2) return BacktestResult.EMPTY
            val start = candles[from].open
            val days = ArrayList<DayResult>()
            var dayKey = TradingCalendar.localDate(candles[from].time)
            var dayStart = start
            var peak = start
            var maxDd = 0.0
            for (i in from until to) {
                val c = candles[i]
                val d = TradingCalendar.localDate(c.time)
                if (d != dayKey) {
                    val prev = candles[i - 1].close
                    days += DayResult(dayKey.toString(), (prev / dayStart - 1) * 100)
                    dayKey = d; dayStart = prev
                }
                peak = max(peak, c.close)
                maxDd = max(maxDd, (peak - c.close) / peak)
            }
            val last = candles[to - 1].close
            days += DayResult(dayKey.toString(), (last / dayStart - 1) * 100)
            val rets = days.map { it.returnPct }
            val mean = rets.average()
            val sd = sqrt(rets.sumOf { (it - mean) * (it - mean) } / rets.size)
            return BacktestResult(
                totalReturnPct = (last / start - 1) * 100, trades = 0, winRatePct = 0.0, maxDrawdownPct = maxDd * 100,
                exposurePct = 100.0, tradingDays = days.size,
                targetHitRatePct = days.count { it.returnPct >= targetPct - 1e-9 } * 100.0 / days.size,
                avgDailyReturnPct = mean, worstDayPct = rets.min(), bestDayPct = rets.max(),
                dailySharpe = if (sd > 0) mean / sd * sqrt(252.0) else 0.0, feesPaid = 0.0, days = days,
            )
        }
    }
}

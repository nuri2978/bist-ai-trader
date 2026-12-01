package com.bistaitrader.core.backtest

import com.bistaitrader.core.ml.Features
import com.bistaitrader.core.ml.Labels
import com.bistaitrader.core.ml.LogisticModel
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.strategy.StrategyContext
import com.bistaitrader.core.strategy.StrategyId
import com.bistaitrader.core.strategy.Strategies
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class StrategyEvaluation(
    val id: StrategyId,
    val validation: BacktestResult,
    val test: BacktestResult,
) {
    /** True when the strategy beat buy-and-hold of the stock on the test period (net). */
    fun beatsBuyHold(bh: BacktestResult) = test.totalReturnPct > bh.totalReturnPct
}

@Serializable
data class ExitSuggestion(
    val takeProfitPct: Double,
    val stopLossPct: Double,
    val validation: BacktestResult,
    val test: BacktestResult,
    val testWithoutExits: BacktestResult,
)

@Serializable
data class ModelInfo(
    val model: LogisticModel,
    val buyThreshold: Double,
    val sellThreshold: Double,
    val testAccuracyPct: Double,
    val baselineAccuracyPct: Double,
    val testAuc: Double,
    val horizonBars: Int,
)

@Serializable
data class EvaluationReport(
    val symbol: String,
    val timeframe: String,
    val sourceName: String,
    val delayMinutes: Int,
    val createdAt: Long,
    val bars: Int,
    val trainFrom: Long,
    val validationFrom: Long,
    val testFrom: Long,
    val testTo: Long,
    val targetPct: Double,
    val strategies: List<StrategyEvaluation>,
    /** Strategy chosen on VALIDATION for the bot, or null = stay in cash (nothing was positive). */
    val selected: StrategyId?,
    val selectionNote: String,
    val buyHoldStock: BacktestResult,
    val buyHoldIndex: BacktestResult?,
    val exit: ExitSuggestion?,
    val model: ModelInfo?,
) {
    val selectedEval: StrategyEvaluation? get() = strategies.firstOrNull { it.id == selected }

    /** Plain-language honesty line shown with every report. */
    fun verdict(): String {
        val s = selectedEval ?: return "Doğrulama döneminde net pozitif strateji bulunamadı; bot nakitte kalır."
        val bh = buyHoldStock.totalReturnPct
        val idx = buyHoldIndex?.totalReturnPct
        return buildString {
            if (s.test.totalReturnPct <= bh) append("Seçilen strateji test döneminde al-tut'u GEÇEMEDİ. ")
            else append("Seçilen strateji test döneminde hissenin al-tut getirisini geçti. ")
            if (idx != null) {
                if (s.test.totalReturnPct <= idx) append("XU100 al-tut'u da geçemedi. ") else append("XU100 al-tut'u geçti. ")
            }
            append("Geçmiş başarı gelecekteki sonucu garanti etmez.")
        }
    }
}

/**
 * Chronological evaluation:
 *  - oldest 60 %: train the logistic model (and its thresholds);
 *  - next 20 % (validation): choose the bot's strategy and its TP/SL;
 *  - newest 20 % (test): touched once, the only numbers reported as results.
 * Costs, tick rounding, slippage and the data delay are applied everywhere.
 */
object Evaluator {
    const val TRAIN = 0.6
    const val VALIDATION = 0.2
    val TP_GRID = listOf(0.0, 1.0, 1.5, 2.0, 3.0, 5.0)
    val SL_GRID = listOf(0.0, 1.0, 1.5, 2.0, 3.0, 5.0)
    const val MIN_TRADES = 3

    fun minBars(intraday: Boolean) = if (intraday) Features.WARMUP + 400 else Features.WARMUP + 250

    fun evaluate(
        symbol: String,
        candles: List<Candle>,
        index: List<Candle>?,
        cfg: BacktestConfig,
        sourceName: String,
        now: Long,
        strategies: List<StrategyId> = StrategyId.forTimeframe(cfg.timeframe),
    ): EvaluationReport {
        val n = candles.size
        require(n >= minBars(cfg.timeframe.intraday)) { "yetersiz geçmiş veri ($n mum)" }
        val s1 = (n * TRAIN).toInt()
        val s2 = (n * (TRAIN + VALIDATION)).toInt()

        val model = trainModel(candles, index, cfg, s1, s2)
        val ctx = StrategyContext.of(candles, cfg.timeframe, index, model?.model, model?.buyThreshold ?: 0.6, model?.sellThreshold ?: 0.4)
        val bt = Backtester(cfg)
        val evals = strategies.filter { it != StrategyId.ML || model != null }.map { id ->
            val pos = Strategies.positions(id, ctx)
            StrategyEvaluation(id, bt.run(candles, pos, s1, s2), bt.run(candles, pos, s2, n))
        }
        val bhCfg = Backtester(cfg.copy(buyAndHold = true, takeProfitPct = 0.0, stopLossPct = 0.0))
        val ones = IntArray(n) { 1 }
        val bhStock = bhCfg.run(candles, ones, s2, n)
        val bhIndex = index?.let { idx ->
            val a = idx.indexOfFirst { it.time >= candles[s2].time }
            val b = idx.indexOfLast { it.time <= candles[n - 1].time } + 1
            if (a >= 0 && b - a >= 2) Backtester.passive(idx, a, b, cfg.daily.targetPct) else null
        }

        val candidates = evals.filter { it.validation.trades >= MIN_TRADES && it.validation.avgDailyReturnPct > 0 }
        val best = candidates.maxWithOrNull(compareBy<StrategyEvaluation> { it.validation.avgDailyReturnPct }.thenBy { -it.validation.maxDrawdownPct })
        val note = if (best == null) "Doğrulama döneminde en az $MIN_TRADES işlem yapıp ortalama günlük NET getirisi pozitif olan strateji yok → NAKİT."
        else "Doğrulama döneminde en yüksek ortalama günlük NET getiri: ${best.id.title}."

        val exit = best?.let { sel ->
            val pos = Strategies.positions(sel.id, ctx)
            var bestKey = Double.NEGATIVE_INFINITY
            var bestTp = 0.0; var bestSl = 0.0; var bestVal = sel.validation
            for (tp in TP_GRID) for (sl in SL_GRID) {
                val r = Backtester(cfg.copy(takeProfitPct = tp, stopLossPct = sl)).run(candles, pos, s1, s2)
                if (r.trades < MIN_TRADES) continue
                if (r.avgDailyReturnPct > bestKey + 1e-12) { bestKey = r.avgDailyReturnPct; bestTp = tp; bestSl = sl; bestVal = r }
            }
            ExitSuggestion(bestTp, bestSl, bestVal,
                Backtester(cfg.copy(takeProfitPct = bestTp, stopLossPct = bestSl)).run(candles, pos, s2, n), sel.test)
        }

        return EvaluationReport(
            symbol = symbol, timeframe = cfg.timeframe.code, sourceName = sourceName, delayMinutes = cfg.delayMinutes,
            createdAt = now, bars = n, trainFrom = candles[0].time, validationFrom = candles[s1].time,
            testFrom = candles[s2].time, testTo = candles[n - 1].time, targetPct = cfg.daily.targetPct,
            strategies = evals, selected = best?.id, selectionNote = note,
            buyHoldStock = bhStock, buyHoldIndex = bhIndex, exit = exit, model = model,
        )
    }

    private fun trainModel(candles: List<Candle>, index: List<Candle>?, cfg: BacktestConfig, s1: Int, s2: Int): ModelInfo? {
        val horizon = if (cfg.timeframe.intraday) 4 else 3
        // A move must beat a round trip of costs plus a little margin to count as "up".
        val minMove = cfg.costs.sideRate * 2 * 100 + 0.2
        val feats = Features.build(candles, Features.alignIndex(candles, index), cfg.timeframe.intraday)
        val labels = Labels.build(candles, horizon, minMove)
        val train = (0 until max(0, s1 - horizon)).filter { feats[it] != null && labels[it] != null }
        val test = (s2 until candles.size).filter { feats[it] != null && labels[it] != null }
        if (train.size < 100 || test.isEmpty() || train.map { labels[it] }.distinct().size < 2) return null
        val model = LogisticModel.train(train.map { feats[it]!! }, train.map { labels[it]!! })
        val p = train.map { model.predict(feats[it]!!) }.sorted()
        val buyTh = p[(p.size * 0.85).toInt().coerceAtMost(p.lastIndex)]
        val sellTh = p[(p.size * 0.5).toInt()]
        val tp = test.map { model.predict(feats[it]!!) }
        val ty = test.map { labels[it]!! }
        val acc = tp.zip(ty).count { (pp, y) -> (pp >= 0.5) == (y == 1) } * 100.0 / ty.size
        val base = max(ty.count { it == 1 }, ty.count { it == 0 }) * 100.0 / ty.size
        return ModelInfo(model, buyTh, sellTh, acc, base, LogisticModel.auc(tp, ty), horizon)
    }
}

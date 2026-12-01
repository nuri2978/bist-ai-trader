package com.bistaitrader.core.ml

import com.bistaitrader.core.indicators.Indicators
import com.bistaitrader.core.indicators.SessionIndicators
import com.bistaitrader.core.market.ISTANBUL
import com.bistaitrader.core.model.Candle
import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Model features, computed from closed bars only (row i uses bars 0..i, and the index
 * bar with the same open time or the latest earlier one). Null during warm-up.
 */
object Features {
    val NAMES = listOf(
        "RSI (14)", "MACD histogramı", "EMA 20'ye uzaklık", "EMA 50'ye uzaklık", "EMA 200'e uzaklık",
        "Bollinger %B", "1 mumluk getiri", "4 mumluk getiri", "Hacim z-skoru", "Oynaklık (20 mum)",
        "XU100 getirisi (4 mum)", "Günün saati",
    )
    /** Bars needed before the first feature row (EMA 200 distance is 0 until EMA 200 exists). */
    const val WARMUP = 60

    fun build(candles: List<Candle>, indexClose: List<Double?>?, intraday: Boolean): List<DoubleArray?> {
        val close = candles.map { it.close }
        val vol = candles.map { it.volume }
        val ema20 = Indicators.ema(close, 20)
        val ema50 = Indicators.ema(close, 50)
        val ema200 = Indicators.ema(close, 200)
        val rsi = Indicators.rsi(close, 14)
        val macd = Indicators.macd(close)
        val bb = Indicators.bollinger(close)
        val volSma = Indicators.sma(vol, 20)
        val rets = close.indices.map { i -> if (i == 0) 0.0 else (close[i] / close[i - 1] - 1) * 100 }
        return candles.indices.map { i ->
            if (i < WARMUP) return@map null
            val e20 = ema20[i]; val e50 = ema50[i]; val e200 = ema200[i]; val r = rsi[i]; val h = macd.histogram[i]
            val up = bb.upper[i]; val lo = bb.lower[i]; val vs = volSma[i]
            if (e20 == null || e50 == null || r == null || h == null || up == null || lo == null || vs == null) return@map null
            val c = close[i]
            val window = rets.subList(i - 19, i + 1)
            val mean = window.average()
            val sd = sqrt(window.sumOf { (it - mean) * (it - mean) } / window.size)
            var vSq = 0.0
            for (j in i - 19..i) vSq += (vol[j] - vs) * (vol[j] - vs)
            val vSd = sqrt(vSq / 20)
            val idxRet = indexClose?.let { ic ->
                val a = ic[i]; val b = ic[i - 4]
                if (a != null && b != null && b > 0) (a / b - 1) * 100 else 0.0
            } ?: 0.0
            val hour = if (intraday) {
                val t = Instant.ofEpochMilli(candles[i].time).atZone(ISTANBUL).toLocalTime()
                (t.hour + t.minute / 60.0 - 14.0) / 4.0
            } else 0.0
            doubleArrayOf(
                r / 100 - 0.5,
                h / c * 100,
                (c / e20 - 1) * 100,
                (c / e50 - 1) * 100,
                if (e200 != null) (c / e200 - 1) * 100 else 0.0,
                if (up > lo) (c - lo) / (up - lo) - 0.5 else 0.0,
                rets[i],
                (c / close[i - 4] - 1) * 100,
                if (vSd > 0) ((vol[i] - vs) / vSd).coerceIn(-5.0, 5.0) else 0.0,
                sd,
                idxRet,
                hour,
            )
        }
    }

    /** Index closes aligned to [candles] by time (latest index bar at or before each bar). */
    fun alignIndex(candles: List<Candle>, index: List<Candle>?): List<Double?>? {
        if (index.isNullOrEmpty()) return null
        val out = ArrayList<Double?>(candles.size)
        var j = -1
        for (c in candles) {
            while (j + 1 < index.size && index[j + 1].time <= c.time) j++
            out += if (j >= 0) index[j].close else null
        }
        return out
    }

    @Suppress("unused")
    private fun dayOf(c: List<Candle>) = SessionIndicators.dayKeys(c)
}

/** Label: 1 when the close [horizon] bars later is more than [minMovePct] % above this close. */
object Labels {
    fun build(candles: List<Candle>, horizon: Int, minMovePct: Double): List<Int?> =
        candles.indices.map { i ->
            if (i + horizon >= candles.size) null
            else if ((candles[i + horizon].close / candles[i].close - 1) * 100 > minMovePct) 1 else 0
        }
}

/** L2-regularised logistic regression trained with full-batch gradient descent (deterministic). */
@Serializable
data class LogisticModel(
    val weights: List<Double>,
    val bias: Double,
    val mean: List<Double>,
    val std: List<Double>,
) {
    fun predict(x: DoubleArray): Double {
        var z = bias
        for (k in x.indices) z += weights[k] * (x[k] - mean[k]) / std[k]
        return sigmoid(z)
    }

    /** Contribution of each feature to the logit (weight × standardised value). */
    fun contributions(x: DoubleArray): List<Double> = x.indices.map { k -> weights[k] * (x[k] - mean[k]) / std[k] }

    companion object {
        fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z.coerceIn(-40.0, 40.0)))

        fun train(x: List<DoubleArray>, y: List<Int>, epochs: Int = 300, lr: Double = 0.3, l2: Double = 1e-3): LogisticModel {
            require(x.isNotEmpty() && x.size == y.size)
            val d = x[0].size
            val n = x.size
            val mean = DoubleArray(d) { k -> x.sumOf { it[k] } / n }
            val std = DoubleArray(d) { k -> sqrt(x.sumOf { (it[k] - mean[k]) * (it[k] - mean[k]) } / n).takeIf { s -> s > 1e-12 } ?: 1.0 }
            val xs = x.map { row -> DoubleArray(d) { k -> (row[k] - mean[k]) / std[k] } }
            val w = DoubleArray(d)
            val avg = y.average()
            var b = ln(max(1e-6, avg) / max(1e-6, 1 - avg))
            val gw = DoubleArray(d)
            repeat(epochs) {
                gw.fill(0.0)
                var gb = 0.0
                for (i in 0 until n) {
                    var z = b
                    val r = xs[i]
                    for (k in 0 until d) z += w[k] * r[k]
                    val err = sigmoid(z) - y[i]
                    for (k in 0 until d) gw[k] += err * r[k]
                    gb += err
                }
                for (k in 0 until d) w[k] -= lr * (gw[k] / n + l2 * w[k])
                b -= lr * gb / n
            }
            return LogisticModel(w.toList(), b, mean.toList(), std.toList())
        }

        /** Area under the ROC curve (rank statistic); 0.5 = no skill. */
        fun auc(p: List<Double>, y: List<Int>): Double {
            val pos = y.count { it == 1 }; val neg = y.size - pos
            if (pos == 0 || neg == 0) return 0.5
            val order = p.indices.sortedBy { p[it] }
            var rankSum = 0.0
            var i = 0
            while (i < order.size) {
                var j = i
                while (j + 1 < order.size && p[order[j + 1]] == p[order[i]]) j++
                val avgRank = (i + j) / 2.0 + 1
                for (k in i..j) if (y[order[k]] == 1) rankSum += avgRank
                i = j + 1
            }
            return (rankSum - pos * (pos + 1) / 2.0) / (pos.toDouble() * neg)
        }
    }
}

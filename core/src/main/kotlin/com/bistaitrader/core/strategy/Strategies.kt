package com.bistaitrader.core.strategy

import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.indicators.Indicators
import com.bistaitrader.core.indicators.SessionIndicators
import com.bistaitrader.core.ml.Features
import com.bistaitrader.core.ml.LogisticModel
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import kotlinx.serialization.Serializable
import kotlin.math.abs

enum class StrategyKind { INTRADAY, DAILY, BOTH }

/**
 * Long-only strategies. Each turns closed bars into a desired position per bar
 * (1 = be long after the close of bar i, 0 = flat), using only bars 0..i.
 */
enum class StrategyId(val title: String, val description: String, val kind: StrategyKind) {
    ORB("Açılış aralığı kırılımı", "Günün ilk 30 dakikasının (15 dk'da 2 mum, 1 saatte 1 mum) tepesini kapanışla aşınca alır; aralığın dibinin altına inince veya gün sonunda satar", StrategyKind.INTRADAY),
    VWAP_REVERSION("VWAP'a dönüş", "Fiyat günlük VWAP'ın %0,6 altına inince alır, VWAP'a dönünce satar", StrategyKind.INTRADAY),
    MOMENTUM("Momentum", "Son 4 mumun getirisi +%1'i aşar ve fiyat VWAP üstündeyse alır; 4 mumluk getiri negatife dönünce veya fiyat EMA 20 altına inince satar", StrategyKind.INTRADAY),
    RSI_REVERSION("RSI dönüşü", "RSI (14) 30'un altına inince alır, 55'in üstüne çıkınca satar", StrategyKind.BOTH),
    BOLLINGER_REVERSION("Bollinger dönüşü", "Fiyat alt bandın altına inince alır, orta banda dönünce satar", StrategyKind.BOTH),
    EMA_CROSS_TREND("EMA kesişimi + trend filtresi", "EMA 20 > EMA 50 ve fiyat EMA 200 üstündeyken pozisyonda kalır", StrategyKind.INTRADAY),
    EMA_TREND("EMA 20/50/200 trend", "EMA 20 > EMA 50 ve fiyat EMA 200 üstündeyken pozisyonda kalır (günlük mumlar)", StrategyKind.DAILY),
    MACD("MACD", "MACD çizgisi sinyal çizgisinin üstündeyken pozisyonda kalır", StrategyKind.DAILY),
    RELATIVE_STRENGTH("Endekse göre göreli güç", "Hissenin 20 mumluk getirisi XU100'ünkini geçiyor ve fiyat EMA 50 üstündeyken pozisyonda kalır", StrategyKind.DAILY),
    ML("AI modeli (lojistik regresyon)", "Model olasılığı AL eşiğini geçince alır, SAT eşiğinin altına inince satar", StrategyKind.BOTH),
    BUY_HOLD("Al ve tut", "Karşılaştırma: dönem başında alır, sonuna kadar tutar", StrategyKind.BOTH);

    val selectable: Boolean get() = this != BUY_HOLD

    fun fits(tf: Timeframe): Boolean = when (kind) {
        StrategyKind.INTRADAY -> tf.intraday
        StrategyKind.DAILY -> !tf.intraday
        StrategyKind.BOTH -> true
    }

    companion object {
        fun forTimeframe(tf: Timeframe): List<StrategyId> = entries.filter { it.selectable && it.fits(tf) }
    }
}

/** Everything the strategies need, computed once per bar series. */
class StrategyContext(
    val candles: List<Candle>,
    val timeframe: Timeframe,
    /** XU100 closes aligned to [candles] (null where unknown), or null if no index data. */
    val indexClose: List<Double?>?,
    val model: LogisticModel? = null,
    val buyTh: Double = 0.6,
    val sellTh: Double = 0.4,
) {
    val close: List<Double> = candles.map { it.close }
    val ema20 by lazy { Indicators.ema(close, 20) }
    val ema50 by lazy { Indicators.ema(close, 50) }
    val ema200 by lazy { Indicators.ema(close, 200) }
    val rsi14 by lazy { Indicators.rsi(close, 14) }
    val macd by lazy { Indicators.macd(close) }
    val bollinger by lazy { Indicators.bollinger(close) }
    val vwap by lazy { SessionIndicators.vwap(candles) }
    val openingRange by lazy { SessionIndicators.openingRange(candles, if (timeframe == Timeframe.M15) 2 else 1) }
    val lastOfDay by lazy { SessionIndicators.lastBarOfDay(candles) }
    val features by lazy { Features.build(candles, indexClose, timeframe.intraday) }
    val probs: List<Double?> by lazy { features.map { f -> if (f != null && model != null) model.predict(f) else null } }

    fun ret(i: Int, n: Int): Double? = if (i - n >= 0) (close[i] / close[i - n] - 1) * 100 else null
    fun indexRet(i: Int, n: Int): Double? {
        val ic = indexClose ?: return null
        if (i - n < 0) return null
        val a = ic[i] ?: return null; val b = ic[i - n] ?: return null
        return if (b > 0) (a / b - 1) * 100 else null
    }

    companion object {
        fun of(candles: List<Candle>, tf: Timeframe, index: List<Candle>?, model: LogisticModel? = null, buyTh: Double = 0.6, sellTh: Double = 0.4) =
            StrategyContext(candles, tf, Features.alignIndex(candles, index), model, buyTh, sellTh)
    }
}

data class Reason(val text: String, /** +1 bullish, −1 bearish, 0 neutral. */ val direction: Int)

object Strategies {
    const val VWAP_GAP = 0.006
    const val MOMENTUM_PCT = 1.0

    fun positions(id: StrategyId, c: StrategyContext): IntArray {
        val n = c.candles.size
        val out = IntArray(n)
        var pos = 0
        for (i in 0 until n) {
            val close = c.close[i]
            pos = when (id) {
                StrategyId.BUY_HOLD -> 1
                StrategyId.ML -> {
                    val p = c.probs[i]
                    when {
                        p == null -> 0
                        pos == 0 && p >= c.buyTh -> 1
                        pos == 1 && p <= c.sellTh -> 0
                        else -> pos
                    }
                }
                StrategyId.ORB -> {
                    val hi = c.openingRange.first[i]; val lo = c.openingRange.second[i]
                    when {
                        hi == null || lo == null -> 0                 // range not formed yet / new day
                        c.lastOfDay[i] -> 0                           // intraday: flat at the end of the day
                        pos == 0 && close > hi -> 1
                        pos == 1 && close < lo -> 0
                        else -> pos
                    }
                }
                StrategyId.VWAP_REVERSION -> {
                    val v = c.vwap[i]
                    when {
                        v == null -> 0
                        pos == 0 && close < v * (1 - VWAP_GAP) -> 1
                        pos == 1 && close >= v -> 0
                        else -> pos
                    }
                }
                StrategyId.MOMENTUM -> {
                    val r4 = c.ret(i, 4); val v = c.vwap[i]; val e20 = c.ema20[i]
                    when {
                        r4 == null || v == null || e20 == null -> 0
                        pos == 0 && r4 > MOMENTUM_PCT && close > v -> 1
                        pos == 1 && (r4 < 0 || close < e20) -> 0
                        else -> pos
                    }
                }
                StrategyId.RSI_REVERSION -> {
                    val r = c.rsi14[i]
                    when {
                        r == null -> 0
                        pos == 0 && r < 30 -> 1
                        pos == 1 && r > 55 -> 0
                        else -> pos
                    }
                }
                StrategyId.BOLLINGER_REVERSION -> {
                    val lo = c.bollinger.lower[i]; val mid = c.bollinger.middle[i]
                    when {
                        lo == null || mid == null -> 0
                        pos == 0 && close < lo -> 1
                        pos == 1 && close >= mid -> 0
                        else -> pos
                    }
                }
                StrategyId.EMA_CROSS_TREND, StrategyId.EMA_TREND -> {
                    val a = c.ema20[i]; val b = c.ema50[i]; val e200 = c.ema200[i]
                    if (a != null && b != null && e200 != null && a > b && close > e200) 1 else 0
                }
                StrategyId.MACD -> {
                    val a = c.macd.macd[i]; val b = c.macd.signal[i]
                    if (a != null && b != null && a > b) 1 else 0
                }
                StrategyId.RELATIVE_STRENGTH -> {
                    val r = c.ret(i, 20); val ri = c.indexRet(i, 20); val e50 = c.ema50[i]
                    if (r != null && ri != null && e50 != null && r > ri && close > e50) 1 else 0
                }
            }
            out[i] = pos
        }
        return out
    }

    /** "Neden?" — the indicator values behind the stance at bar [i] (default: last bar). */
    fun explain(id: StrategyId, c: StrategyContext, i: Int = c.candles.lastIndex): List<Reason> {
        if (i < 0) return emptyList()
        val close = c.close[i]
        fun p(v: Double?) = v?.let { Fmt.price(it) } ?: "—"
        return when (id) {
            StrategyId.ML -> {
                val f = c.features[i] ?: return listOf(Reason("Model için yeterli geçmiş yok (${Features.WARMUP} mum gerekli)", 0))
                val m = c.model ?: return listOf(Reason("Model henüz eğitilmedi", 0))
                val prob = c.probs[i] ?: return emptyList()
                listOf(Reason("Yükseliş olasılığı ${Fmt.percent(prob * 100, 1).removePrefix("+")} (AL ≥ ${Fmt.number(c.buyTh * 100, 1)}, SAT ≤ ${Fmt.number(c.sellTh * 100, 1)})",
                    if (prob >= c.buyTh) 1 else if (prob <= c.sellTh) -1 else 0)) +
                    m.contributions(f).withIndex().sortedByDescending { abs(it.value) }.take(3).map { (k, contrib) ->
                        Reason("${Features.NAMES[k]}: ${Fmt.number(f[k], 2)} → ${if (contrib > 0) "yükseliş" else "düşüş"} yönünde", if (contrib > 0) 1 else -1)
                    }
            }
            StrategyId.ORB -> {
                val hi = c.openingRange.first[i]; val lo = c.openingRange.second[i]
                listOf(Reason(if (hi == null) "Açılış aralığı henüz oluşmadı" else "Fiyat ${p(close)} · aralık tepesi ${p(hi)} · dibi ${p(lo)}",
                    if (hi != null && close > hi) 1 else if (lo != null && close < lo) -1 else 0))
            }
            StrategyId.VWAP_REVERSION -> {
                val v = c.vwap[i]
                listOf(Reason("Fiyat ${p(close)} · VWAP ${p(v)} · alım eşiği ${p(v?.times(1 - VWAP_GAP))}",
                    if (v != null && close < v * (1 - VWAP_GAP)) 1 else if (v != null && close >= v) -1 else 0))
            }
            StrategyId.MOMENTUM -> {
                val r4 = c.ret(i, 4)
                listOf(
                    Reason("4 mumluk getiri ${r4?.let { Fmt.percent(it) } ?: "—"} (alım > %1)", if ((r4 ?: 0.0) > MOMENTUM_PCT) 1 else if ((r4 ?: 0.0) < 0) -1 else 0),
                    cmp("Fiyat", close, "VWAP", c.vwap[i]),
                )
            }
            StrategyId.RSI_REVERSION -> {
                val r = c.rsi14[i]
                listOf(Reason("RSI (14) ${r?.let { Fmt.number(it, 1) } ?: "—"} (alım < 30, satış > 55)", if (r != null && r < 30) 1 else if (r != null && r > 55) -1 else 0))
            }
            StrategyId.BOLLINGER_REVERSION -> listOf(
                Reason("Fiyat ${p(close)} · alt bant ${p(c.bollinger.lower[i])} · orta bant ${p(c.bollinger.middle[i])}",
                    when {
                        c.bollinger.lower[i]?.let { close < it } == true -> 1
                        c.bollinger.middle[i]?.let { close >= it } == true -> -1
                        else -> 0
                    }),
            )
            StrategyId.EMA_CROSS_TREND, StrategyId.EMA_TREND -> listOf(cmp("EMA 20", c.ema20[i], "EMA 50", c.ema50[i]), cmp("Fiyat", close, "EMA 200", c.ema200[i]))
            StrategyId.MACD -> listOf(cmp("MACD", c.macd.macd[i], "sinyal", c.macd.signal[i], decimals = 3))
            StrategyId.RELATIVE_STRENGTH -> {
                val r = c.ret(i, 20); val ri = c.indexRet(i, 20)
                listOf(
                    Reason("20 mumluk getiri ${r?.let { Fmt.percent(it) } ?: "—"} · XU100 ${ri?.let { Fmt.percent(it) } ?: "— (endeks verisi yok)"}",
                        if (r != null && ri != null) (if (r > ri) 1 else -1) else 0),
                    cmp("Fiyat", close, "EMA 50", c.ema50[i]),
                )
            }
            StrategyId.BUY_HOLD -> emptyList()
        }
    }

    private fun cmp(a: String, av: Double?, b: String, bv: Double?, decimals: Int? = null): Reason {
        fun f(v: Double?) = v?.let { if (decimals != null) Fmt.number(it, decimals) else Fmt.price(it) } ?: "—"
        val dir = if (av != null && bv != null) (if (av > bv) 1 else -1) else 0
        return Reason("$a ${f(av)} ${if (dir > 0) ">" else if (dir < 0) "<" else "?"} $b ${f(bv)}", dir)
    }
}

@Serializable
enum class Stance { BUY_ZONE, CASH }

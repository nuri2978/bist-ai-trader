package com.bistaitrader.core.model

import kotlinx.serialization.Serializable

/**
 * One CLOSED OHLCV bar. [time] is the bar's open time in UTC epoch milliseconds.
 * Daily bars use the trading day's 00:00 Europe/Istanbul as open time.
 * A bar that is still forming is never represented by this class in storage.
 */
@Serializable
data class Candle(
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

enum class Timeframe(val code: String, val minutes: Int, val label: String) {
    M15("15m", 15, "15 dk"),
    H1("1h", 60, "1 saat"),
    D1("1d", 1440, "Günlük");

    val millis: Long get() = minutes * 60_000L
    val intraday: Boolean get() = this != D1

    companion object {
        fun fromCode(code: String): Timeframe? = entries.firstOrNull { it.code == code }
    }
}

/** Last known price of a symbol, already delayed by the source's delay. */
@Serializable
data class Quote(
    val symbol: String,
    val price: Double,
    val previousClose: Double?,
    /** Time the price refers to (UTC ms), i.e. exchange time − delay is already applied by the source. */
    val time: Long,
) {
    val changePct: Double? get() = previousClose?.takeIf { it > 0 }?.let { (price / it - 1) * 100 }
}

enum class DataMode(val title: String) {
    LICENSED_API("Lisanslı API"),
    PUBLIC_WEB("Herkese açık site – kişisel kullanım"),
}

/** What the UI must always show about the data in use. */
@Serializable
data class SourceStatus(
    val sourceName: String,
    val mode: String,
    val isRealtime: Boolean,
    val delayMinutes: Int,
    /** Close time (UTC ms) of the newest closed bar received, or null. */
    val lastDataTime: Long?,
    val warning: String? = null,
) {
    val delayLabel: String get() = if (isRealtime) "Gerçek zamanlı" else "$delayMinutes dk gecikmeli"
}

/** BIST30 constituents used as the default watchlist (user-editable) plus the XU100 index. */
object Watchlists {
    const val INDEX = "XU100"
    val BIST30 = listOf(
        "AKBNK", "ALARK", "ARCLK", "ASELS", "ASTOR", "BIMAS", "EKGYO", "ENKAI", "EREGL", "FROTO",
        "GARAN", "GUBRF", "HEKTS", "ISCTR", "KCHOL", "KONTR", "KOZAL", "KRDMD", "OYAKC", "PETKM",
        "PGSUS", "SAHOL", "SASA", "SISE", "TCELL", "THYAO", "TOASO", "TUPRS", "YKBNK", "SOKM",
    )
    val DEFAULT = listOf(INDEX) + BIST30
    fun isIndex(symbol: String) = symbol.startsWith("XU") || symbol.startsWith("XB")
}

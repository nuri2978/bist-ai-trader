package com.bistaitrader.core.data

import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.DataMode
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe

/**
 * One market-data source. Implementations return CLOSED bars only, oldest first,
 * whose open time lies in [fromMs, toMs].
 */
interface MarketDataProvider {
    val sourceName: String
    val mode: DataMode
    val isRealtime: Boolean
    val delayMinutes: Int

    suspend fun bars(symbol: String, timeframe: Timeframe, fromMs: Long, toMs: Long): List<Candle>
    suspend fun quote(symbol: String): Quote
}

/** Errors a data source can raise; the UI maps them to Turkish text. */
sealed class DataSourceException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** HTTP 429 / 403 — the source asks us to slow down. */
    class RateLimited(val code: Int, val retryAfterSec: Long?) : DataSourceException("rate limited ($code)")
    /** 401 / 403 on the licensed API: wrong key or no permission. */
    class Unauthorized(val code: Int) : DataSourceException("unauthorized ($code)")
    /** Response no longer has the expected structure: the site changed, the app needs an update. */
    class SourceChanged(val source: String, detail: String) : DataSourceException("$source: $detail")
    class Http(val code: Int) : DataSourceException("HTTP $code")
    class Network(cause: Throwable) : DataSourceException(cause.message ?: "network", cause)
    class NotSupported(detail: String) : DataSourceException(detail)
    class NoData(detail: String) : DataSourceException(detail)
    /** Asked again for the same symbol inside the politeness window: use the cached data. */
    class Throttled(val waitMs: Long) : DataSourceException("throttled ${'$'}waitMs ms")
    /** Every configured public source is backing off or failing. */
    class AllSourcesFailed(val errors: Map<String, DataSourceException>) : DataSourceException("all sources failed: ${errors.keys}")

    fun userMessage(): String = when (this) {
        is RateLimited -> "Kaynak istek sınırına ulaştı (HTTP $code); geri çekiliniyor"
        is Unauthorized -> "API anahtarı reddedildi (HTTP $code)"
        is SourceChanged -> "Kaynak değişti, güncelleme gerekli ($source)"
        is Http -> "Sunucu hatası (HTTP $code)"
        is Network -> "Bağlantı kurulamadı"
        is NotSupported -> "Desteklenmiyor: $message"
        is NoData -> "Veri yok: $message"
        is Throttled -> "İstek sınırı: ${waitMs / 1000} sn sonra yeniden denenecek"
        is AllSourcesFailed -> "Hiçbir herkese açık kaynağa ulaşılamadı: " +
            errors.entries.joinToString("; ") { "${it.key}: ${it.value.userMessage()}" }
    }
}

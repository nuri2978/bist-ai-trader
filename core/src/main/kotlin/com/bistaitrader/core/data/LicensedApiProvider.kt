package com.bistaitrader.core.data

import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.DataMode
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Licensed data API (broker or licensed vendor). Brokers expose different APIs, so the app
 * speaks one small, documented JSON contract (see README "Lisanslı API sözleşmesi"); a
 * broker-specific adapter/proxy can implement it.
 *
 *   GET {base}/v1/ping                                   → {"source":"…","realtime":true,"delayMinutes":0}
 *   GET {base}/v1/bars?symbol=THYAO&timeframe=15m&from=…&to=…  (UTC ms)
 *                                                        → {"bars":[{"t":…,"o":…,"h":…,"l":…,"c":…,"v":…}]}
 *   GET {base}/v1/quote?symbol=THYAO                     → {"symbol":"THYAO","price":…,"previousClose":…,"time":…}
 *
 * The key is sent as "Authorization: Bearer <key>" and is never logged.
 */
class LicensedApiProvider(
    private val baseUrl: String,
    private val apiKey: String,
    private val http: HttpFetcher,
    info: PingResponse? = null,
) : MarketDataProvider {
    @Serializable data class PingResponse(val source: String = "Lisanslı API", val realtime: Boolean = true, val delayMinutes: Int = 0)
    @Serializable data class BarDto(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double = 0.0)
    @Serializable data class BarsResponse(val bars: List<BarDto>)
    @Serializable data class QuoteDto(val symbol: String, val price: Double, val previousClose: Double? = null, val time: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private var meta: PingResponse = info ?: PingResponse()

    override val sourceName: String get() = meta.source
    override val mode = DataMode.LICENSED_API
    override val isRealtime: Boolean get() = meta.realtime
    override val delayMinutes: Int get() = meta.delayMinutes

    private fun url(path: String, params: Map<String, String> = emptyMap()): String {
        val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrlOrNull() ?: throw DataSourceException.NotSupported("geçersiz API adresi")
        return base.newBuilder().addPathSegments(path).apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build().toString()
    }

    private val auth get() = mapOf("Authorization" to "Bearer $apiKey", "Accept" to "application/json", "User-Agent" to HttpFetcher.USER_AGENT)

    private inline fun <reified T> parse(text: String): T = try { json.decodeFromString<T>(text) }
    catch (e: Exception) { throw DataSourceException.SourceChanged(sourceName, "beklenmeyen yanıt") }

    /** "Bağlantıyı test et": checks the address, the key and the contract. */
    suspend fun ping(): PingResponse {
        val r = parse<PingResponse>(http.get(url("v1/ping"), auth, licensed = true).text)
        meta = r
        return r
    }

    override suspend fun bars(symbol: String, timeframe: Timeframe, fromMs: Long, toMs: Long): List<Candle> {
        val body = http.get(url("v1/bars", mapOf("symbol" to symbol, "timeframe" to timeframe.code, "from" to "$fromMs", "to" to "$toMs")), auth, licensed = true)
        return parse<BarsResponse>(body.text).bars.map { Candle(it.t, it.o, it.h, it.l, it.c, it.v) }
            .filter { it.time in fromMs..toMs }.sortedBy { it.time }
    }

    override suspend fun quote(symbol: String): Quote {
        val q = parse<QuoteDto>(http.get(url("v1/quote", mapOf("symbol" to symbol)), auth, licensed = true).text)
        return Quote(q.symbol, q.price, q.previousClose, q.time)
    }

    /** Never print the key, e.g. in crash logs. */
    override fun toString(): String = "LicensedApiProvider(base=$baseUrl, key=***)"
}

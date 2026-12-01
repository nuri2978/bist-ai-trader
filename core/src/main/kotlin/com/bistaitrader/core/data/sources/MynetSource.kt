package com.bistaitrader.core.data.sources

import com.bistaitrader.core.data.DataSourceException
import com.bistaitrader.core.data.HttpFetcher
import com.bistaitrader.core.data.PublicSource
import com.bistaitrader.core.market.ISTANBUL
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant

/**
 * Mynet Finans (finans.mynet.com).
 *
 * Why this site (checked 30.11–01.12.2026, see README):
 *  - robots.txt (finans.mynet.com) disallows only /api/, /mobileapi/comments/ and two news
 *    paths; the stock pages /borsa/hisseler/… and /borsa/endeks/… are allowed.
 *  - Its legal notice (www.mynet.com/yasal-uyari) does not mention automated access, but says
 *    content may only be used with Mynet's written permission; the page says BIST data must
 *    not be republished. The app therefore uses the data only on the user's own device, never
 *    sends it anywhere and must not be published in a store in this mode.
 *
 * Data: the stock page embeds the chart JSON the page itself uses — `initChartData({"data":
 * [[timeMs, close, high, low, volumeTL], …]})` — no HTML scraping of prices. The series holds
 * weekly bars for old years, daily bars for roughly the last year and 10-minute bars for the
 * current day. There is NO open price: open is estimated as the previous close clamped into
 * the bar's range (documented in the UI). 10-minute bars are aggregated to 1-hour bars;
 * 15-minute bars cannot be built from them, so M15 is not supported by this source.
 * The site states the data is at least 15 minutes delayed.
 */
class MynetSource(
    private val http: HttpFetcher,
    private val baseUrl: String = "https://finans.mynet.com/",
    private val clock: () -> Long = System::currentTimeMillis,
) : PublicSource {
    override val name = "Mynet Finans"
    override val delayMinutes = 15
    override fun supports(tf: Timeframe) = tf != Timeframe.M15

    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var slugs: Map<String, String> = emptyMap()
    private var slugsAt = 0L
    /** One page answers every timeframe and the quote: cached for a minute, so a symbol costs at most one request per minute. */
    private val pageCache = HashMap<String, Pair<Long, Parsed>>()

    data class Row(val time: Long, val close: Double, val high: Double, val low: Double, val volume: Double)
    data class Parsed(val rows: List<Row>)

    private suspend fun pageUrl(symbol: String): String {
        if (Watchlists.isIndex(symbol)) {
            return baseUrl + "borsa/endeks/" + (INDEX_SLUGS[symbol] ?: throw DataSourceException.NotSupported("endeks $symbol"))
        }
        mutex.withLock {
            if (slugs.isEmpty() || clock() - slugsAt > 86_400_000L) {
                val html = http.get(baseUrl + "borsa/hisseler/", headers()).text
                val found = Regex("""/borsa/hisseler/(([a-z0-9]+)-[a-z0-9-]*)/""").findAll(html)
                    .associate { it.groupValues[2].uppercase() to it.groupValues[1] }
                if (found.isEmpty()) throw DataSourceException.SourceChanged(name, "hisse listesi bulunamadı")
                slugs = found; slugsAt = clock()
            }
        }
        val slug = slugs[symbol.uppercase()] ?: throw DataSourceException.NoData("$symbol Mynet listesinde yok")
        return baseUrl + "borsa/hisseler/$slug/"
    }

    private fun headers() = mapOf("User-Agent" to HttpFetcher.USER_AGENT, "Accept" to "text/html")

    private suspend fun load(symbol: String): Parsed {
        val now = clock()
        mutex.withLock { pageCache[symbol]?.let { (t, p) -> if (now - t < PAGE_CACHE_MS) return p } }
        val html = http.get(pageUrl(symbol), headers()).text
        val p = parse(html)
        mutex.withLock { pageCache[symbol] = now to p }
        return p
    }

    /** Extracts the chart JSON; any structural change raises [DataSourceException.SourceChanged]. */
    fun parse(html: String): Parsed {
        val start = html.indexOf(MARKER)
        if (start < 0) throw DataSourceException.SourceChanged(name, "grafik verisi bulunamadı")
        val objStart = start + MARKER.length
        val end = matchingBrace(html, objStart) ?: throw DataSourceException.SourceChanged(name, "grafik verisi eksik")
        val obj = try { json.parseToJsonElement(html.substring(objStart, end + 1)) as JsonObject }
        catch (e: Exception) { throw DataSourceException.SourceChanged(name, "grafik JSON okunamadı") }
        val data = obj["data"] as? JsonArray ?: throw DataSourceException.SourceChanged(name, "data alanı yok")
        val rows = try {
            data.map { e ->
                val a = e as JsonArray
                if (a.size < 5) throw IllegalStateException("short row")
                Row(a[0].jsonPrimitive.long, a[1].jsonPrimitive.double, a[2].jsonPrimitive.double, a[3].jsonPrimitive.double, a[4].jsonPrimitive.double)
            }
        } catch (e: Exception) { throw DataSourceException.SourceChanged(name, "satır biçimi değişti") }
        return Parsed(rows.sortedBy { it.time })
    }

    private fun matchingBrace(s: String, open: Int): Int? {
        if (open >= s.length || s[open] != '{') return null
        var depth = 0; var inStr = false; var esc = false
        for (i in open until s.length) {
            val ch = s[i]
            if (inStr) { if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false; continue }
            when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
        }
        return null
    }

    override suspend fun bars(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): List<Candle> {
        if (!supports(tf)) throw DataSourceException.NotSupported("Mynet 15 dk mum sunmuyor")
        val rows = load(symbol).rows
        val out = when (tf) {
            Timeframe.D1 -> daily(rows)
            Timeframe.H1 -> hourly(rows)
            Timeframe.M15 -> emptyList()
        }
        return out.filter { it.time in fromMs..toMs }
    }

    override suspend fun quote(symbol: String): Quote {
        val rows = load(symbol).rows
        val last = rows.lastOrNull() ?: throw DataSourceException.NoData(symbol)
        val today = day(last.time)
        val prev = daily(rows).lastOrNull { day(it.time) < today }?.close
        val t = if (isIntraday(rows, rows.lastIndex)) last.time + 10 * 60_000L else last.time
        return Quote(symbol, last.close, prev, t)
    }

    private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ISTANBUL).toLocalDate()

    private fun isMidnight(ms: Long) = Instant.ofEpochMilli(ms).atZone(ISTANBUL).toLocalTime().let { it.hour == 0 && it.minute == 0 }

    private fun isIntraday(rows: List<Row>, i: Int) = !isMidnight(rows[i].time)

    /**
     * Daily section = the tail of midnight rows before the older weekly rows. A single long gap
     * (a holiday week, e.g. 6 days around Kurban Bayramı) stays inside the daily section; the
     * weekly region starts where two consecutive gaps are both ≥ 6 days.
     */
    private fun daily(rows: List<Row>): List<Candle> {
        val mid = rows.filter { isMidnight(it.time) }
        if (mid.isEmpty()) return emptyList()
        val day = 86_400_000L
        fun gap(i: Int) = mid[i].time - mid[i - 1].time
        var start = mid.lastIndex
        while (start > 0) {
            val g = gap(start)
            val weekly = g >= 6 * day && (start - 1 == 0 || gap(start - 1) >= 6 * day)
            if (weekly || g > 12 * day) break
            start--
        }
        val d = mid.subList(start, mid.size)
        return d.mapIndexed { i, r -> toCandle(r, if (i > 0) d[i - 1].close else null) }
    }

    /** 10-minute rows → 1-hour bars aligned to full hours (10:00, 11:00 …). */
    private fun hourly(rows: List<Row>): List<Candle> {
        val intra = rows.filter { !isMidnight(it.time) }
        val groups = intra.groupBy { it.time - Math.floorMod(it.time, 3_600_000L) }
        var prevClose: Double? = null
        return groups.toSortedMap().map { (hour, rs) ->
            val first = rs.first()
            val c = Candle(
                time = hour,
                open = estimateOpen(prevClose, first.high, first.low, first.close),
                high = rs.maxOf { it.high },
                low = rs.minOf { it.low },
                close = rs.last().close,
                volume = rs.sumOf { it.volume } / rs.last().close.coerceAtLeast(1e-9),
            ).let { it.copy(high = maxOf(it.high, it.open), low = minOf(it.low, it.open)) }
            prevClose = c.close
            c
        }
    }

    private fun toCandle(r: Row, prevClose: Double?): Candle {
        val open = estimateOpen(prevClose, r.high, r.low, r.close)
        // Volume on Mynet is the TL turnover; convert to an approximate share count.
        return Candle(r.time, open, maxOf(r.high, open, r.close), minOf(r.low, open, r.close), r.close, r.volume / r.close.coerceAtLeast(1e-9))
    }

    private fun estimateOpen(prevClose: Double?, high: Double, low: Double, close: Double): Double =
        (prevClose ?: close).coerceIn(minOf(low, high), maxOf(low, high))

    companion object {
        const val MARKER = "initChartData("
        /** One page per symbol per minute at most (it serves daily, hourly bars and the quote). */
        const val PAGE_CACHE_MS = 60_000L
        val INDEX_SLUGS = mapOf("XU100" to "xu100-bist-100", "XU030" to "xu030-bist-30", "XBANK" to "xbank-bist-banka")
    }
}

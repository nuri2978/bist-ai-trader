package com.bistaitrader.core

import com.bistaitrader.core.data.BarValidator
import com.bistaitrader.core.data.DataSettings
import com.bistaitrader.core.data.DataSourceException
import com.bistaitrader.core.data.DataSourceManager
import com.bistaitrader.core.data.HttpFetcher
import com.bistaitrader.core.data.InMemoryBarStore
import com.bistaitrader.core.data.LicensedApiProvider
import com.bistaitrader.core.data.MarketDataService
import com.bistaitrader.core.data.PublicSource
import com.bistaitrader.core.data.PublicWebProvider
import com.bistaitrader.core.data.RateLimiter
import com.bistaitrader.core.data.SelectionState
import com.bistaitrader.core.data.SourceEvent
import com.bistaitrader.core.data.sources.MynetSource
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.Timeframe
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class DataSourcesTest {
    private lateinit var server: MockWebServer
    private val http = HttpFetcher()
    private val rules = BistRules.DEFAULT

    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun base() = server.url("/").toString()

    /** Synthetic page with the same structure as a Mynet stock page (values are made up). */
    private fun mynetPage(rows: List<List<Number>>) = """<html><body><div id="chart-container"></div><script>
        mynetReady(function () {
        initChartData({"data":${rows.joinToString(",", "[", "]") { r -> r.joinToString(",", "[", "]") }},"name":"thyao","description":"TEST"});
        });</script></body></html>"""

    private val listPage = """<select><option value="https://finans.mynet.com/borsa/hisseler/thyao-turk-hava-yollari/">THYAO</option>
        <option value="https://finans.mynet.com/borsa/hisseler/akbnk-akbank/">AKBNK</option></select>"""

    private fun mynetRows(): List<List<Number>> {
        val rows = ArrayList<List<Number>>()
        // weekly rows (old), then daily rows, then today's 10-minute rows
        for (w in 0 until 5) rows += listOf(TestData.ms("2025-06-02") + w * 7 * 86_400_000L, 200 + w, 205 + w, 195 + w, 1_000_000)
        // includes a 6-day holiday gap (26 May → 1 Jun 2026) that must not be mistaken for weekly data
        val days = listOf("2026-05-21", "2026-05-22", "2026-05-25", "2026-05-26", "2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04")
        days.forEachIndexed { i, d -> rows += listOf(TestData.ms(d), 300.0 + i, 305.0 + i, 295.0 + i, 3_000_000.0) }
        for (k in 0 until 12) rows += listOf(TestData.ms("2026-12-01", "10:00") + k * 600_000L, 310.0 + k * 0.25, 310.5 + k * 0.25, 309.5 + k * 0.25, 600_000.0)
        return rows
    }

    private fun mynetServer(page: String = mynetPage(mynetRows())) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/borsa/hisseler/" -> MockResponse().setBody(listPage)
                request.path!!.startsWith("/borsa/hisseler/thyao") -> MockResponse().setBody(page)
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @Test fun mynetParsesDailyAndHourlyBarsFromEmbeddedJson() = runBlocking {
        mynetServer()
        val src = MynetSource(http, base()) { TestData.ms("2026-12-01", "12:30") }
        val d = src.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE)
        assertEquals(8, d.size) // weekly rows are not mistaken for daily bars, the holiday gap is kept
        assertEquals(300.0, d[1].open, 1e-9) // open estimated from the previous close, clamped into the range
        assertTrue(d.all { it.high >= maxOf(it.open, it.close) && it.low <= minOf(it.open, it.close) })
        val h = src.bars("THYAO", Timeframe.H1, 0, Long.MAX_VALUE)
        assertEquals(2, h.size) // 10:00 and 11:00 hours
        assertEquals(TestData.ms("2026-12-01", "10:00"), h[0].time)
        assertEquals(311.25, h[0].close, 1e-9)
        val q = src.quote("THYAO")
        assertEquals(312.75, q.price, 1e-9)
        assertEquals(307.0, q.previousClose!!, 1e-9)
        // list + one page; the page is cached for the 3 calls above
        assertEquals(2, server.requestCount)
        assertFalse(src.supports(Timeframe.M15))
    }

    @Test fun changedSiteStructureRaisesSourceChangedNotACrash() = runBlocking {
        mynetServer("<html><body>Yeni tasarım, grafik yok</body></html>")
        val src = MynetSource(http, base())
        try { src.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE); fail() } catch (e: DataSourceException.SourceChanged) {
            assertTrue(e.userMessage().contains("Kaynak değişti"))
        }
        mynetServer(mynetPage(emptyList()).replace("\"data\":[]", "\"data\":[[1,\"x\"]]"))
        try { MynetSource(http, base()).bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE); fail() } catch (e: DataSourceException.SourceChanged) {}
    }

    private class FakeSource(override val name: String, var behaviour: () -> List<Candle>) : PublicSource {
        var calls = 0
        override val delayMinutes = 15
        override fun supports(tf: Timeframe) = true
        override suspend fun bars(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): List<Candle> { calls++; return behaviour() }
        override suspend fun quote(symbol: String) = Quote(symbol, 1.0, null, 0)
    }

    private val oneBar = listOf(Candle(TestData.ms("2026-11-27"), 1.0, 1.0, 1.0, 1.0, 1.0))

    @Test fun failoverToSecondSourceAndBackoffOn429() = runTest {
        var now = 0L
        val limiter = RateLimiter(clock = { now }, perSymbolMs = 0, globalGapMs = 0)
        val a = FakeSource("A") { throw DataSourceException.RateLimited(429, null) }
        val b = FakeSource("B") { oneBar }
        val p = PublicWebProvider(listOf(a, b), limiter)
        val events = mutableListOf<SourceEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { p.events.toList(events) }
        assertEquals(1, p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE).size)
        assertEquals("B", p.sourceName)
        assertTrue(limiter.isBackingOff("A"))
        // While A backs off it is not called again.
        p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE)
        assertEquals(1, a.calls)
        // Exponential back-off: second 429 doubles the wait.
        assertEquals(60_000L, RateLimiter(clock = { now }).recordRateLimited("x", null))
        val l2 = RateLimiter(clock = { now }); l2.recordRateLimited("x", null)
        assertEquals(120_000L, l2.recordRateLimited("x", null))
        now += 10 * 60_000L
        assertFalse(limiter.isBackingOff("A"))
        testScheduler.advanceUntilIdle(); job.cancel()
        assertTrue(events.any { it is SourceEvent.Switched && it.to == "B" })
    }

    @Test fun secondRequestForSameSymbolWithinAMinuteIsRefusedNotSlept() = runTest {
        var now = 1_000_000L
        val src = FakeSource("A") { oneBar }
        val p = PublicWebProvider(listOf(src), RateLimiter(clock = { now }, perSymbolMs = 60_000, globalGapMs = 0))
        p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE)
        try { p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE); fail() } catch (e: DataSourceException.Throttled) {
            assertTrue(e.waitMs in 1..60_000)
        }
        p.bars("AKBNK", Timeframe.D1, 0, Long.MAX_VALUE) // other symbols are not affected
        now += 60_000
        p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE)
        assertEquals(3, src.calls)
    }

    @Test fun allSourcesFailingIsReportedAndStructureChangeIsFlagged() = runTest {
        val limiter = RateLimiter(clock = { 0L }, perSymbolMs = 0, globalGapMs = 0)
        val a = FakeSource("A") { throw IllegalStateException("unexpected token") }
        val b = FakeSource("B") { throw DataSourceException.Http(500) }
        val p = PublicWebProvider(listOf(a, b), limiter)
        try { p.bars("X", Timeframe.D1, 0, 1); fail() } catch (e: DataSourceException.AllSourcesFailed) {
            assertTrue(e.errors["A"] is DataSourceException.SourceChanged)
            assertTrue(e.userMessage().contains("Hiçbir"))
        }
        assertTrue("A" in p.changedSources())
    }

    @Test fun realHttp429FromServerBacksOff() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "300"))
        mynetServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(429).addHeader("Retry-After", "300")
        }
        val limiter = RateLimiter(perSymbolMs = 0, globalGapMs = 0)
        val p = PublicWebProvider(listOf(MynetSource(http, base())), limiter)
        try { p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE); fail() } catch (e: DataSourceException.AllSourcesFailed) {}
        assertTrue(limiter.isBackingOff("Mynet Finans"))
        assertTrue(limiter.backoffUntil("Mynet Finans")!! - System.currentTimeMillis() > 250_000L) // Retry-After respected
    }

    @Test fun licensedProviderContractAndAuth() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") != "Bearer secret-key") return MockResponse().setResponseCode(401)
                return when {
                    request.path!!.startsWith("/v1/ping") -> MockResponse().setBody("""{"source":"Aracı Kurum X","realtime":true,"delayMinutes":0}""")
                    request.path!!.startsWith("/v1/bars") -> MockResponse().setBody("""{"bars":[{"t":${TestData.ms("2026-11-27")},"o":1,"h":2,"l":0.5,"c":1.5,"v":10}]}""")
                    request.path!!.startsWith("/v1/quote") -> MockResponse().setBody("""{"symbol":"THYAO","price":315.5,"previousClose":314,"time":1}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val p = LicensedApiProvider(base(), "secret-key", http)
        assertEquals("Aracı Kurum X", p.ping().source)
        assertTrue(p.isRealtime)
        assertEquals(1, p.bars("THYAO", Timeframe.D1, 0, Long.MAX_VALUE).size)
        assertEquals(315.5, p.quote("THYAO").price, 1e-9)
        assertFalse(p.toString().contains("secret-key"))
        try { LicensedApiProvider(base(), "wrong", http).ping(); fail() } catch (e: DataSourceException.Unauthorized) {}
    }

    @Test fun whenLicensedApiIsSetPublicSitesAreNeverCalled() = runBlocking {
        val site = FakeSource("Site") { oneBar }
        val publicProvider = PublicWebProvider(listOf(site), RateLimiter(perSymbolMs = 0, globalGapMs = 0))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(500)
        }
        val mgr = DataSourceManager(publicProvider) { u, k -> LicensedApiProvider(u, k, http) }
        val settings = DataSettings(base(), "k")
        val p = mgr.provider(settings)!!
        assertTrue(p is LicensedApiProvider)
        try { p.bars("THYAO", Timeframe.D1, 0, 1); fail() } catch (e: DataSourceException) { mgr.reportLicensedFailure(e) }
        // Failure → the user must decide; no silent switch to the sites.
        assertTrue(mgr.state.value is SelectionState.LicensedFailing)
        assertNull(mgr.provider(settings))
        assertEquals(0, site.calls)
        // Only after explicit approval are the sites used.
        assertTrue(mgr.provider(settings.copy(publicFallbackApproved = true)) is PublicWebProvider)
        // Without a licensed API the public mode is chosen automatically.
        assertTrue(DataSourceManager(publicProvider) { u, k -> LicensedApiProvider(u, k, http) }.provider(DataSettings()) is PublicWebProvider)
    }

    @Test fun serviceCachesFetchesIncrementallyAndNeverStoresFormingBars() = runBlocking {
        var now = TestData.ms("2026-11-27", "20:00")
        val requested = mutableListOf<Long>()
        val bars = TestData.daily("2026-11-02", 21) { 100.0 + it }.filter { it.time <= TestData.ms("2026-12-01") }
        val src = object : PublicSource {
            override val name = "S"; override val delayMinutes = 15
            override fun supports(tf: Timeframe) = true
            override suspend fun bars(symbol: String, tf: Timeframe, fromMs: Long, toMs: Long): List<Candle> { requested += fromMs; return bars.filter { it.time in fromMs..toMs } }
            override suspend fun quote(symbol: String) = Quote(symbol, 1.0, null, 0)
        }
        val provider = PublicWebProvider(listOf(src), RateLimiter(clock = { now }, perSymbolMs = 0, globalGapMs = 0))
        val service = MarketDataService(InMemoryBarStore(), { rules }, { now })
        val first = service.bars(provider, "X", Timeframe.D1, 1000)
        assertEquals(TestData.ms("2026-11-27"), first.last().time) // 27 Nov closed at 18:10 (+15 min delay)
        // Within one minute: served from cache, no request.
        service.bars(provider, "X", Timeframe.D1, 1000)
        assertEquals(1, requested.size)
        // Next day during the session: today's bar is still forming and must not be stored.
        now = TestData.ms("2026-11-30", "12:00")
        val second = service.bars(provider, "X", Timeframe.D1, 1000)
        assertEquals(TestData.ms("2026-11-27"), second.last().time)
        assertTrue(requested[1] > requested[0]) // only recent bars (with a small overlap) were requested
        now = TestData.ms("2026-11-30", "18:30")
        assertEquals(TestData.ms("2026-11-30"), service.bars(provider, "X", Timeframe.D1, 1000).last().time)
    }

    @Test fun validatorDropsBadBarsAndReportsIssues() {
        val ok = Candle(TestData.ms("2026-11-27", "10:00"), 10.0, 11.0, 9.0, 10.5, 1.0)
        val bad = Candle(TestData.ms("2026-11-27", "10:15"), 10.0, 9.0, 9.5, 10.5, 1.0)
        val night = Candle(TestData.ms("2026-11-27", "21:00"), 10.0, 11.0, 9.0, 10.5, 1.0)
        val forming = Candle(TestData.ms("2026-11-27", "11:00"), 10.0, 11.0, 9.0, 10.5, 1.0)
        val r = BarValidator.validate(listOf(forming, ok, bad, night, ok), Timeframe.M15, rules, closedBefore = TestData.ms("2026-11-27", "11:05"))
        assertEquals(listOf(ok), r.bars)
        assertTrue(r.issues.any { it.contains("tutarsız") })
        assertTrue(r.issues.any { it.contains("seans dışı") })
        assertTrue(r.issues.any { it.contains("oluşmakta") })
        assertTrue(r.issues.any { it.contains("sırasız") })
        assertTrue(r.issues.any { it.contains("tekrar") })
        assertEquals(10.0, BarValidator.maxDifferencePct(listOf(ok), listOf(ok.copy(close = ok.close / 1.1)))!!, 1e-6)
    }
}

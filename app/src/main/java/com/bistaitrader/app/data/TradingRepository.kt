package com.bistaitrader.app.data

import com.bistaitrader.core.backtest.BacktestConfig
import com.bistaitrader.core.backtest.EvaluationReport
import com.bistaitrader.core.backtest.Evaluator
import com.bistaitrader.core.bot.Bot
import com.bistaitrader.core.bot.BotDecision
import com.bistaitrader.core.bot.BotMemory
import com.bistaitrader.core.bot.SymbolSignal
import com.bistaitrader.core.data.DataSourceException
import com.bistaitrader.core.data.DataSourceManager
import com.bistaitrader.core.data.LicensedApiProvider
import com.bistaitrader.core.data.MarketDataProvider
import com.bistaitrader.core.data.MarketDataService
import com.bistaitrader.core.data.PublicWebProvider
import com.bistaitrader.core.data.SelectionState
import com.bistaitrader.core.data.SourceEvent
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Quote
import com.bistaitrader.core.model.SourceStatus
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import com.bistaitrader.core.portfolio.DailyGuard
import com.bistaitrader.core.portfolio.OrderRequest
import com.bistaitrader.core.portfolio.PortfolioEvent
import com.bistaitrader.core.portfolio.PortfolioState
import com.bistaitrader.core.portfolio.PriceTick
import com.bistaitrader.core.portfolio.VirtualBroker
import com.bistaitrader.core.strategy.Reason
import com.bistaitrader.core.strategy.Strategies
import com.bistaitrader.core.strategy.StrategyContext
import com.bistaitrader.core.strategy.StrategyId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the app shows about one watchlist row. */
data class WatchRow(val symbol: String, val quote: Quote?, val error: String? = null)

/** Signal of one symbol for the UI and the bot, with its "Neden?" reasons. */
data class SignalView(
    val symbol: String,
    val timeframe: Timeframe,
    val strategy: StrategyId?,
    val chosenBy: String,
    val inBuyZone: Boolean,
    val zoneStart: Long?,
    val price: Double?,
    val reasons: List<Reason>,
    val delayedIntraday: Boolean,
    val suggestedTp: Double,
    val suggestedSl: Double,
)

@Serializable
data class StanceMemo(val inZone: Boolean, val zoneStart: Long?)

/** Everything a notification may be about (mapped to text in the notifier). */
sealed interface AppNotice {
    data class Signal(val symbol: String, val buy: Boolean, val price: Double?, val strategy: String, val reasons: List<String>, val delayed: Boolean) : AppNotice
    data class OrderFilled(val text: String) : AppNotice
    data class DailyTarget(val pct: Double) : AppNotice
    data class DailyLoss(val pct: Double) : AppNotice
    data class Source(val text: String) : AppNotice
}

interface Notifier { fun notify(n: AppNotice, settings: AppSettings) }

/**
 * The app's single entry point to data, analysis and the virtual portfolio. Used by the UI,
 * the 15-minute worker and the 1-minute foreground service alike.
 */
class TradingRepository(
    private val db: AppDatabase,
    private val settingsRepo: SettingsRepository,
    private val manager: DataSourceManager,
    private val publicProvider: PublicWebProvider,
    private val market: MarketDataService,
    private val broker: VirtualBroker,
    private val notifier: Notifier,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; allowStructuredMapKeys = true }
    private val cycleLock = Mutex()
    private val portfolioLock = Mutex()

    private val _source = MutableStateFlow<SourceStatus?>(null)
    val source: StateFlow<SourceStatus?> = _source.asStateFlow()
    val selection: StateFlow<SelectionState> get() = manager.state
    private val _botStatus = MutableStateFlow<List<BotDecision>>(emptyList())
    val botStatus: StateFlow<List<BotDecision>> = _botStatus.asStateFlow()
    private val _quotes = MutableStateFlow<Map<String, WatchRow>>(emptyMap())
    val quotes: StateFlow<Map<String, WatchRow>> = _quotes.asStateFlow()

    val portfolio: Flow<PortfolioState> = db.documents().observe(PORTFOLIO).map { it?.let { d -> decodePortfolio(d.json) } ?: PortfolioState() }
    val reports: Flow<Map<String, EvaluationReport>> = db.reports().observeAll().map { list ->
        list.mapNotNull { r -> runCatching { json.decodeFromString<EvaluationReport>(r.json) }.getOrNull()?.let { "${r.symbol}|${r.timeframe}" to it } }.toMap()
    }
    val signalEvents = db.events().observeSignals(50)
    val sourceEvents = db.events().observeSource(30)

    init {
        scope.launch {
            publicProvider.events.collect { e ->
                val text = when (e) {
                    is SourceEvent.Switched -> if (e.from == null) null else "Veri kaynağı değişti: ${e.from} → ${e.to}"
                    is SourceEvent.Failed -> "${e.source} erişilemiyor: ${e.error.userMessage()}"
                    is SourceEvent.StructureChanged -> "${e.source}: kaynak değişti, güncelleme gerekli"
                }
                if (text != null) {
                    db.events().addSource(SourceEventEntity(text = text, createdAt = clock()))
                    notifier.notify(AppNotice.Source(text), settingsRepo.current())
                }
            }
        }
    }

    private fun decodePortfolio(s: String) = runCatching { json.decodeFromString<PortfolioState>(s) }.getOrElse { PortfolioState() }

    suspend fun portfolioNow(): PortfolioState = db.documents().get(PORTFOLIO)?.let { decodePortfolio(it.json) }
        ?: settingsRepo.current().let { broker.reset(it.initialBalance) }

    private suspend fun savePortfolio(s: PortfolioState) = db.documents().put(DocumentEntity(PORTFOLIO, json.encodeToString(s), clock()))

    private suspend fun <T> doc(key: String, default: T, decode: (String) -> T): T = db.documents().get(key)?.let { runCatching { decode(it.json) }.getOrNull() } ?: default

    /** Provider to use now; null when the licensed API failed and the user has not decided yet. */
    suspend fun provider(): MarketDataProvider? = manager.provider(settingsRepo.dataSettings())

    private suspend inline fun <T> withProvider(block: (MarketDataProvider) -> T): T {
        val p = provider() ?: throw NeedsDecision()
        try {
            return block(p)
        } catch (e: DataSourceException) {
            if (p is LicensedApiProvider) manager.reportLicensedFailure(e)
            throw e
        }
    }

    class NeedsDecision : Exception("Lisanslı API hata veriyor: kullanıcı kararı gerekli")

    suspend fun retryLicensed() = manager.retryLicensed()

    // ---------------------------------------------------------------- data

    suspend fun bars(symbol: String, tf: Timeframe, limit: Int = 600, force: Boolean = false): List<Candle> = withProvider { p ->
        val b = market.bars(p, symbol, tf, limit, force)
        val issues = market.issues(symbol, tf)
        val warn = buildList {
            if (p is PublicWebProvider && p.changedSources().isNotEmpty()) add("Kaynak değişti, güncelleme gerekli: ${p.changedSources().joinToString()}")
            if (issues.isNotEmpty()) add(issues.joinToString("; "))
        }.joinToString(" · ").ifEmpty { null }
        _source.value = market.status(p, b.lastOrNull(), tf, warn)
        b
    }

    suspend fun refreshQuotes(symbols: List<String>) {
        for (s in symbols) {
            val row = try { WatchRow(s, withProvider { it.quote(s) }) } catch (e: NeedsDecision) { WatchRow(s, null, e.message) }
            catch (e: DataSourceException) { WatchRow(s, _quotes.value[s]?.quote, e.userMessage()) }
            _quotes.value = _quotes.value + (s to row)
        }
        provider()?.let { p -> _source.value = (_source.value ?: market.status(p, null, Timeframe.D1)).copy(sourceName = p.sourceName, mode = p.mode.title, isRealtime = p.isRealtime, delayMinutes = p.delayMinutes) }
    }

    // ---------------------------------------------------------------- analysis

    suspend fun report(symbol: String, tf: Timeframe): EvaluationReport? =
        db.reports().get(symbol, tf.code)?.let { runCatching { json.decodeFromString<EvaluationReport>(it.json) }.getOrNull() }

    /** Runs the 60/20/20 evaluation on the stored history and saves the report. */
    suspend fun evaluate(symbol: String, tf: Timeframe): EvaluationReport {
        val s = settingsRepo.current()
        val candles = bars(symbol, tf, 5_000)
        val index = runCatching { bars(Watchlists.INDEX, tf, 5_000) }.getOrNull()
        val p = provider() ?: throw NeedsDecision()
        val cfg = BacktestConfig(tf, s.costs, s.rules, if (p.isRealtime) 0 else p.delayMinutes, s.dailyRules, initialCapital = s.initialBalance)
        val rep = Evaluator.evaluate(symbol, candles, index, cfg, p.sourceName, clock())
        db.reports().put(ReportEntity(symbol, tf.code, json.encodeToString(rep), clock()))
        return rep
    }

    suspend fun signal(symbol: String, tf: Timeframe, candles: List<Candle>? = null): SignalView {
        val s = settingsRepo.current()
        val c = candles ?: bars(symbol, tf)
        val rep = report(symbol, tf)
        val override = s.strategyOverride[symbol]
        val id = override ?: rep?.selected
        val chosen = when {
            override != null -> "Elle seçildi"
            rep == null -> "Henüz değerlendirilmedi"
            rep.selected == null -> rep.selectionNote
            else -> "Doğrulama döneminde seçildi"
        }
        val p = provider()
        val delayed = p != null && !p.isRealtime && tf.intraday
        if (id == null || c.isEmpty()) return SignalView(symbol, tf, null, chosen, false, null, c.lastOrNull()?.close, emptyList(), delayed, 0.0, 0.0)
        val index = runCatching { bars(Watchlists.INDEX, tf) }.getOrNull()
        val ctx = StrategyContext.of(c, tf, index, rep?.model?.model, rep?.model?.buyThreshold ?: 0.6, rep?.model?.sellThreshold ?: 0.4)
        val pos = Strategies.positions(id, ctx)
        val inZone = pos.last() == 1
        var k = pos.lastIndex
        while (k > 0 && pos[k - 1] == 1) k--
        val exit = rep?.exit?.takeIf { rep.selected == id }
        return SignalView(symbol, tf, id, chosen, inZone, if (inZone) c[k].time else null, c.last().close,
            Strategies.explain(id, ctx), delayed, exit?.takeProfitPct ?: 0.0, exit?.stopLossPct ?: 0.0)
    }

    // ---------------------------------------------------------------- orders

    suspend fun placeOrder(req: OrderRequest): List<PortfolioEvent> = portfolioLock.withLock {
        val now = clock()
        val q = runCatching { withProvider { it.quote(req.symbol) } }.getOrNull()
        val tick = q?.let { PriceTick(it.price, now, it.previousClose) }
        val r = broker.place(portfolioNow(), req, now, tick)
        savePortfolio(r.state)
        handleEvents(r.events, settingsRepo.current())
        r.events
    }

    suspend fun cancelOrder(id: Long) = portfolioLock.withLock { savePortfolio(broker.cancel(portfolioNow(), id)) }

    suspend fun resetPortfolio(balance: Double) = portfolioLock.withLock {
        settingsRepo.update { it.copy(initialBalance = balance) }
        savePortfolio(broker.reset(balance))
        db.documents().put(DocumentEntity(BOT_MEMORY, json.encodeToString(BotMemory()), clock()))
    }

    // ---------------------------------------------------------------- cycle

    /**
     * One check: fresh (delayed) prices → pending orders and TP/SL → signals → bot → notifications.
     * Runs right away when automatic trading is switched on, then every minute (service) or
     * every 15 minutes (WorkManager).
     */
    suspend fun runCycle(): String = cycleLock.withLock {
        val s = settingsRepo.current()
        val now = clock()
        val symbols = s.watchlist.filterNot { Watchlists.isIndex(it) }
        val signals = ArrayList<SymbolSignal>()
        val ticks = HashMap<String, PriceTick>()
        val stances = doc(STANCES, emptyMap<String, StanceMemo>()) { json.decodeFromString(it) }.toMutableMap()
        var failures = 0
        for (sym in symbols) {
            try {
                val sv = signal(sym, s.timeframe)
                val q = withProvider { it.quote(sym) }
                _quotes.value = _quotes.value + (sym to WatchRow(sym, q))
                ticks[sym] = PriceTick(q.price, now, q.previousClose)
                signals += SymbolSignal(sym, sv.strategy, s.timeframe, sv.inBuyZone, sv.zoneStart, q.price, sv.reasons, sv.suggestedTp, sv.suggestedSl)
                val before = stances[sym]
                if (sv.strategy != null && before != null && before.inZone != sv.inBuyZone) {
                    db.events().addSignal(SignalEventEntity(symbol = sym, timeframe = s.timeframe.code, signal = if (sv.inBuyZone) "AL" else "SAT",
                        strategy = sv.strategy.title, price = q.price, reasons = sv.reasons.joinToString("\n") { it.text }, barTime = sv.zoneStart ?: 0, createdAt = now))
                    notifier.notify(AppNotice.Signal(sym, sv.inBuyZone, q.price, sv.strategy.title, sv.reasons.map { it.text }, sv.delayedIntraday), s)
                }
                stances[sym] = StanceMemo(sv.inBuyZone, sv.zoneStart)
            } catch (e: NeedsDecision) {
                return "Lisanslı API hata veriyor; Ayarlar'dan karar verin"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
            }
        }
        db.documents().put(DocumentEntity(STANCES, json.encodeToString(stances), now))

        portfolioLock.withLock {
            var memory = doc(BOT_MEMORY, BotMemory()) { json.decodeFromString(it) }
            val guard = DailyGuard(s.bot.dailyTargetPct, s.bot.dailyLossLimitPct)
            var r = broker.process(portfolioNow(), ticks, now, guard)
            var state = r.state
            val events = ArrayList(r.events)
            for (e in r.events) if (e is PortfolioEvent.ExitTriggered && e.owner == com.bistaitrader.core.portfolio.Owner.BOT) {
                memory = Bot.rememberExit(memory, e.symbol, signals.firstOrNull { it.symbol == e.symbol }?.zoneStart)
            }
            val decisions = Bot.decide(signals, state, s.bot, memory, s.rules, s.costs, now)
            for (d in decisions) d.order?.let { o ->
                r = broker.place(state, o, now, ticks[o.symbol])
                state = r.state
                events += r.events
            }
            _botStatus.value = decisions
            savePortfolio(state)
            db.documents().put(DocumentEntity(BOT_MEMORY, json.encodeToString(memory), now))
            handleEvents(events, s)
        }
        settingsRepo.markChecked(now)
        if (failures > 0) "$failures hisse güncellenemedi" else "Kontrol tamamlandı"
    }

    private fun handleEvents(events: List<PortfolioEvent>, s: AppSettings) {
        for (e in events) when (e) {
            is PortfolioEvent.Filled -> notifier.notify(AppNotice.OrderFilled(
                "${e.trade.symbol}: ${if (e.trade.side.name == "BUY") "ALIŞ" else "SATIŞ"} ${e.trade.qty} lot @ ${Fmt.price(e.trade.price)} ₺" +
                    (e.trade.realizedPnl?.let { " · net K/Z ${Fmt.signedTl(it)}" } ?: "") + (if (e.order.owner.name == "BOT") " (bot)" else "")), s)
            is PortfolioEvent.DailyTargetReached -> notifier.notify(AppNotice.DailyTarget(e.pct), s)
            is PortfolioEvent.DailyLossLimit -> notifier.notify(AppNotice.DailyLoss(e.pct), s)
            is PortfolioEvent.Rejected -> notifier.notify(AppNotice.OrderFilled("${e.order.symbol}: emir reddedildi – ${e.reason}"), s)
            is PortfolioEvent.ExitTriggered -> Unit
        }
    }

    companion object {
        const val PORTFOLIO = "portfolio"
        const val BOT_MEMORY = "bot_memory"
        const val STANCES = "stances"
    }
}

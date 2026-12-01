package com.bistaitrader.core.bot

import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.market.SessionPhase
import com.bistaitrader.core.market.TradingCalendar
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.portfolio.OrderRequest
import com.bistaitrader.core.portfolio.OrderType
import com.bistaitrader.core.portfolio.Owner
import com.bistaitrader.core.portfolio.PortfolioState
import com.bistaitrader.core.portfolio.Side
import com.bistaitrader.core.strategy.Reason
import com.bistaitrader.core.strategy.StrategyId
import kotlinx.serialization.Serializable

@Serializable
data class BotSettings(
    val enabled: Boolean = false,
    /** Percent of current equity allocated per stock (e.g. 20 = %20). */
    val allocationPct: Double = 20.0,
    val maxOpenPositions: Int = 3,
    val dailyTargetPct: Double = 1.0,
    val dailyLossLimitPct: Double = 1.0,
    /** Close the bot's intraday positions before the session close. */
    val flattenBeforeClose: Boolean = true,
    /** Minutes before the end of continuous trading at which positions are flattened. */
    val flattenMinutesBefore: Int = 15,
    /** Use the per-stock TP/SL suggested by the validation grid search when available. */
    val useSuggestedExits: Boolean = true,
    val takeProfitPct: Double = 0.0,
    val stopLossPct: Double = 0.0,
)

/** The bot's view of one symbol at the latest closed bar. */
data class SymbolSignal(
    val symbol: String,
    val strategy: StrategyId?,
    val timeframe: Timeframe,
    /** True when the strategy wants to be long after the latest closed bar. */
    val inBuyZone: Boolean,
    /** Open time of the first bar of the current BUY zone (identifies "the same AL period"). */
    val zoneStart: Long?,
    val price: Double?,
    val reasons: List<Reason> = emptyList(),
    val suggestedTp: Double = 0.0,
    val suggestedSl: Double = 0.0,
)

/** Persistent bot memory: zones in which a TP/SL exit already happened. */
@Serializable
data class BotMemory(val exitedZones: Map<String, Long> = emptyMap())

data class BotDecision(val symbol: String, val order: OrderRequest?, val status: String)

/**
 * Automatic virtual trading.
 *  - When the strategy is in its BUY zone and the bot holds no position, it buys NOW
 *    (it does not wait for the next transition from CASH to BUY).
 *  - If it already left this same BUY zone through take-profit/stop-loss, it waits for a new
 *    BUY signal (a new zone).
 *  - When the strategy turns to CASH, it closes the position IT opened; positions the user
 *    opened by hand are never touched.
 *  - Daily target reached → no new positions today; daily loss limit → close and stop for today.
 *  - Nothing triggers outside continuous trading.
 */
object Bot {
    fun decide(
        signals: List<SymbolSignal>,
        state: PortfolioState,
        settings: BotSettings,
        memory: BotMemory,
        rules: BistRules,
        costs: CostModel,
        now: Long,
    ): List<BotDecision> {
        if (!settings.enabled) return signals.map { BotDecision(it.symbol, null, "Otomatik işlem kapalı") }
        val phase = rules.calendar.phase(now)
        val today = TradingCalendar.localDate(now)
        val day = today.toString()
        val lossHit = state.lossLimitHitOn == day
        val targetHit = state.targetReachedOn == day
        val nearClose = rules.calendar.isTradingDay(today) &&
            now >= rules.calendar.continuousEndMs(today) - settings.flattenMinutesBefore * 60_000L
        val price = { s: String -> signals.firstOrNull { it.symbol == s }?.price }
        val equity = state.equity(costs, price)
        var openCount = state.positions.count { it.owner == Owner.BOT } +
            state.pendingOrders.count { it.owner == Owner.BOT && it.side == Side.BUY }
        var freeCash = state.cash - state.reservedCash(costs, price)

        return signals.map { sig ->
            val pos = state.position(sig.symbol, Owner.BOT)
            val pending = state.pendingOrders.any { it.symbol == sig.symbol && it.owner == Owner.BOT }
            val strat = sig.strategy?.title ?: "NAKİT (doğrulamada pozitif strateji yok)"
            fun d(order: OrderRequest?, why: String) = BotDecision(sig.symbol, order, "$strat: $why")
            fun sellAll(why: String) = d(OrderRequest(sig.symbol, Side.SELL, OrderType.MARKET, pos!!.qty, owner = Owner.BOT, note = why), why)

            when {
                phase != SessionPhase.CONTINUOUS -> d(null, "${phase.title} – emir tetiklenmez")
                pending -> d(null, "Bekleyen emir var")
                lossHit && pos != null -> sellAll("Günlük zarar limiti aşıldı, pozisyon kapatılıyor")
                lossHit -> d(null, "Günlük zarar limiti aşıldı, bugün işlem yok")
                pos != null && settings.flattenBeforeClose && sig.timeframe.intraday && nearClose ->
                    sellAll("Seans kapanmadan gün içi pozisyon kapatılıyor")
                pos != null && (sig.strategy == null || !sig.inBuyZone) -> sellAll("Strateji NAKİT'e geçti, botun pozisyonu kapatılıyor")
                pos != null -> d(null, "AL bölgesinde, pozisyon tutuluyor")
                sig.strategy == null -> d(null, "Nakitte bekliyor")
                !sig.inBuyZone -> d(null, "Strateji NAKİT bölgesinde, AL sinyali bekleniyor")
                sig.zoneStart != null && memory.exitedZones[sig.symbol] == sig.zoneStart ->
                    d(null, "Bu AL döneminde kâr-al/zarar-kes ile çıkıldı, yeni AL sinyali bekleniyor")
                targetHit -> d(null, "Günlük hedefe ulaşıldı, bugün yeni pozisyon açılmıyor")
                settings.flattenBeforeClose && sig.timeframe.intraday && nearClose -> d(null, "Seans kapanışına yakın, yeni gün içi pozisyon açılmıyor")
                openCount >= settings.maxOpenPositions -> d(null, "En fazla açık pozisyon sayısına (${settings.maxOpenPositions}) ulaşıldı")
                sig.price == null -> d(null, "Fiyat yok")
                else -> {
                    val budget = minOf(freeCash, equity * settings.allocationPct / 100)
                    val qty = costs.maxQty(budget, rules.ticks.shift(sig.price, costs.slippageTicks))
                    if (qty <= 0) d(null, "Yetersiz bakiye (ayrılan ${Fmt.tl(budget)})")
                    else {
                        openCount++
                        freeCash -= costs.buyCash(sig.price, qty)
                        val tp = if (settings.useSuggestedExits && sig.suggestedTp > 0) sig.suggestedTp else settings.takeProfitPct
                        val sl = if (settings.useSuggestedExits && sig.suggestedSl > 0) sig.suggestedSl else settings.stopLossPct
                        d(OrderRequest(sig.symbol, Side.BUY, OrderType.MARKET, qty, owner = Owner.BOT, takeProfitPct = tp, stopLossPct = sl,
                            note = "Bot: ${sig.strategy.title}"), "AL bölgesinde ve pozisyon yok → $qty lot alınıyor")
                    }
                }
            }
        }
    }

    /** Records that the bot left [symbol]'s current zone through TP/SL. */
    fun rememberExit(memory: BotMemory, symbol: String, zoneStart: Long?): BotMemory =
        if (zoneStart == null) memory else memory.copy(exitedZones = memory.exitedZones + (symbol to zoneStart))
}

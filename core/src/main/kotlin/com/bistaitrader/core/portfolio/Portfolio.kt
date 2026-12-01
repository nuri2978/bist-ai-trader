package com.bistaitrader.core.portfolio

import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.market.RoundMode
import com.bistaitrader.core.market.TradingCalendar
import kotlinx.serialization.Serializable

@Serializable enum class Side { BUY, SELL }
@Serializable enum class OrderType { MARKET, LIMIT }
@Serializable enum class OrderStatus { PENDING, FILLED, CANCELLED, REJECTED }
/** Who opened it: the bot never touches the user's own positions/orders. */
@Serializable enum class Owner { USER, BOT }

@Serializable
data class Order(
    val id: Long,
    val symbol: String,
    val side: Side,
    val type: OrderType,
    val qty: Long,
    val limitPrice: Double? = null,
    val status: OrderStatus = OrderStatus.PENDING,
    val owner: Owner = Owner.USER,
    val createdAt: Long,
    val filledAt: Long? = null,
    val fillPrice: Double? = null,
    val fees: Double = 0.0,
    /** Net % TP/SL attached to the position this BUY opens (0 = none). */
    val takeProfitPct: Double = 0.0,
    val stopLossPct: Double = 0.0,
    val note: String = "",
)

@Serializable
data class Position(
    val symbol: String,
    val owner: Owner,
    val qty: Long,
    /** Gross average fill price. */
    val avgPrice: Double,
    /** Cash paid including buy-side costs. */
    val costBasis: Double,
    val openedAt: Long,
    val takeProfitPct: Double = 0.0,
    val stopLossPct: Double = 0.0,
    val buyFees: Double = 0.0,
)

@Serializable
data class Trade(
    val id: Long,
    val orderId: Long,
    val symbol: String,
    val side: Side,
    val owner: Owner,
    val qty: Long,
    val price: Double,
    val fees: Double,
    val time: Long,
    /** Settlement date (T+2) as ISO date. */
    val settlementDate: String,
    /** Realised NET P/L for sells (after buy and sell costs), null for buys. */
    val realizedPnl: Double? = null,
    val realizedPct: Double? = null,
    val holdMs: Long? = null,
    val reason: String = "",
)

@Serializable
data class PortfolioState(
    val initialCash: Double = 100_000.0,
    val cash: Double = 100_000.0,
    val positions: List<Position> = emptyList(),
    val orders: List<Order> = emptyList(),
    val trades: List<Trade> = emptyList(),
    val nextId: Long = 1,
    /** ISO date → equity at that day's start. */
    val dayStartEquity: Map<String, Double> = emptyMap(),
    /** ISO date → NET daily return % (updated during the day, final after it). */
    val dailyReturns: Map<String, Double> = emptyMap(),
    /** (time, equity) points for the portfolio value chart. */
    val equityHistory: List<Pair<Long, Double>> = emptyList(),
    /** ISO date on which the daily target was reached / the loss limit hit. */
    val targetReachedOn: String? = null,
    val lossLimitHitOn: String? = null,
) {
    fun position(symbol: String, owner: Owner) = positions.firstOrNull { it.symbol == symbol && it.owner == owner }
    val pendingOrders: List<Order> get() = orders.filter { it.status == OrderStatus.PENDING }

    /** Cash reserved by pending BUY orders. */
    fun reservedCash(costs: CostModel, lastPrice: (String) -> Double?): Double = pendingOrders.filter { it.side == Side.BUY }.sumOf { o ->
        val px = o.limitPrice ?: lastPrice(o.symbol) ?: 0.0
        costs.buyCash(px, o.qty)
    }

    fun equity(costs: CostModel, lastPrice: (String) -> Double?): Double =
        cash + positions.sumOf { p -> lastPrice(p.symbol)?.let { costs.sellCash(it, p.qty) } ?: p.costBasis }

    val realizedPnl: Double get() = trades.sumOf { it.realizedPnl ?: 0.0 }
    val feesPaid: Double get() = trades.sumOf { it.fees }
    val closedTrades: List<Trade> get() = trades.filter { it.side == Side.SELL }
    val winRatePct: Double get() = closedTrades.let { t -> if (t.isEmpty()) 0.0 else t.count { (it.realizedPnl ?: 0.0) > 0 } * 100.0 / t.size }
}

/** Live price info for one symbol at processing time (already delayed by the source). */
data class PriceTick(
    val price: Double,
    val time: Long,
    /** Base price for the daily limits (previous close), if known. */
    val basePrice: Double? = null,
    /** High/low since the last processing, to catch TP/SL/limit touches between polls. */
    val high: Double = price,
    val low: Double = price,
)

sealed interface PortfolioEvent {
    data class Filled(val order: Order, val trade: Trade) : PortfolioEvent
    data class Rejected(val order: Order, val reason: String) : PortfolioEvent
    data class ExitTriggered(val symbol: String, val owner: Owner, val takeProfit: Boolean, val netPct: Double) : PortfolioEvent
    data class DailyTargetReached(val date: String, val pct: Double) : PortfolioEvent
    data class DailyLossLimit(val date: String, val pct: Double) : PortfolioEvent
}

data class OrderRequest(
    val symbol: String,
    val side: Side,
    val type: OrderType,
    val qty: Long,
    val limitPrice: Double? = null,
    val owner: Owner = Owner.USER,
    val takeProfitPct: Double = 0.0,
    val stopLossPct: Double = 0.0,
    val note: String = "",
)

/**
 * Virtual brokerage (no real money). Pure functions over [PortfolioState]:
 *  - orders trigger only during continuous trading (outside it they wait);
 *  - limit prices are put on the tick grid; prices outside the daily price band are rejected;
 *  - market orders fill at the delayed price moved by the slippage ticks;
 *  - long only: a sell can never exceed the owner's position;
 *  - all P/L figures are NET of commission, BSMV and exchange fee on both sides;
 *  - trades carry their T+2 settlement date.
 */
class VirtualBroker(private val rules: () -> BistRules, private val costs: () -> CostModel) {

    data class Result(val state: PortfolioState, val events: List<PortfolioEvent>)

    fun reset(initialCash: Double) = PortfolioState(initialCash = initialCash, cash = initialCash)

    fun place(state: PortfolioState, req: OrderRequest, now: Long, tick: PriceTick?): Result {
        val r = rules()
        val id = state.nextId
        val limit = req.limitPrice?.let { r.ticks.round(it, if (req.side == Side.BUY) RoundMode.DOWN else RoundMode.UP) }
        val order = Order(id, req.symbol, req.side, req.type, req.qty, limit, OrderStatus.PENDING, req.owner, now,
            takeProfitPct = req.takeProfitPct, stopLossPct = req.stopLossPct, note = req.note)
        fun reject(why: String) = Result(state.copy(nextId = id + 1, orders = state.orders + order.copy(status = OrderStatus.REJECTED, note = why)),
            listOf(PortfolioEvent.Rejected(order, why)))

        if (req.qty <= 0) return reject("Miktar sıfırdan büyük olmalı")
        if (req.type == OrderType.LIMIT && (limit == null || limit <= 0)) return reject("Limit fiyatı gerekli")
        if (req.side == Side.SELL) {
            val held = state.position(req.symbol, req.owner)?.qty ?: 0
            val pendingSells = state.pendingOrders.filter { it.symbol == req.symbol && it.owner == req.owner && it.side == Side.SELL }.sumOf { it.qty }
            if (req.qty > held - pendingSells) return reject("Açığa satış kapalı: yeterli lot yok ($held)")
        }
        if (limit != null && tick?.basePrice != null) {
            val (lo, hi) = r.priceLimit.limits(tick.basePrice, r.ticks)
            if (limit < lo || limit > hi) return reject("Fiyat günlük limitlerin dışında (${lo}–${hi})")
        }
        if (req.side == Side.BUY) {
            val px = limit ?: tick?.price ?: return reject("Fiyat bilinmiyor")
            val need = costs().buyCash(px, req.qty)
            val free = state.cash - state.reservedCash(costs()) { null }
            if (need > free + 1e-6) return reject("Yetersiz bakiye")
        }
        val placed = state.copy(nextId = id + 1, orders = state.orders + order)
        // Try to execute immediately if the market is open.
        return if (tick != null) process(placed, mapOf(req.symbol to tick), now) else Result(placed, emptyList())
    }

    fun cancel(state: PortfolioState, orderId: Long): PortfolioState =
        state.copy(orders = state.orders.map { if (it.id == orderId && it.status == OrderStatus.PENDING) it.copy(status = OrderStatus.CANCELLED) else it })

    /**
     * Matches pending orders and resting TP/SL against the latest delayed prices and
     * updates the daily return book. Nothing triggers outside continuous trading.
     */
    fun process(state0: PortfolioState, ticks: Map<String, PriceTick>, now: Long, daily: DailyGuard = DailyGuard()): Result {
        val r = rules(); val c = costs()
        var s = state0
        val events = ArrayList<PortfolioEvent>()
        val open = r.calendar.canTrigger(now)
        if (open) {
            // 1) TP / SL as resting orders on open positions (net % after both sides' costs)
            for (p in s.positions.toList()) {
                val t = ticks[p.symbol] ?: continue
                if (p.takeProfitPct <= 0 && p.stopLossPct <= 0) continue
                val sl = if (p.stopLossPct > 0) r.ticks.round(c.exitPriceForNet(p.avgPrice, -p.stopLossPct), RoundMode.DOWN) else null
                val tp = if (p.takeProfitPct > 0) r.ticks.round(c.exitPriceForNet(p.avgPrice, p.takeProfitPct), RoundMode.UP) else null
                val hitSl = sl != null && t.low <= sl
                val hitTp = !hitSl && tp != null && t.high >= tp
                if (hitSl || hitTp) {
                    val px = if (hitSl) minOf(sl!!, t.price.coerceAtLeast(t.low)) else maxOf(tp!!, minOf(t.price, t.high))
                    val res = fillSell(s, p.symbol, p.owner, p.qty, px, now, OrderType.MARKET, if (hitSl) "Zarar-kes" else "Kâr-al")
                    s = res.first
                    events += PortfolioEvent.ExitTriggered(p.symbol, p.owner, hitTp, res.second.realizedPct ?: 0.0)
                    events += PortfolioEvent.Filled(s.orders.last(), res.second)
                    // pending sells of that position are no longer valid
                    s = s.copy(orders = s.orders.map { o ->
                        if (o.status == OrderStatus.PENDING && o.side == Side.SELL && o.symbol == p.symbol && o.owner == p.owner) o.copy(status = OrderStatus.CANCELLED, note = "Pozisyon kapandı") else o
                    })
                }
            }
            // 2) pending orders
            for (o in s.pendingOrders) {
                val t = ticks[o.symbol] ?: continue
                val fillPx: Double? = when (o.type) {
                    OrderType.MARKET -> if (o.side == Side.BUY) r.ticks.shift(t.price, c.slippageTicks) else r.ticks.shift(t.price, -c.slippageTicks)
                    OrderType.LIMIT -> when (o.side) {
                        Side.BUY -> if (t.low <= o.limitPrice!!) minOf(o.limitPrice, t.price.coerceAtLeast(t.low)) else null
                        Side.SELL -> if (t.high >= o.limitPrice!!) maxOf(o.limitPrice, minOf(t.price, t.high)) else null
                    }
                }
                if (fillPx == null) continue
                if (o.side == Side.BUY) {
                    val need = c.buyCash(fillPx, o.qty)
                    if (need > s.cash + 1e-6) {
                        s = s.copy(orders = s.orders.map { if (it.id == o.id) it.copy(status = OrderStatus.REJECTED, note = "Yetersiz bakiye") else it })
                        events += PortfolioEvent.Rejected(o, "Yetersiz bakiye")
                        continue
                    }
                    val res = fillBuy(s, o, fillPx, now)
                    s = res.first; events += PortfolioEvent.Filled(s.orders.first { it.id == o.id }, res.second)
                } else {
                    val held = s.position(o.symbol, o.owner)?.qty ?: 0
                    if (held < o.qty) {
                        s = s.copy(orders = s.orders.map { if (it.id == o.id) it.copy(status = OrderStatus.CANCELLED, note = "Pozisyon yok") else it })
                        continue
                    }
                    val res = fillSell(s, o.symbol, o.owner, o.qty, fillPx, now, o.type, o.note, existing = o)
                    s = res.first; events += PortfolioEvent.Filled(s.orders.first { it.id == o.id }, res.second)
                }
            }
        }
        // 3) daily book
        val price = { sym: String -> ticks[sym]?.price ?: s.trades.lastOrNull { it.symbol == sym }?.price }
        val eq = s.equity(c, price)
        val day = TradingCalendar.localDate(now).toString()
        val start = s.dayStartEquity[day] ?: eq.also { s = s.copy(dayStartEquity = s.dayStartEquity + (day to it)) }
        val pct = (eq / start - 1) * 100
        s = s.copy(dailyReturns = s.dailyReturns + (day to pct), equityHistory = (s.equityHistory + (now to eq)).takeLast(5_000))
        if (daily.targetPct > 0 && pct >= daily.targetPct && s.targetReachedOn != day) {
            s = s.copy(targetReachedOn = day); events += PortfolioEvent.DailyTargetReached(day, pct)
        }
        if (daily.lossLimitPct > 0 && pct <= -daily.lossLimitPct && s.lossLimitHitOn != day) {
            s = s.copy(lossLimitHitOn = day); events += PortfolioEvent.DailyLossLimit(day, pct)
        }
        return Result(s, events)
    }

    private fun settlement(now: Long): String = rules().calendar.let { cal ->
        var d = TradingCalendar.localDate(now)
        if (!cal.isTradingDay(d)) d = cal.nextTradingDay(d)
        cal.settlementDate(d, rules().settlementDays).toString()
    }

    private fun fillBuy(s: PortfolioState, o: Order, px: Double, now: Long): Pair<PortfolioState, Trade> {
        val c = costs()
        val fee = c.cost(px * o.qty)
        val paid = px * o.qty + fee
        val existing = s.position(o.symbol, o.owner)
        val pos = if (existing == null) Position(o.symbol, o.owner, o.qty, px, paid, now, o.takeProfitPct, o.stopLossPct, fee)
        else existing.copy(
            qty = existing.qty + o.qty,
            avgPrice = (existing.avgPrice * existing.qty + px * o.qty) / (existing.qty + o.qty),
            costBasis = existing.costBasis + paid,
            buyFees = existing.buyFees + fee,
            takeProfitPct = if (o.takeProfitPct > 0) o.takeProfitPct else existing.takeProfitPct,
            stopLossPct = if (o.stopLossPct > 0) o.stopLossPct else existing.stopLossPct,
        )
        val trade = Trade(s.nextId, o.id, o.symbol, Side.BUY, o.owner, o.qty, px, fee, now, settlement(now), reason = o.note)
        val ns = s.copy(
            cash = s.cash - paid,
            positions = s.positions.filterNot { it.symbol == o.symbol && it.owner == o.owner } + pos,
            orders = s.orders.map { if (it.id == o.id) it.copy(status = OrderStatus.FILLED, filledAt = now, fillPrice = px, fees = fee) else it },
            trades = s.trades + trade,
            nextId = s.nextId + 1,
        )
        return ns to trade
    }

    private fun fillSell(
        s0: PortfolioState, symbol: String, owner: Owner, qty: Long, px: Double, now: Long, type: OrderType, note: String, existing: Order? = null,
    ): Pair<PortfolioState, Trade> {
        var s = s0
        val c = costs()
        val p = s.position(symbol, owner)!!
        val order = existing ?: Order(s.nextId, symbol, Side.SELL, type, qty, null, OrderStatus.PENDING, owner, now, note = note).also {
            s = s.copy(orders = s.orders + it, nextId = s.nextId + 1)
        }
        val fee = c.cost(px * qty)
        val got = px * qty - fee
        val basis = p.costBasis * qty / p.qty
        val pnl = got - basis
        val trade = Trade(s.nextId, order.id, symbol, Side.SELL, owner, qty, px, fee, now, settlement(now), pnl, pnl / basis * 100, now - p.openedAt, note)
        val left = p.qty - qty
        s = s.copy(
            cash = s.cash + got,
            positions = s.positions.filterNot { it.symbol == symbol && it.owner == owner } +
                if (left > 0) listOf(p.copy(qty = left, costBasis = p.costBasis - basis, buyFees = p.buyFees * left / p.qty)) else emptyList(),
            orders = s.orders.map { if (it.id == order.id) it.copy(status = OrderStatus.FILLED, filledAt = now, fillPrice = px, fees = fee) else it },
            trades = s.trades + trade,
            nextId = s.nextId + 1,
        )
        return s to trade
    }
}

@Serializable
data class DailyGuard(val targetPct: Double = 1.0, val lossLimitPct: Double = 1.0)

/** Per-position figures for the portfolio screen. */
data class PositionView(
    val position: Position,
    val lastPrice: Double?,
    val marketValue: Double?,
    val unrealizedPnl: Double?,
    val unrealizedPct: Double?,
    val breakEven: Double,
    val holdMs: Long,
    val sharePct: Double?,
) {
    companion object {
        fun of(p: Position, last: Double?, costs: CostModel, equity: Double, now: Long): PositionView {
            val mv = last?.let { costs.sellCash(it, p.qty) }
            val pnl = mv?.minus(p.costBasis)
            return PositionView(p, last, mv, pnl, pnl?.let { it / p.costBasis * 100 }, costs.breakEvenPrice(p.costBasis / p.qty / (1 + costs.sideRate)),
                now - p.openedAt, mv?.let { if (equity > 0) it / equity * 100 else null })
        }
    }
}

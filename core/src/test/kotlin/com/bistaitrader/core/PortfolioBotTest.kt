package com.bistaitrader.core

import com.bistaitrader.core.bot.Bot
import com.bistaitrader.core.bot.BotMemory
import com.bistaitrader.core.bot.BotSettings
import com.bistaitrader.core.bot.SymbolSignal
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.portfolio.DailyGuard
import com.bistaitrader.core.portfolio.OrderRequest
import com.bistaitrader.core.portfolio.OrderStatus
import com.bistaitrader.core.portfolio.OrderType
import com.bistaitrader.core.portfolio.Owner
import com.bistaitrader.core.portfolio.PortfolioEvent
import com.bistaitrader.core.portfolio.PriceTick
import com.bistaitrader.core.portfolio.Side
import com.bistaitrader.core.portfolio.VirtualBroker
import com.bistaitrader.core.strategy.StrategyId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioBotTest {
    private val rules = BistRules.DEFAULT
    private val costs = CostModel(commissionRate = 0.002, bsmvRate = 0.05, exchangeFeeRate = 0.000025, slippageTicks = 1)
    private val broker = VirtualBroker({ rules }, { costs })
    private val open = TestData.ms("2026-12-01", "11:00")
    private val closed = TestData.ms("2026-12-01", "19:00")

    @Test fun marketOrderFillsInSessionWithSlippageAndCosts() {
        val s0 = broker.reset(100_000.0)
        val r = broker.place(s0, OrderRequest("THYAO", Side.BUY, OrderType.MARKET, 100), open, PriceTick(315.5, open, 315.5))
        val fill = r.events.filterIsInstance<PortfolioEvent.Filled>().single()
        assertEquals(315.75, fill.trade.price, 1e-9) // one 0.25 tick of slippage
        assertEquals(100_000.0 - costs.buyCash(315.75, 100), r.state.cash, 1e-6)
        assertEquals("2026-12-03", fill.trade.settlementDate)
    }

    @Test fun ordersDoNotTriggerOutsideTheSession() {
        val r = broker.place(broker.reset(100_000.0), OrderRequest("THYAO", Side.BUY, OrderType.MARKET, 10), closed, PriceTick(315.5, closed))
        assertEquals(OrderStatus.PENDING, r.state.orders.single().status)
        val later = broker.process(r.state, mapOf("THYAO" to PriceTick(316.0, open + 86_400_000L)), TestData.ms("2026-12-02", "10:30"))
        assertEquals(OrderStatus.FILLED, later.state.orders.single().status)
    }

    @Test fun limitOrderRoundsToTickRejectsOutsideBandAndCanBeCancelled() {
        val s = broker.place(broker.reset(100_000.0), OrderRequest("THYAO", Side.BUY, OrderType.LIMIT, 10, 310.33), open, PriceTick(315.5, open, 315.5)).state
        val o = s.orders.single()
        assertEquals(310.25, o.limitPrice!!, 1e-9)
        assertEquals(OrderStatus.PENDING, o.status)
        val cancelled = broker.cancel(s, o.id)
        assertEquals(OrderStatus.CANCELLED, cancelled.orders.single().status)
        val bad = broker.place(broker.reset(100_000.0), OrderRequest("THYAO", Side.BUY, OrderType.LIMIT, 10, 400.0), open, PriceTick(315.5, open, 315.5))
        assertTrue(bad.events.single() is PortfolioEvent.Rejected)
        // Limit fills when the price touches it.
        val filled = broker.process(s, mapOf("THYAO" to PriceTick(311.0, open + 60_000, 315.5, high = 312.0, low = 310.0)), open + 60_000)
        assertEquals(OrderStatus.FILLED, filled.state.orders.single().status)
        assertEquals(310.25, filled.state.trades.single().price, 1e-9)
    }

    @Test fun shortSellingIsRejected() {
        val r = broker.place(broker.reset(100_000.0), OrderRequest("THYAO", Side.SELL, OrderType.MARKET, 1), open, PriceTick(315.5, open))
        assertTrue(r.events.single() is PortfolioEvent.Rejected)
    }

    @Test fun netTakeProfitTriggersAndRealisesAtLeastTheTarget() {
        var s = broker.place(broker.reset(100_000.0), OrderRequest("ASELS", Side.BUY, OrderType.MARKET, 100, takeProfitPct = 2.0), open, PriceTick(100.0, open)).state
        val pos = s.positions.single()
        val tp = costs.exitPriceForNet(pos.avgPrice, 2.0)
        val r = broker.process(s, mapOf("ASELS" to PriceTick(tp + 0.5, open + 60_000, high = tp + 0.5, low = tp)), open + 60_000)
        s = r.state
        assertTrue(s.positions.isEmpty())
        val sell = s.trades.last()
        assertTrue(sell.realizedPct!! >= 2.0 - 1e-6)
        assertTrue(r.events.any { it is PortfolioEvent.ExitTriggered && it.takeProfit })
    }

    @Test fun dailyTargetAndLossLimitEvents() {
        var s = broker.place(broker.reset(10_000.0), OrderRequest("X", Side.BUY, OrderType.MARKET, 90), open, PriceTick(100.0, open)).state
        s = broker.process(s, mapOf("X" to PriceTick(100.0, open)), open, DailyGuard(1.0, 1.0)).state
        val up = broker.process(s, mapOf("X" to PriceTick(105.0, open + 60_000)), open + 60_000, DailyGuard(1.0, 1.0))
        assertTrue(up.events.any { it is PortfolioEvent.DailyTargetReached })
        val down = broker.process(s, mapOf("X" to PriceTick(95.0, open + 60_000)), open + 60_000, DailyGuard(1.0, 1.0))
        assertTrue(down.events.any { it is PortfolioEvent.DailyLossLimit })
    }

    private fun sig(inZone: Boolean, zone: Long? = 1L, price: Double = 100.0) =
        SymbolSignal("AKBNK", StrategyId.MACD, Timeframe.D1, inZone, zone, price)

    @Test fun botEntersImmediatelyWhenInBuyZoneWithoutPosition() {
        val d = Bot.decide(listOf(sig(true)), broker.reset(100_000.0), BotSettings(enabled = true, allocationPct = 20.0), BotMemory(), rules, costs, open).single()
        val o = assertNotNullOrder(d.order)
        assertEquals(Side.BUY, o.side)
        assertEquals(Owner.BOT, o.owner)
        assertTrue(costs.buyCash(100.0, o.qty) <= 20_000.0 + 1e-6)
        assertTrue(d.status.contains("AL bölgesinde"))
    }

    @Test fun botWaitsForNewSignalAfterExitInSameZone() {
        val mem = Bot.rememberExit(BotMemory(), "AKBNK", 1L)
        val same = Bot.decide(listOf(sig(true, zone = 1L)), broker.reset(100_000.0), BotSettings(enabled = true), mem, rules, costs, open).single()
        assertNull(same.order)
        assertTrue(same.status.contains("yeni AL sinyali"))
        val next = Bot.decide(listOf(sig(true, zone = 2L)), broker.reset(100_000.0), BotSettings(enabled = true), mem, rules, costs, open).single()
        assertNotNull(next.order)
    }

    @Test fun botClosesOnlyItsOwnPositionWhenCash() {
        var s = broker.reset(100_000.0)
        s = broker.place(s, OrderRequest("AKBNK", Side.BUY, OrderType.MARKET, 50, owner = Owner.USER), open, PriceTick(100.0, open)).state
        val noBotPos = Bot.decide(listOf(sig(false)), s, BotSettings(enabled = true), BotMemory(), rules, costs, open).single()
        assertNull(noBotPos.order) // the user's own position is left alone
        s = broker.place(s, OrderRequest("AKBNK", Side.BUY, OrderType.MARKET, 30, owner = Owner.BOT), open, PriceTick(100.0, open)).state
        val d = Bot.decide(listOf(sig(false)), s, BotSettings(enabled = true), BotMemory(), rules, costs, open).single()
        val o = assertNotNullOrder(d.order)
        assertEquals(Side.SELL, o.side); assertEquals(Owner.BOT, o.owner); assertEquals(30, o.qty)
    }

    @Test fun botRespectsSessionMaxPositionsAndDailyTarget() {
        assertNull(Bot.decide(listOf(sig(true)), broker.reset(1e5), BotSettings(enabled = true), BotMemory(), rules, costs, closed).single().order)
        val many = listOf("A", "B", "C").map { SymbolSignal(it, StrategyId.MACD, Timeframe.D1, true, 1L, 50.0) }
        val ds = Bot.decide(many, broker.reset(1e5), BotSettings(enabled = true, maxOpenPositions = 2), BotMemory(), rules, costs, open)
        assertEquals(2, ds.count { it.order != null })
        val hit = broker.reset(1e5).copy(targetReachedOn = "2026-12-01")
        assertNull(Bot.decide(listOf(sig(true)), hit, BotSettings(enabled = true), BotMemory(), rules, costs, open).single().order)
        assertNull(Bot.decide(listOf(sig(true)), broker.reset(1e5), BotSettings(enabled = false), BotMemory(), rules, costs, open).single().order)
    }

    private fun assertNotNullOrder(o: OrderRequest?): OrderRequest { assertNotNull(o); return o!! }
}

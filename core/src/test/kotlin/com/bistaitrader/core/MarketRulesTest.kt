package com.bistaitrader.core

import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.CostModel
import com.bistaitrader.core.market.RoundMode
import com.bistaitrader.core.market.SessionPhase
import com.bistaitrader.core.market.TradingCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MarketRulesTest {
    private val rules = BistRules.DEFAULT
    private val ticks = rules.ticks

    @Test fun tickTableBands() {
        assertEquals(0.01, ticks.tickFor(19.99), 0.0)
        assertEquals(0.02, ticks.tickFor(20.0), 0.0)
        assertEquals(0.05, ticks.tickFor(99.95), 0.0)
        assertEquals(0.10, ticks.tickFor(100.0), 0.0)
        assertEquals(0.25, ticks.tickFor(315.5), 0.0)
        assertEquals(0.50, ticks.tickFor(999.5), 0.0)
        assertEquals(1.00, ticks.tickFor(1000.0), 0.0)
        assertEquals(2.50, ticks.tickFor(2500.0), 0.0)
    }

    @Test fun roundingToTick() {
        assertEquals(12.35, ticks.round(12.345), 1e-12)
        assertEquals(25.02, ticks.round(25.01, RoundMode.UP), 1e-12)
        assertEquals(25.00, ticks.round(25.01, RoundMode.DOWN), 1e-12)
        assertEquals(315.50, ticks.round(315.6), 1e-12)
        assertEquals(315.75, ticks.round(315.7), 1e-12)
        assertTrue(ticks.isOnTick(315.25)); assertFalse(ticks.isOnTick(315.3))
        assertEquals(315.75, ticks.shift(315.5, 1), 1e-12)
        assertEquals(19.99, ticks.shift(20.0, -1), 1e-12) // moving down across a band uses the lower band's tick
    }

    @Test fun dailyPriceLimitsRoundInward() {
        val (lo, hi) = rules.priceLimit.limits(315.5, ticks) // ±10 % = 283.95 / 347.05
        assertEquals(284.0, lo, 1e-9)   // rounded UP to 0.25 grid
        assertEquals(347.0, hi, 1e-9)   // rounded DOWN
    }

    @Test fun sessionPhasesAndHolidays() {
        val cal = rules.calendar
        assertEquals(SessionPhase.CLOSED, cal.phase(TestData.ms("2026-12-01", "09:30")))
        assertEquals(SessionPhase.OPENING, cal.phase(TestData.ms("2026-12-01", "09:45")))
        assertEquals(SessionPhase.CONTINUOUS, cal.phase(TestData.ms("2026-12-01", "10:00")))
        assertEquals(SessionPhase.CLOSING, cal.phase(TestData.ms("2026-12-01", "18:05")))
        assertEquals(SessionPhase.CLOSED, cal.phase(TestData.ms("2026-12-01", "18:10")))
        assertEquals(SessionPhase.CLOSED, cal.phase(TestData.ms("2026-12-05", "11:00"))) // Saturday
        assertEquals(SessionPhase.CLOSED, cal.phase(TestData.ms("2026-10-29", "11:00"))) // Republic Day
        // Half day (28 Oct 2026): continuous trading ends early.
        assertEquals(SessionPhase.CONTINUOUS, cal.phase(TestData.ms("2026-10-28", "12:00")))
        assertEquals(SessionPhase.CLOSED, cal.phase(TestData.ms("2026-10-28", "14:00")))
        assertFalse(cal.canTrigger(TestData.ms("2026-12-01", "09:50")))
        assertTrue(cal.canTrigger(TestData.ms("2026-12-01", "15:00")))
    }

    @Test fun settlementIsTPlus2TradingDays() {
        val cal = rules.calendar
        assertEquals(LocalDate.parse("2026-12-03"), cal.settlementDate(LocalDate.parse("2026-12-01")))
        assertEquals(LocalDate.parse("2026-12-08"), cal.settlementDate(LocalDate.parse("2026-12-04"))) // Fri → Tue
        // 27 Oct 2026 (Tue) → 28 Oct (half day counts) → 30 Oct (29th is a holiday)
        assertEquals(LocalDate.parse("2026-10-30"), cal.settlementDate(LocalDate.parse("2026-10-27")))
        assertTrue(cal.barInSession(TestData.ms("2026-12-01", "10:00"), 15))
        assertFalse(cal.barInSession(TestData.ms("2026-12-01", "19:00"), 15))
        assertEquals(LocalDate.parse("2026-12-01"), TradingCalendar.localDate(TestData.ms("2026-12-01", "00:30")))
    }

    @Test fun costsAndNetReturns() {
        val c = CostModel(commissionRate = 0.002, bsmvRate = 0.05, exchangeFeeRate = 0.000025, slippageTicks = 0)
        val b = c.breakdown(100_000.0)
        assertEquals(200.0, b.commission, 1e-9)
        assertEquals(10.0, b.bsmv, 1e-9)
        assertEquals(2.5, b.exchangeFee, 1e-9)
        assertEquals(100_212.5, c.buyCash(100.0, 1000), 1e-9)
        assertEquals(99_787.5, c.sellCash(100.0, 1000), 1e-9)
        // Selling at the buy price loses both sides' costs.
        assertEquals((99_787.5 / 100_212.5 - 1) * 100, c.netReturnPct(100.0, 100.0), 1e-9)
        // Break-even and exit price for +1 % NET are exact.
        assertEquals(0.0, c.netReturnPct(100.0, c.breakEvenPrice(100.0)), 1e-6)
        assertEquals(1.0, c.netReturnPct(100.0, c.exitPriceForNet(100.0, 1.0)), 1e-6)
        assertEquals(-2.0, c.netReturnPct(100.0, c.exitPriceForNet(100.0, -2.0)), 1e-6)
        val q = c.maxQty(10_000.0, 100.0)
        assertTrue(c.buyCash(100.0, q) <= 10_000.0 && c.buyCash(100.0, q + 1) > 10_000.0)
    }

    @Test fun minimumCommissionApplies() {
        val c = CostModel(commissionRate = 0.001, minCommissionTl = 5.0)
        assertEquals(5.0, c.breakdown(1000.0).commission, 1e-9)
    }
}

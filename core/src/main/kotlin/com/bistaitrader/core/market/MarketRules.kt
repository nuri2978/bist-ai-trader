package com.bistaitrader.core.market

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

val ISTANBUL: ZoneId = ZoneId.of("Europe/Istanbul")

/** One band of the tick-size table: prices in [from, to) trade in multiples of [tick]. */
@Serializable
data class TickBand(val from: Double, val to: Double, val tick: Double)

/**
 * Price-tick table (fiyat adımları). Configurable; defaults live in [BistRules.DEFAULT].
 * All arithmetic is done in BigDecimal so that 12.34 / 0.01 never becomes 1233.9999.
 */
@Serializable
data class TickTable(val bands: List<TickBand>) {
    fun tickFor(price: Double): Double =
        bands.firstOrNull { price >= it.from && price < it.to }?.tick ?: bands.last().tick

    /** Rounds [price] to its band's tick. Buys round UP for limits only when asked (see [RoundMode]). */
    fun round(price: Double, mode: RoundMode = RoundMode.NEAREST): Double {
        if (price <= 0) return price
        val tick = BigDecimal.valueOf(tickFor(price))
        val p = BigDecimal.valueOf(price)
        val rm = when (mode) {
            RoundMode.NEAREST -> RoundingMode.HALF_UP
            RoundMode.UP -> RoundingMode.CEILING
            RoundMode.DOWN -> RoundingMode.FLOOR
        }
        val r = p.divide(tick, 0, rm).multiply(tick)
        // Rounding up may cross into the next band (e.g. 19.995 → 20.00, valid there as well).
        return r.toDouble()
    }

    fun isOnTick(price: Double): Boolean {
        val tick = BigDecimal.valueOf(tickFor(price))
        return BigDecimal.valueOf(price).remainder(tick).compareTo(BigDecimal.ZERO) == 0
    }

    /** Moves [price] by [ticks] ticks (negative = down), staying on the grid. */
    fun shift(price: Double, ticks: Int): Double {
        var p = round(price)
        repeat(kotlin.math.abs(ticks)) {
            p = if (ticks > 0) BigDecimal.valueOf(p).add(BigDecimal.valueOf(tickFor(p))).toDouble()
            else BigDecimal.valueOf(p).subtract(BigDecimal.valueOf(tickFor(p - 1e-9))).toDouble()
        }
        return p
    }
}

enum class RoundMode { NEAREST, UP, DOWN }

/** Daily price band: base price ± [pct]% (limits rounded inward onto the tick grid). */
@Serializable
data class PriceLimitRule(val pct: Double = 10.0) {
    fun limits(basePrice: Double, ticks: TickTable): Pair<Double, Double> {
        val up = ticks.round(basePrice * (1 + pct / 100), RoundMode.DOWN)
        val down = ticks.round(basePrice * (1 - pct / 100), RoundMode.UP)
        return down to up
    }
}

/** Times are Europe/Istanbul local times. */
@Serializable
data class SessionTimes(
    /** Opening session: order collection + matching (açılış seansı). */
    val openingStart: String = "09:40",
    val continuousStart: String = "10:00",
    val continuousEnd: String = "18:00",
    /** Closing session (kapanış seansı) incl. trades at closing price. */
    val closingEnd: String = "18:10",
) {
    fun t(s: String): LocalTime = LocalTime.parse(s)
}

@Serializable
data class HalfDay(val date: String, val continuousEnd: String = "12:30", val closingEnd: String = "12:40")
// Borsa İstanbul lists half days as "Until 13:00"; the exact split between continuous trading and
// the closing session on half days is not given on that page, so it is configurable.

enum class SessionPhase(val title: String) {
    CLOSED("Seans kapalı"),
    OPENING("Açılış seansı"),
    CONTINUOUS("Sürekli işlem"),
    CLOSING("Kapanış seansı"),
}

/**
 * Trading calendar: weekdays except [holidays]; [halfDays] close early.
 * Everything is configurable from settings — nothing here is hard-wired into the logic.
 */
@Serializable
data class TradingCalendar(
    val session: SessionTimes = SessionTimes(),
    /** ISO dates (yyyy-MM-dd) on which the market is closed all day. */
    val holidays: Set<String> = emptySet(),
    val halfDays: List<HalfDay> = emptyList(),
) {
    fun isTradingDay(date: LocalDate): Boolean =
        date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY && date.toString() !in holidays

    fun halfDay(date: LocalDate): HalfDay? = halfDays.firstOrNull { it.date == date.toString() }

    fun continuousEnd(date: LocalDate): LocalTime =
        halfDay(date)?.let { LocalTime.parse(it.continuousEnd) } ?: session.t(session.continuousEnd)

    fun closingEnd(date: LocalDate): LocalTime =
        halfDay(date)?.let { LocalTime.parse(it.closingEnd) } ?: session.t(session.closingEnd)

    fun phase(epochMs: Long): SessionPhase {
        val z = Instant.ofEpochMilli(epochMs).atZone(ISTANBUL)
        val d = z.toLocalDate()
        if (!isTradingDay(d)) return SessionPhase.CLOSED
        val t = z.toLocalTime()
        return when {
            t < session.t(session.openingStart) -> SessionPhase.CLOSED
            t < session.t(session.continuousStart) -> SessionPhase.OPENING
            t < continuousEnd(d) -> SessionPhase.CONTINUOUS
            t < closingEnd(d) -> SessionPhase.CLOSING
            else -> SessionPhase.CLOSED
        }
    }

    /** Orders may only trigger in continuous trading. */
    fun canTrigger(epochMs: Long): Boolean = phase(epochMs) == SessionPhase.CONTINUOUS

    fun continuousStartMs(date: LocalDate): Long = ZonedDateTime.of(date, session.t(session.continuousStart), ISTANBUL).toInstant().toEpochMilli()
    fun continuousEndMs(date: LocalDate): Long = ZonedDateTime.of(date, continuousEnd(date), ISTANBUL).toInstant().toEpochMilli()
    fun openingStartMs(date: LocalDate): Long = ZonedDateTime.of(date, session.t(session.openingStart), ISTANBUL).toInstant().toEpochMilli()
    fun closingEndMs(date: LocalDate): Long = ZonedDateTime.of(date, closingEnd(date), ISTANBUL).toInstant().toEpochMilli()

    fun nextTradingDay(date: LocalDate): LocalDate {
        var d = date.plusDays(1)
        while (!isTradingDay(d)) d = d.plusDays(1)
        return d
    }

    /** Settlement date for a trade on [date]: [days] trading days later (T+2). */
    fun settlementDate(date: LocalDate, days: Int = 2): LocalDate {
        var d = date
        repeat(days) { d = nextTradingDay(d) }
        return d
    }

    /** True if an intraday bar opening at [openMs] lies inside the trading session of its day. */
    fun barInSession(openMs: Long, minutes: Int): Boolean {
        val z = Instant.ofEpochMilli(openMs).atZone(ISTANBUL)
        val d = z.toLocalDate()
        if (!isTradingDay(d)) return false
        val start = session.t(session.openingStart)
        val end = closingEnd(d)
        val t = z.toLocalTime()
        // A bar starting before the session but ending inside it (e.g. 09:45 bar covers 09:45-10:00) is valid.
        return !t.isBefore(start.minusMinutes(minutes.toLong() - 1)) && t.isBefore(end)
    }

    companion object {
        fun localDate(epochMs: Long): LocalDate = Instant.ofEpochMilli(epochMs).atZone(ISTANBUL).toLocalDate()
    }
}

/**
 * All exchange rules in one configurable object. [DEFAULT] holds the values used when the
 * user has not changed anything; [DEFAULT_SOURCE_NOTE] documents where they come from.
 */
@Serializable
data class BistRules(
    val ticks: TickTable,
    val priceLimit: PriceLimitRule = PriceLimitRule(10.0),
    val calendar: TradingCalendar = TradingCalendar(),
    /** Settlement lag in trading days (T+2). */
    val settlementDays: Int = 2,
    /** Short selling is disabled in V1 (long only). */
    val allowShort: Boolean = false,
    /** Lot size: BIST shares trade in units of 1 share. */
    val lotSize: Int = 1,
) {
    companion object {
        val DEFAULT_TICKS = TickTable(
            listOf(
                TickBand(0.0, 20.0, 0.01),
                TickBand(20.0, 50.0, 0.02),
                TickBand(50.0, 100.0, 0.05),
                TickBand(100.0, 250.0, 0.10),
                TickBand(250.0, 500.0, 0.25),
                TickBand(500.0, 1000.0, 0.50),
                TickBand(1000.0, 2500.0, 1.00),
                TickBand(2500.0, Double.MAX_VALUE, 2.50),
            ),
        )
        val DEFAULT = BistRules(ticks = DEFAULT_TICKS, calendar = Holidays.calendar())
        /** Where each default comes from (shown in Settings). Checked on 30.11.2026. */
        const val DEFAULT_SOURCE_NOTE =
            "Fiyat adımları ve ±%10 fiyat marjı (taban fiyat: önceki kapanış, limitler içe yuvarlanır): Borsa İstanbul " +
                "\"Equity Market – Market Functioning\" sayfası. T+2 takas: \"Settlement Principles\". Borsa payı 0,25 baz puan: " +
                "Borsa İstanbul ücret tarifesi. Tatiller 2023–2026: \"Official Holidays\" (yarım gün: 13:00'e kadar). " +
                "Seans saatleri (09:40 açılış, 10:00–18:00 sürekli işlem, 18:00–18:10 kapanış): işlem saatleri tablosu resim olarak " +
                "yayınlandığından metin olarak doğrulanamadı; yalnızca 09:40 açılış dipnottan doğrulandı. 2027 tatilleri tahminidir. " +
                "Tüm değerler Ayarlar > Borsa kuralları'ndan değiştirilebilir."
    }
}

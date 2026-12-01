package com.bistaitrader.core

import com.bistaitrader.core.market.ISTANBUL
import com.bistaitrader.core.model.Candle
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.math.sin

object TestData {
    fun ms(date: String, time: String = "00:00"): Long =
        ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), ISTANBUL).toInstant().toEpochMilli()

    /** Weekday 15-minute bars 10:00–17:45 starting at [startDate], prices from [price]. */
    fun intraday(startDate: String, days: Int, price: (Int) -> Double): List<Candle> {
        val out = ArrayList<Candle>()
        var d = LocalDate.parse(startDate)
        var i = 0
        while (out.size < days * 32) {
            if (d.dayOfWeek.value <= 5) {
                for (k in 0 until 32) {
                    val t = ZonedDateTime.of(d, LocalTime.of(10, 0).plusMinutes(15L * k), ISTANBUL).toInstant().toEpochMilli()
                    val p = price(i); val prev = if (i == 0) p else price(i - 1)
                    out += Candle(t, prev, maxOf(p, prev) * 1.001, minOf(p, prev) * 0.999, p, 1000.0)
                    i++
                }
            }
            d = d.plusDays(1)
        }
        return out
    }

    fun daily(startDate: String, n: Int, price: (Int) -> Double): List<Candle> {
        val out = ArrayList<Candle>()
        var d = LocalDate.parse(startDate)
        var i = 0
        while (out.size < n) {
            if (d.dayOfWeek.value <= 5) {
                val p = price(i); val prev = if (i == 0) p else price(i - 1)
                out += Candle(ZonedDateTime.of(d, LocalTime.MIDNIGHT, ISTANBUL).toInstant().toEpochMilli(), prev, maxOf(p, prev) * 1.005, minOf(p, prev) * 0.995, p, 1e6)
                i++
            }
            d = d.plusDays(1)
        }
        return out
    }

    fun wave(i: Int, base: Double = 100.0, amp: Double = 5.0, period: Double = 40.0, drift: Double = 0.0) =
        base + amp * sin(i * 2 * Math.PI / period) + drift * i
}

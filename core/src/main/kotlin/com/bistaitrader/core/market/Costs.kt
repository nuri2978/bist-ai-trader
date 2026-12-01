package com.bistaitrader.core.market

import kotlinx.serialization.Serializable

/**
 * Trading costs, each configurable separately (all rates are fractions, 0.001 = ‰1 = %0,1):
 *  - [commissionRate]: broker commission on traded value,
 *  - [bsmvRate]: BSMV (banking & insurance transaction tax) charged ON the commission,
 *  - [exchangeFeeRate]: Borsa İstanbul fee (borsa payı) on traded value.
 *  - [slippageTicks]: assumed adverse ticks per market fill (used by backtests and market orders).
 * Every return shown in the app is NET of buy- and sell-side costs.
 */
@Serializable
data class CostModel(
    val commissionRate: Double = 0.0015,
    val bsmvRate: Double = 0.05,
    val exchangeFeeRate: Double = 0.000025,
    val minCommissionTl: Double = 0.0,
    val slippageTicks: Int = 1,
) {
    /** Cost rate per side as a fraction of traded value (ignoring the minimum commission). */
    val sideRate: Double get() = commissionRate * (1 + bsmvRate) + exchangeFeeRate

    data class Breakdown(val commission: Double, val bsmv: Double, val exchangeFee: Double) {
        val total: Double get() = commission + bsmv + exchangeFee
    }

    fun breakdown(tradeValue: Double): Breakdown {
        val c = maxOf(tradeValue * commissionRate, if (tradeValue > 0) minCommissionTl else 0.0)
        return Breakdown(c, c * bsmvRate, tradeValue * exchangeFeeRate)
    }

    fun cost(tradeValue: Double): Double = breakdown(tradeValue).total

    /** Cash needed to buy [qty] at [price] (value + costs). */
    fun buyCash(price: Double, qty: Long): Double = price * qty + cost(price * qty)

    /** Cash received for selling [qty] at [price] (value − costs). */
    fun sellCash(price: Double, qty: Long): Double = price * qty - cost(price * qty)

    /** Net % result of a round trip, after both sides' costs. */
    fun netReturnPct(buyPrice: Double, sellPrice: Double, qty: Long = 1_000): Double {
        val paid = buyCash(buyPrice, qty)
        return (sellCash(sellPrice, qty) / paid - 1) * 100
    }

    /** Sell price at which the round trip is exactly 0 % net (başa baş), ignoring min commission. */
    fun breakEvenPrice(buyPrice: Double): Double = buyPrice * (1 + sideRate) / (1 - sideRate)

    /** Gross sell price needed for a NET result of [netPct] % (TP: positive, SL: negative). */
    fun exitPriceForNet(buyPrice: Double, netPct: Double): Double =
        buyPrice * (1 + sideRate) * (1 + netPct / 100) / (1 - sideRate)

    /** Largest whole quantity affordable with [cash] at [price] including costs. */
    fun maxQty(cash: Double, price: Double): Long {
        if (price <= 0 || cash <= 0) return 0
        var q = (cash / (price * (1 + sideRate))).toLong()
        while (q > 0 && buyCash(price, q) > cash + 1e-9) q--
        return q
    }
}

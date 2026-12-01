package com.bistaitrader.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.Disclaimer
import com.bistaitrader.app.ui.components.LabelValue
import com.bistaitrader.app.ui.components.LineSeries
import com.bistaitrader.app.ui.components.NumberField
import com.bistaitrader.app.ui.components.SectionCard
import com.bistaitrader.app.ui.components.SimpleLineChart
import com.bistaitrader.app.ui.components.changeColor
import com.bistaitrader.app.ui.components.parseNumber
import com.bistaitrader.app.ui.theme.TradingTheme
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.portfolio.Owner
import com.bistaitrader.core.portfolio.PositionView
import com.bistaitrader.core.portfolio.Side

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortfolioScreen(vm: AppViewModel) {
    val p by vm.portfolio.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val quotes by vm.quotes.collectAsStateWithLifecycle()
    val colors = TradingTheme.colors
    var resetOpen by remember { mutableStateOf(false) }
    val price = { s: String -> quotes[s]?.quote?.price ?: p.trades.lastOrNull { it.symbol == s }?.price }
    val equity = p.equity(settings.costs, price)
    val unrealized = p.positions.sumOf { pos -> price(pos.symbol)?.let { settings.costs.sellCash(it, pos.qty) - pos.costBasis } ?: 0.0 }
    val now = System.currentTimeMillis()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_portfolio")) {
        Text("Sanal portföy", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
        SectionCard(title = "Özet") {
            LabelValue("Toplam değer (net, satış masrafı düşülmüş)", Fmt.tl(equity))
            LabelValue("Nakit", Fmt.tl(p.cash))
            LabelValue("Başlangıç", Fmt.tl(p.initialCash))
            LabelValue("Toplam getiri", Fmt.percent((equity / p.initialCash - 1) * 100), valueColor = changeColor(equity - p.initialCash))
            LabelValue("Gerçekleşen K/Z", Fmt.signedTl(p.realizedPnl), valueColor = changeColor(p.realizedPnl))
            LabelValue("Gerçekleşmemiş K/Z", Fmt.signedTl(unrealized), valueColor = changeColor(unrealized))
            LabelValue("Ödenen masraf", Fmt.tl(p.feesPaid))
            LabelValue("Kazanma oranı", "%" + Fmt.number(p.winRatePct, 0) + " (${p.closedTrades.size} satış)")
            OutlinedButton(onClick = { resetOpen = true }, modifier = Modifier.testTag("reset_portfolio")) { Text("Portföyü sıfırla") }
        }
        if (p.equityHistory.size > 1) SectionCard(title = "Portföy değeri") {
            SimpleLineChart(listOf(LineSeries(p.equityHistory.map { it.second }, colors.neutral, 2f)), Modifier.fillMaxWidth().height(140.dp), baseline = p.initialCash) { Fmt.compact(it) }
        }
        SectionCard(title = "Günlük getiri takvimi (net)", modifier = Modifier.testTag("calendar")) {
            if (p.dailyReturns.isEmpty()) Text("Henüz kayıt yok", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                p.dailyReturns.entries.sortedBy { it.key }.takeLast(60).forEach { (day, r) ->
                    val bg = when {
                        r >= settings.bot.dailyTargetPct -> colors.up
                        r < 0 -> colors.down.copy(alpha = 0.6f)
                        else -> colors.neutral.copy(alpha = 0.35f)
                    }
                    Box(Modifier.size(width = 54.dp, height = 40.dp).background(bg, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(day.substring(8, 10) + "." + day.substring(5, 7), fontSize = 10.sp)
                            Text(Fmt.percent(r, 1), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Text("Yeşil: günlük %${Fmt.number(settings.bot.dailyTargetPct, 1)} hedefine ulaşılan gün.", style = MaterialTheme.typography.labelSmall)
        }
        SectionCard(title = "Pozisyonlar", modifier = Modifier.testTag("positions")) {
            if (p.positions.isEmpty()) Text("Açık pozisyon yok", style = MaterialTheme.typography.bodySmall)
            p.positions.forEach { pos ->
                val v = PositionView.of(pos, price(pos.symbol), settings.costs, equity, now)
                Text("${pos.symbol} · ${pos.qty} lot · ${if (pos.owner == Owner.BOT) "bot" else "elle"}", fontWeight = FontWeight.SemiBold)
                LabelValue("Ort. fiyat / son", "${Fmt.price(pos.avgPrice)} / ${v.lastPrice?.let { Fmt.price(it) } ?: "—"}")
                LabelValue("Başa baş fiyatı", Fmt.price(v.breakEven))
                LabelValue("Gerçekleşmemiş K/Z (net)", (v.unrealizedPnl?.let { Fmt.signedTl(it) } ?: "—") + (v.unrealizedPct?.let { " (${Fmt.percent(it)})" } ?: ""), valueColor = changeColor(v.unrealizedPnl))
                LabelValue("Tutma süresi / portföy payı", "${Fmt.duration(v.holdMs)} / %${v.sharePct?.let { Fmt.number(it, 1) } ?: "—"}")
                if (pos.takeProfitPct > 0 || pos.stopLossPct > 0) LabelValue("NET kâr-al / zarar-kes", "%${Fmt.number(pos.takeProfitPct, 1)} / %${Fmt.number(pos.stopLossPct, 1)}")
                HorizontalDivider()
            }
        }
        SectionCard(title = "Bekleyen emirler", modifier = Modifier.testTag("pending_orders")) {
            if (p.pendingOrders.isEmpty()) Text("Bekleyen emir yok", style = MaterialTheme.typography.bodySmall)
            p.pendingOrders.forEach { o ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${o.symbol} ${if (o.side == Side.BUY) "AL" else "SAT"} ${o.qty} lot ${o.limitPrice?.let { "@ " + Fmt.price(it) } ?: "piyasa"}", modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.cancelOrder(o.id) }, modifier = Modifier.testTag("cancel_${o.id}")) { Text("İptal") }
                }
            }
        }
        SectionCard(title = "İşlem geçmişi") {
            if (p.trades.isEmpty()) Text("Henüz işlem yok", style = MaterialTheme.typography.bodySmall)
            p.trades.takeLast(50).reversed().forEach { t ->
                Text("${Fmt.dateTime(t.time)} · ${t.symbol} ${if (t.side == Side.BUY) "ALIŞ" else "SATIŞ"} ${t.qty} @ ${Fmt.price(t.price)} · masraf ${Fmt.tl(t.fees)} · takas ${t.settlementDate}" +
                    (t.realizedPnl?.let { " · net ${Fmt.signedTl(it)}" } ?: "") + (if (t.reason.isNotBlank()) " · ${t.reason}" else ""),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Disclaimer()
    }

    if (resetOpen) {
        var amount by remember { mutableStateOf(Fmt.number(settings.initialBalance, 0).replace(".", "")) }
        AlertDialog(
            onDismissRequest = { resetOpen = false },
            title = { Text("Portföyü sıfırla") },
            text = { NumberField("Başlangıç bakiyesi", amount, { amount = it }, suffix = "₺", tag = "reset_amount") },
            confirmButton = { TextButton(onClick = { parseNumber(amount)?.takeIf { it > 0 }?.let { vm.resetPortfolio(it) }; resetOpen = false }, modifier = Modifier.testTag("confirm_reset")) { Text("Sıfırla") } },
            dismissButton = { TextButton(onClick = { resetOpen = false }) { Text("Vazgeç") } },
        )
    }
}

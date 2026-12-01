package com.bistaitrader.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.CandlestickChart
import com.bistaitrader.app.ui.components.ChartViewport
import com.bistaitrader.app.ui.components.ChipRow
import com.bistaitrader.app.ui.components.IndicatorChart
import com.bistaitrader.app.ui.components.LineSeries
import com.bistaitrader.app.ui.components.NumberField
import com.bistaitrader.app.ui.components.SectionCard
import com.bistaitrader.app.ui.components.parseNumber
import com.bistaitrader.app.ui.theme.TradingTheme
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.indicators.Indicators
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists
import com.bistaitrader.core.portfolio.OrderRequest
import com.bistaitrader.core.portfolio.OrderType
import com.bistaitrader.core.portfolio.Side
import com.bistaitrader.core.strategy.StrategyId

@Composable
fun DetailScreen(vm: AppViewModel, symbol: String, onBack: () -> Unit) {
    val st by vm.detail.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    LaunchedEffect(symbol) { vm.openDetail(symbol) }
    val viewport = remember(symbol, st.timeframe) { ChartViewport() }
    val colors = TradingTheme.colors

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_detail")) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Geri") }
            Text(symbol, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            st.candles.lastOrNull()?.let { Text(Fmt.price(it.close) + " ₺") }
        }
        ChipRow(
            Timeframe.entries.map { it.code to it.label }, st.timeframe.code,
            { code -> vm.openDetail(symbol, Timeframe.fromCode(code)) }, Modifier.padding(horizontal = 12.dp), tagPrefix = "tf_",
        )
        if (st.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
        st.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp).testTag("detail_error")) }

        if (st.candles.isNotEmpty()) {
            val closes = st.candles.map { it.close }
            CandlestickChart(
                candles = st.candles, viewport = viewport, intraday = st.timeframe.intraday,
                overlays = listOf(LineSeries(Indicators.ema(closes, 20), colors.ema20), LineSeries(Indicators.ema(closes, 50), colors.ema50), LineSeries(Indicators.ema(closes, 200), colors.ema200)),
                modifier = Modifier.fillMaxWidth().height(300.dp).padding(horizontal = 8.dp),
            )
            Text("RSI (14)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
            IndicatorChart(st.candles.map { it.time }, listOf(LineSeries(Indicators.rsi(closes), colors.neutral)), viewport,
                Modifier.fillMaxWidth().height(90.dp).padding(horizontal = 8.dp), fixedRange = 0.0..100.0, guides = listOf(30.0, 70.0), decimals = 0, tag = "rsi_chart")
            Text("İki parmakla yakınlaştır, kaydırarak geçmişe git, çift dokunuşla sıfırla. Yalnızca kapanmış mumlar gösterilir.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
        }

        if (!Watchlists.isIndex(symbol)) {
            st.signal?.let { sig ->
                SectionCard(title = "Sinyal") {
                    val stance = when {
                        sig.strategy == null -> "NAKİT"
                        sig.inBuyZone -> "AL bölgesi"
                        else -> "NAKİT bölgesi"
                    }
                    Text(stance, style = MaterialTheme.typography.headlineSmall,
                        color = if (sig.inBuyZone) colors.up else colors.neutral, modifier = Modifier.testTag("signal_stance"))
                    Text("Strateji: ${sig.strategy?.title ?: "yok"} (${sig.chosenBy})", style = MaterialTheme.typography.bodySmall)
                    if (sig.delayedIntraday) Text("⚠ Gecikmeli veri: gün içi sinyaller gerçekte daha kötü sonuç verebilir.", color = colors.warning, style = MaterialTheme.typography.bodySmall)
                    if (sig.reasons.isNotEmpty()) {
                        Text("Neden?", style = MaterialTheme.typography.titleSmall)
                        sig.reasons.forEach { r ->
                            Text("• ${r.text}", style = MaterialTheme.typography.bodySmall,
                                color = when (r.direction) { 1 -> colors.up; -1 -> colors.down; else -> MaterialTheme.colorScheme.onSurface })
                        }
                    }
                    if (sig.suggestedTp > 0 || sig.suggestedSl > 0)
                        Text("Önerilen NET kâr-al %${Fmt.number(sig.suggestedTp, 1)} · zarar-kes %${Fmt.number(sig.suggestedSl, 1)} (doğrulamada bulundu)", style = MaterialTheme.typography.bodySmall)
                    StrategyPicker(st.timeframe, settings.strategyOverride[symbol]) { id ->
                        vm.updateSettings { s -> s.copy(strategyOverride = if (id == null) s.strategyOverride - symbol else s.strategyOverride + (symbol to id)) }
                        vm.openDetail(symbol, st.timeframe)
                    }
                }
            }
            OrderForm(vm, symbol, st.candles.lastOrNull()?.close)
        }
    }
}

@Composable
private fun StrategyPicker(tf: Timeframe, current: StrategyId?, onPick: (StrategyId?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag("strategy_picker")) { Text(current?.title ?: "Strateji: otomatik (doğrulama)") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Otomatik (doğrulamada seçilen)") }, onClick = { open = false; onPick(null) })
            StrategyId.forTimeframe(tf).forEach { id ->
                DropdownMenuItem(text = { Text(id.title) }, onClick = { open = false; onPick(id) })
            }
        }
    }
}

@Composable
private fun OrderForm(vm: AppViewModel, symbol: String, last: Double?) {
    var side by rememberSaveable { mutableStateOf(Side.BUY.name) }
    var type by rememberSaveable { mutableStateOf(OrderType.MARKET.name) }
    var qty by rememberSaveable { mutableStateOf("10") }
    var limit by rememberSaveable { mutableStateOf("") }
    var tp by rememberSaveable { mutableStateOf("") }
    var sl by rememberSaveable { mutableStateOf("") }
    SectionCard(title = "Sanal emir", modifier = Modifier.testTag("order_form")) {
        ChipRow(listOf(Side.BUY.name to "Al", Side.SELL.name to "Sat"), side, { side = it }, tagPrefix = "side_")
        ChipRow(listOf(OrderType.MARKET.name to "Piyasa", OrderType.LIMIT.name to "Limit"), type, { type = it }, tagPrefix = "type_")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Lot", qty, { qty = it }, Modifier.weight(1f), tag = "qty")
            if (type == OrderType.LIMIT.name) NumberField("Limit fiyat", limit, { limit = it }, Modifier.weight(1f), tag = "limit", suffix = "₺")
        }
        if (side == Side.BUY.name) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("NET kâr-al", tp, { tp = it }, Modifier.weight(1f), tag = "tp", suffix = "%")
            NumberField("NET zarar-kes", sl, { sl = it }, Modifier.weight(1f), tag = "sl", suffix = "%")
        }
        last?.let { Text("Son kapanış ${Fmt.price(it)} ₺ (gecikmeli). Masraflar dahil net hesaplanır.", style = MaterialTheme.typography.labelSmall) }
        Button(
            onClick = {
                val q = parseNumber(qty)?.toLong() ?: 0
                vm.placeOrder(OrderRequest(symbol, Side.valueOf(side), OrderType.valueOf(type), q,
                    limitPrice = if (type == OrderType.LIMIT.name) parseNumber(limit) else null,
                    takeProfitPct = parseNumber(tp) ?: 0.0, stopLossPct = parseNumber(sl) ?: 0.0, note = "Elle"))
            },
            modifier = Modifier.fillMaxWidth().testTag("place_order"),
        ) { Text(if (side == Side.BUY.name) "Sanal AL emri ver" else "Sanal SAT emri ver") }
    }
}

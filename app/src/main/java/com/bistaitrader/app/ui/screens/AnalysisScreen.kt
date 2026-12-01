package com.bistaitrader.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.ChipRow
import com.bistaitrader.app.ui.components.Disclaimer
import com.bistaitrader.app.ui.components.LabelValue
import com.bistaitrader.app.ui.components.LineSeries
import com.bistaitrader.app.ui.components.SectionCard
import com.bistaitrader.app.ui.components.SimpleLineChart
import com.bistaitrader.app.ui.components.changeColor
import com.bistaitrader.app.ui.theme.TradingTheme
import com.bistaitrader.core.backtest.BacktestResult
import com.bistaitrader.core.backtest.EvaluationReport
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.model.Timeframe
import com.bistaitrader.core.model.Watchlists

@Composable
fun AnalysisScreen(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val reports by vm.reports.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val stocks = settings.watchlist.filterNot { Watchlists.isIndex(it) }
    var symbol by rememberSaveable { mutableStateOf(stocks.firstOrNull() ?: "THYAO") }
    var tf by rememberSaveable { mutableStateOf(settings.timeframe.code) }
    var open by remember { mutableStateOf(false) }
    val rep = reports["$symbol|$tf"]

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_analysis")) {
        Text("Analiz ve geriye dönük test", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag("analysis_symbol")) { Text(symbol) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                stocks.forEach { s -> DropdownMenuItem(text = { Text(s) }, onClick = { symbol = s; open = false }) }
            }
            Button(onClick = { vm.evaluate(symbol, Timeframe.fromCode(tf) ?: Timeframe.D1) }, enabled = !busy, modifier = Modifier.testTag("run_evaluation")) { Text("Değerlendir") }
        }
        ChipRow(Timeframe.entries.map { it.code to it.label }, tf, { tf = it }, Modifier.padding(12.dp), tagPrefix = "atf_")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (rep == null) {
            Text("Bu hisse ve zaman dilimi için henüz rapor yok. \"Değerlendir\" önbellekteki geçmiş veriyle %60 eğitim / %20 doğrulama / %20 test yapar.",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
        } else ReportView(rep)
        Disclaimer()
    }
}

@Composable
private fun ReportView(r: EvaluationReport) {
    val colors = TradingTheme.colors
    SectionCard(title = "${r.symbol} · ${Timeframe.fromCode(r.timeframe)?.label}", modifier = Modifier.testTag("report")) {
        Text("Kaynak: ${r.sourceName} · ${if (r.delayMinutes > 0) "${r.delayMinutes} dk gecikme backtest'e dahil" else "gecikmesiz"} · ${r.bars} mum", style = MaterialTheme.typography.bodySmall)
        Text("Eğitim ${Fmt.date(r.trainFrom)} · doğrulama ${Fmt.date(r.validationFrom)} · test ${Fmt.date(r.testFrom)} – ${Fmt.date(r.testTo)}", style = MaterialTheme.typography.bodySmall)
        if (r.delayMinutes > 0 && Timeframe.fromCode(r.timeframe)?.intraday == true)
            Text("⚠ Gecikmeli veriyle gün içi işlem sonuçları gerçekte daha kötü olabilir.", color = colors.warning, style = MaterialTheme.typography.bodySmall)
        Text(r.verdict(), fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("verdict"))
        Text("Bot stratejisi: ${r.selected?.title ?: "NAKİT"} — ${r.selectionNote}", style = MaterialTheme.typography.bodySmall)
    }
    r.selectedEval?.let { s ->
        SectionCard(title = "Seçilen strateji – TEST dönemi (NET)") {
            Metrics(s.test, r.targetPct)
            if (s.test.equityCurve.size > 1) SimpleLineChart(listOf(LineSeries(s.test.equityCurve, colors.neutral, 2f)), Modifier.fillMaxWidth().height(120.dp), baseline = 1.0) { Fmt.number(it, 3) }
        }
    }
    SectionCard(title = "Al-tut karşılaştırması (test dönemi)") {
        LabelValue("Hisse al-tut (net)", Fmt.percent(r.buyHoldStock.totalReturnPct), valueColor = changeColor(r.buyHoldStock.totalReturnPct))
        LabelValue("Hisse al-tut: %${Fmt.number(r.targetPct, 1)} hedef gün oranı", "%" + Fmt.number(r.buyHoldStock.targetHitRatePct, 1))
        r.buyHoldIndex?.let {
            LabelValue("XU100 al-tut (masrafsız)", Fmt.percent(it.totalReturnPct), valueColor = changeColor(it.totalReturnPct))
            LabelValue("XU100: hedef gün oranı", "%" + Fmt.number(it.targetHitRatePct, 1))
        } ?: Text("XU100 verisi yok", style = MaterialTheme.typography.bodySmall)
    }
    r.exit?.let { e ->
        SectionCard(title = "Önerilen kâr-al / zarar-kes (NET)") {
            LabelValue("Kâr-al / zarar-kes", "%${Fmt.number(e.takeProfitPct, 1)} / %${Fmt.number(e.stopLossPct, 1)}" + if (e.takeProfitPct == 0.0 && e.stopLossPct == 0.0) " (kullanma)" else "")
            LabelValue("Test getirisi (TP/SL ile)", Fmt.percent(e.test.totalReturnPct), valueColor = changeColor(e.test.totalReturnPct))
            LabelValue("Test getirisi (TP/SL'siz)", Fmt.percent(e.testWithoutExits.totalReturnPct), valueColor = changeColor(e.testWithoutExits.totalReturnPct))
            Text("Izgara araması yalnızca doğrulama döneminde yapıldı.", style = MaterialTheme.typography.labelSmall)
        }
    }
    r.model?.let { m ->
        SectionCard(title = "AI modeli (lojistik regresyon)") {
            LabelValue("Test doğruluğu", "%" + Fmt.number(m.testAccuracyPct, 1))
            LabelValue("Hep çoğunluk sınıfını tahmin", "%" + Fmt.number(m.baselineAccuracyPct, 1))
            LabelValue("AUC (0,5 = şans)", Fmt.number(m.testAuc, 3))
            if (m.testAccuracyPct <= m.baselineAccuracyPct) Text("Model test döneminde basit tahmini geçemedi.", color = colors.warning, style = MaterialTheme.typography.bodySmall)
        }
    } ?: SectionCard { Text("AI modeli: yeterli geçmiş yok, eğitilmedi.", style = MaterialTheme.typography.bodySmall) }
    SectionCard(title = "Tüm stratejiler (doğrulama → test)") {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                Row { listOf("Strateji" to 170, "Doğr. ort.gün" to 90, "Test hedef gün" to 90, "Test ort.gün" to 90, "En kötü gün" to 90, "Maks.düşüş" to 80, "Test toplam" to 90, "İşlem" to 50)
                    .forEach { (h, w) -> Text(h, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(w.dp)) } }
                r.strategies.forEach { s ->
                    Row(Modifier.testTag("strategy_row_${s.id.name}")) {
                        Text(s.id.title + if (s.id == r.selected) " ✓" else "", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(170.dp))
                        Cell(Fmt.percent(s.validation.avgDailyReturnPct, 3), s.validation.avgDailyReturnPct)
                        Cell("%" + Fmt.number(s.test.targetHitRatePct, 1), null)
                        Cell(Fmt.percent(s.test.avgDailyReturnPct, 3), s.test.avgDailyReturnPct)
                        Cell(Fmt.percent(s.test.worstDayPct), s.test.worstDayPct)
                        Cell("-%" + Fmt.number(s.test.maxDrawdownPct, 1), null, 80)
                        Cell(Fmt.percent(s.test.totalReturnPct), s.test.totalReturnPct)
                        Text("${s.test.trades}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(50.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Cell(text: String, v: Double?, w: Int = 90) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = changeColor(v), modifier = Modifier.width(w.dp))
}

@Composable
private fun Metrics(t: BacktestResult, target: Double) {
    LabelValue("Günlük %${Fmt.number(target, 1)} hedefine ulaşılan gün oranı", "%" + Fmt.number(t.targetHitRatePct, 1) + " (${t.tradingDays} gün)")
    LabelValue("Ortalama günlük net getiri", Fmt.percent(t.avgDailyReturnPct, 3), valueColor = changeColor(t.avgDailyReturnPct))
    LabelValue("En kötü gün", Fmt.percent(t.worstDayPct), valueColor = changeColor(t.worstDayPct))
    LabelValue("En büyük düşüş", "-%" + Fmt.number(t.maxDrawdownPct, 2))
    LabelValue("Toplam net getiri", Fmt.percent(t.totalReturnPct), valueColor = changeColor(t.totalReturnPct))
    LabelValue("İşlem / kazanma oranı", "${t.trades} / %${Fmt.number(t.winRatePct, 0)}")
    LabelValue("Ödenen masraf", Fmt.tl(t.feesPaid))
}

package com.bistaitrader.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.ChipRow
import com.bistaitrader.app.ui.components.Disclaimer
import com.bistaitrader.app.ui.components.NumberField
import com.bistaitrader.app.ui.components.SectionCard
import com.bistaitrader.app.ui.components.parseNumber
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.model.Timeframe

@Composable
fun ToggleRow(label: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}

@Composable
fun BotScreen(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val status by vm.botStatus.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val lastCheck by vm.lastCheck.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val b = settings.bot
    var alloc by remember(b.allocationPct) { mutableStateOf(Fmt.number(b.allocationPct, 1)) }
    var maxPos by remember(b.maxOpenPositions) { mutableStateOf(b.maxOpenPositions.toString()) }
    var target by remember(b.dailyTargetPct) { mutableStateOf(Fmt.number(b.dailyTargetPct, 2)) }
    var loss by remember(b.dailyLossLimitPct) { mutableStateOf(Fmt.number(b.dailyLossLimitPct, 2)) }
    var tp by remember(b.takeProfitPct) { mutableStateOf(Fmt.number(b.takeProfitPct, 2)) }
    var sl by remember(b.stopLossPct) { mutableStateOf(Fmt.number(b.stopLossPct, 2)) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_bot")) {
        Text("Otomatik sanal işlem", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
        SectionCard {
            ToggleRow("Otomatik işlem", b.enabled, "bot_switch") { vm.setBotEnabled(it) }
            Text("Açıldığı anda kontrol çalışır; strateji AL bölgesindeyse ve pozisyon yoksa hemen girer. Yalnızca botun açtığı pozisyonları kapatır.", style = MaterialTheme.typography.bodySmall)
            ToggleRow("Seans boyunca dakikada bir izle (kalıcı bildirim)", settings.foregroundWatch, "fgs_switch") { vm.setForegroundWatch(ctx, it) }
            Text("Kapalıyken arka plan kontrolü 15 dakikada birdir (Android sınırı). Seans dışında servis kapanır.", style = MaterialTheme.typography.bodySmall)
            Text("Zaman dilimi", style = MaterialTheme.typography.titleSmall)
            ChipRow(Timeframe.entries.map { it.code to it.label }, settings.timeframe.code, { c -> vm.updateSettings { it.copy(timeframe = Timeframe.fromCode(c) ?: Timeframe.D1) } }, tagPrefix = "bot_tf_")
            if (settings.timeframe.intraday) Text("⚠ Gecikmeli veride gün içi stratejiler gerçekte daha kötü sonuç verebilir; gecikmeli veri modunda günlük stratejiler önerilir.", style = MaterialTheme.typography.bodySmall)
            Text("Son kontrol: ${if (lastCheck > 0) Fmt.dateTime(lastCheck) else "—"}", style = MaterialTheme.typography.labelSmall)
            Button(onClick = { vm.runCheckNow() }, enabled = !busy, modifier = Modifier.testTag("check_now")) { Text("Şimdi kontrol et") }
        }
        SectionCard(title = "Para yönetimi ve günlük hedef (NET)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Hisse başına bakiye", alloc, { alloc = it }, Modifier.weight(1f), suffix = "%", tag = "alloc")
                NumberField("En fazla açık poz.", maxPos, { maxPos = it }, Modifier.weight(1f), tag = "max_pos")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Günlük hedef", target, { target = it }, Modifier.weight(1f), suffix = "%", tag = "target")
                NumberField("Günlük zarar limiti", loss, { loss = it }, Modifier.weight(1f), suffix = "%", tag = "loss")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Kâr-al (öneri yoksa)", tp, { tp = it }, Modifier.weight(1f), suffix = "%")
                NumberField("Zarar-kes (öneri yoksa)", sl, { sl = it }, Modifier.weight(1f), suffix = "%")
            }
            ToggleRow("Önerilen kâr-al/zarar-kes'i kullan", b.useSuggestedExits, "use_suggested") { on -> vm.updateSettings { it.copy(bot = it.bot.copy(useSuggestedExits = on)) } }
            ToggleRow("Seans kapanmadan gün içi pozisyonları kapat", b.flattenBeforeClose, "flatten") { on -> vm.updateSettings { it.copy(bot = it.bot.copy(flattenBeforeClose = on)) } }
            Button(onClick = {
                vm.updateSettings { s -> s.copy(bot = s.bot.copy(
                    allocationPct = parseNumber(alloc)?.coerceIn(1.0, 100.0) ?: s.bot.allocationPct,
                    maxOpenPositions = maxPos.toIntOrNull()?.coerceIn(1, 30) ?: s.bot.maxOpenPositions,
                    dailyTargetPct = parseNumber(target)?.coerceAtLeast(0.0) ?: s.bot.dailyTargetPct,
                    dailyLossLimitPct = parseNumber(loss)?.coerceAtLeast(0.0) ?: s.bot.dailyLossLimitPct,
                    takeProfitPct = parseNumber(tp)?.coerceAtLeast(0.0) ?: s.bot.takeProfitPct,
                    stopLossPct = parseNumber(sl)?.coerceAtLeast(0.0) ?: s.bot.stopLossPct,
                )) }
            }, modifier = Modifier.testTag("save_bot")) { Text("Kaydet") }
        }
        SectionCard(title = "Bot ne yapıyor?", modifier = Modifier.testTag("bot_status")) {
            if (status.isEmpty()) Text("Henüz kontrol yapılmadı", style = MaterialTheme.typography.bodySmall)
            status.forEach { d ->
                Column {
                    Text(d.symbol, fontWeight = FontWeight.SemiBold)
                    Text(d.status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Disclaimer()
    }
}

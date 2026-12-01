package com.bistaitrader.app.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.data.NotifyMode
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.ChipRow
import com.bistaitrader.app.ui.components.Disclaimer
import com.bistaitrader.app.ui.components.LabelValue
import com.bistaitrader.app.ui.components.NumberField
import com.bistaitrader.app.ui.components.SectionCard
import com.bistaitrader.app.ui.components.parseNumber
import com.bistaitrader.core.data.SelectionState
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.market.BistRules
import com.bistaitrader.core.market.HalfDay
import com.bistaitrader.core.market.Holidays
import com.bistaitrader.core.model.Watchlists

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val sourceEvents by vm.sourceEvents.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("screen_settings")) {
        Text("Ayarlar", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))

        // ------------------------------------------------ data source
        var url by remember(s.licensedUrl) { mutableStateOf(s.licensedUrl) }
        var key by remember { mutableStateOf("") }
        SectionCard(title = "Veri kaynağı", modifier = Modifier.testTag("data_source")) {
            val mode = when (selection) {
                SelectionState.Licensed -> "Lisanslı API (yalnızca bu kullanılır)"
                is SelectionState.LicensedFailing -> "Lisanslı API hata veriyor – kararınız bekleniyor"
                SelectionState.PublicByUserChoice -> "Herkese açık site – kişisel kullanım (sizin onayınızla, geçici)"
                SelectionState.Public -> "Herkese açık site – kişisel kullanım (Mynet Finans, ≥15 dk gecikmeli)"
            }
            Text(mode, modifier = Modifier.testTag("data_mode"))
            Text("Site modu yalnızca bu cihazda kişisel kullanım içindir: veri başka sunucuya gönderilmez, paylaşılmaz; bu modla uygulama mağazada yayınlanmaz. Sitelerin seçimi ve elenme gerekçeleri README'dedir.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(url, { url = it }, label = { Text("Lisanslı API adresi (https://…)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("api_url"))
            OutlinedTextField(key, { key = it }, label = { Text(if (hasKey) "API anahtarı (kayıtlı – değiştirmek için yazın)" else "API anahtarı") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag("api_key"))
            Text("Anahtar Android Keystore ile şifrelenerek saklanır, loglara yazılmaz.", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveLicensed(url, key.ifBlank { null }); key = "" }, modifier = Modifier.testTag("save_api")) { Text("Kaydet") }
                OutlinedButton(onClick = { vm.testLicensed() }, modifier = Modifier.testTag("test_api")) { Text("Bağlantıyı test et") }
                OutlinedButton(onClick = { vm.clearLicensed() }) { Text("Kaldır") }
            }
            if (sourceEvents.isNotEmpty()) {
                Text("Kaynak olayları", style = MaterialTheme.typography.titleSmall)
                sourceEvents.take(8).forEach { Text("${Fmt.dateTime(it.createdAt)} · ${it.text}", style = MaterialTheme.typography.labelSmall) }
            }
        }

        // ------------------------------------------------ costs
        var comm by remember(s.costs) { mutableStateOf(Fmt.number(s.costs.commissionRate * 100, 4)) }
        var bsmv by remember(s.costs) { mutableStateOf(Fmt.number(s.costs.bsmvRate * 100, 2)) }
        var fee by remember(s.costs) { mutableStateOf(Fmt.number(s.costs.exchangeFeeRate * 100, 4)) }
        var minC by remember(s.costs) { mutableStateOf(Fmt.number(s.costs.minCommissionTl, 2)) }
        var slip by remember(s.costs) { mutableStateOf(s.costs.slippageTicks.toString()) }
        SectionCard(title = "Masraflar (her iki yön)", modifier = Modifier.testTag("costs")) {
            NumberField("Aracı kurum komisyonu", comm, { comm = it }, Modifier.fillMaxWidth(), suffix = "%", tag = "commission")
            NumberField("BSMV (komisyon üzerinden)", bsmv, { bsmv = it }, Modifier.fillMaxWidth(), suffix = "%")
            NumberField("Borsa payı (işlem hacmi üzerinden)", fee, { fee = it }, Modifier.fillMaxWidth(), suffix = "%")
            NumberField("Asgari komisyon", minC, { minC = it }, Modifier.fillMaxWidth(), suffix = "₺")
            NumberField("Kayma (fiyat adımı)", slip, { slip = it }, Modifier.fillMaxWidth())
            Text("Varsayılanlar: komisyon %0,15 (kurumunuza göre değiştirin), BSMV %5, borsa payı %0,0025 (0,25 baz puan, Borsa İstanbul tarifesi). Tüm getiriler bu masraflar düşülerek NET hesaplanır.", style = MaterialTheme.typography.labelSmall)
            Button(onClick = {
                vm.updateSettings { st -> st.copy(costs = st.costs.copy(
                    commissionRate = (parseNumber(comm) ?: st.costs.commissionRate * 100) / 100,
                    bsmvRate = (parseNumber(bsmv) ?: st.costs.bsmvRate * 100) / 100,
                    exchangeFeeRate = (parseNumber(fee) ?: st.costs.exchangeFeeRate * 100) / 100,
                    minCommissionTl = parseNumber(minC) ?: st.costs.minCommissionTl,
                    slippageTicks = slip.toIntOrNull()?.coerceIn(0, 20) ?: st.costs.slippageTicks,
                )) }
            }, modifier = Modifier.testTag("save_costs")) { Text("Masrafları kaydet") }
        }

        // ------------------------------------------------ exchange rules
        var limitPct by remember(s.rules) { mutableStateOf(Fmt.number(s.rules.priceLimit.pct, 1)) }
        var openT by remember(s.rules) { mutableStateOf(s.rules.calendar.session.openingStart) }
        var contT by remember(s.rules) { mutableStateOf(s.rules.calendar.session.continuousStart) }
        var endT by remember(s.rules) { mutableStateOf(s.rules.calendar.session.continuousEnd) }
        var closeT by remember(s.rules) { mutableStateOf(s.rules.calendar.session.closingEnd) }
        var holidays by remember(s.rules) { mutableStateOf(s.rules.calendar.holidays.sorted().joinToString(", ")) }
        var halves by remember(s.rules) { mutableStateOf(s.rules.calendar.halfDays.joinToString(", ") { it.date }) }
        SectionCard(title = "Borsa kuralları", modifier = Modifier.testTag("rules")) {
            NumberField("Günlük fiyat marjı (±)", limitPct, { limitPct = it }, Modifier.fillMaxWidth(), suffix = "%")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(openT, { openT = it }, label = { Text("Açılış") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(contT, { contT = it }, label = { Text("Sürekli") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(endT, { endT = it }, label = { Text("Sürekli bitiş") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(closeT, { closeT = it }, label = { Text("Kapanış bitiş") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(holidays, { holidays = it }, label = { Text("Tam gün tatiller (yyyy-aa-gg, virgülle)") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(halves, { halves = it }, label = { Text("Yarım günler") }, modifier = Modifier.fillMaxWidth())
            Text("Fiyat adımları: " + s.rules.ticks.bands.joinToString(" · ") { b -> "${Fmt.price(b.from)}+ → ${Fmt.number(b.tick, 2)}" }, style = MaterialTheme.typography.labelSmall)
            Text("T+2 takas · açığa satış kapalı (yalnızca alış) · 2027 tatilleri tahminidir (Borsa İstanbul ${Holidays.VERIFIED_THROUGH_YEAR} sonrasını henüz yayınlamadı).", style = MaterialTheme.typography.labelSmall)
            Text(BistRules.DEFAULT_SOURCE_NOTE, style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    vm.updateSettings { st ->
                        val days = holidays.split(',', ' ', '\n').map { it.trim() }.filter { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) }.toSet()
                        val half = halves.split(',', ' ', '\n').map { it.trim() }.filter { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) }.map { HalfDay(it) }
                        fun t(x: String, d: String) = if (x.matches(Regex("""\d{2}:\d{2}"""))) x else d
                        val ses = st.rules.calendar.session
                        st.copy(rules = st.rules.copy(
                            priceLimit = st.rules.priceLimit.copy(pct = parseNumber(limitPct)?.coerceIn(1.0, 50.0) ?: st.rules.priceLimit.pct),
                            calendar = st.rules.calendar.copy(
                                session = ses.copy(openingStart = t(openT, ses.openingStart), continuousStart = t(contT, ses.continuousStart), continuousEnd = t(endT, ses.continuousEnd), closingEnd = t(closeT, ses.closingEnd)),
                                holidays = days, halfDays = half,
                            ),
                        ))
                    }
                }, modifier = Modifier.testTag("save_rules")) { Text("Kuralları kaydet") }
                OutlinedButton(onClick = { vm.updateSettings { it.copy(rules = BistRules.DEFAULT) } }) { Text("Varsayılan") }
            }
        }

        // ------------------------------------------------ watchlist
        var wl by remember(s.watchlist) { mutableStateOf(s.watchlist.joinToString(", ")) }
        SectionCard(title = "İzleme listesi") {
            OutlinedTextField(wl, { wl = it }, label = { Text("Semboller (virgülle)") }, modifier = Modifier.fillMaxWidth().testTag("watchlist_field"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val list = wl.split(',', ' ', '\n').map { it.trim().uppercase() }.filter { it.matches(Regex("[A-Z0-9]{3,6}")) }.distinct()
                    if (list.isNotEmpty()) vm.updateSettings { it.copy(watchlist = list) }
                }, modifier = Modifier.testTag("save_watchlist")) { Text("Kaydet") }
                OutlinedButton(onClick = { vm.updateSettings { it.copy(watchlist = Watchlists.DEFAULT) } }) { Text("BIST30 + XU100") }
            }
            Text("Varsayılan liste BIST30 (dönemsel olarak değişir, düzenleyebilirsiniz) ve XU100 endeksidir.", style = MaterialTheme.typography.labelSmall)
        }

        // ------------------------------------------------ notifications
        SectionCard(title = "Bildirimler", modifier = Modifier.testTag("notifications")) {
            ChipRow(NotifyMode.entries.map { it.name to it.title }, s.notifyMode.name, { m -> vm.updateSettings { it.copy(notifyMode = NotifyMode.valueOf(m)) } }, tagPrefix = "notify_")
            val now = System.currentTimeMillis()
            LabelValue("Susturma", when {
                s.mutedUntil == Long.MAX_VALUE -> "süresiz"
                s.mutedUntil > now -> Fmt.dateTime(s.mutedUntil) + "'e kadar"
                else -> "yok"
            })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.updateSettings { it.copy(mutedUntil = System.currentTimeMillis() + 3_600_000L) } }, modifier = Modifier.testTag("mute_1h")) { Text("1 sa") }
                OutlinedButton(onClick = { vm.updateSettings { it.copy(mutedUntil = System.currentTimeMillis() + 8 * 3_600_000L) } }) { Text("8 sa") }
                OutlinedButton(onClick = { vm.updateSettings { it.copy(mutedUntil = Long.MAX_VALUE) } }) { Text("Süresiz") }
                OutlinedButton(onClick = { vm.updateSettings { it.copy(mutedUntil = 0) } }) { Text("Aç") }
            }
            Text("Bildirimler: AL/SAT sinyali, emir gerçekleşmesi, günlük hedef, günlük zarar limiti, veri kaynağı değişti/erişilemiyor. Hiçbir bildirim kâr vaat etmez.", style = MaterialTheme.typography.labelSmall)
        }

        // ------------------------------------------------ battery
        SectionCard(title = "Pil optimizasyonu") {
            Text("Arka plan kontrollerinin gecikmemesi için bu uygulamayı pil optimizasyonundan muaf tutabilirsiniz. Açılan ekranda \"BIST AI Trader\" → \"Optimize etme\" seçin.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }, modifier = Modifier.testTag("battery")) { Text("Pil ayarlarını aç") }
        }
        Disclaimer()
    }
}

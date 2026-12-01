package com.bistaitrader.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bistaitrader.app.ui.AppViewModel
import com.bistaitrader.app.ui.components.Disclaimer
import com.bistaitrader.app.ui.components.changeColor
import com.bistaitrader.app.ui.theme.NumberStyle
import com.bistaitrader.core.format.Fmt

@Composable
fun MarketScreen(vm: AppViewModel, onOpen: (String) -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val quotes by vm.quotes.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    LaunchedEffect(settings.watchlist) { if (quotes.isEmpty()) vm.refreshWatchlist() }
    val phase = settings.rules.calendar.phase(System.currentTimeMillis())

    Column(Modifier.fillMaxSize().testTag("screen_market")) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("İzleme listesi", style = MaterialTheme.typography.titleLarge)
                Text("Seans: ${phase.title}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = { vm.refreshWatchlist() }, enabled = !busy, modifier = Modifier.testTag("refresh")) { Text("Yenile") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f).testTag("watchlist")) {
            items(settings.watchlist, key = { it }) { sym ->
                val row = quotes[sym]
                val q = row?.quote
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(sym) }.padding(horizontal = 16.dp, vertical = 12.dp).testTag("row_$sym"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(sym, fontWeight = FontWeight.SemiBold)
                        row?.error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(q?.let { Fmt.price(it.price) + if (sym.startsWith("XU")) "" else " ₺" } ?: "—", style = NumberStyle)
                        Text(q?.changePct?.let { Fmt.percent(it) } ?: "", style = NumberStyle.copy(fontSize = MaterialTheme.typography.labelMedium.fontSize), color = changeColor(q?.changePct))
                    }
                }
                HorizontalDivider()
            }
            item { Disclaimer() }
        }
    }
}

package com.bistaitrader.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.bistaitrader.app.ui.theme.NumberStyle
import com.bistaitrader.app.ui.theme.TradingTheme
import com.bistaitrader.core.format.Fmt
import com.bistaitrader.core.model.SourceStatus

@Composable
fun changeColor(value: Double?): Color = when {
    value == null -> MaterialTheme.colorScheme.onSurfaceVariant
    value > 0 -> TradingTheme.colors.up
    value < 0 -> TradingTheme.colors.down
    else -> TradingTheme.colors.neutral
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun LabelValue(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Color.Unspecified) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = NumberStyle.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), color = valueColor)
    }
}

@Composable
fun Dot(color: Color) { Spacer(Modifier.size(8.dp).background(color, CircleShape)) }

/** Always visible: which source, which mode, how delayed, when the last bar closed. */
@Composable
fun SourceBanner(status: SourceStatus?, modifier: Modifier = Modifier) {
    val c = TradingTheme.colors
    Column(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 6.dp).testTag("source_banner"),
    ) {
        if (status == null) {
            Text("Veri kaynağı: henüz bağlanılmadı", style = MaterialTheme.typography.labelMedium)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (status.isRealtime) c.up else c.warning)
            Spacer(Modifier.width(6.dp))
            Text("${status.sourceName} · ${status.mode}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
        Text(
            "${status.delayLabel} · son veri: ${status.lastDataTime?.let { Fmt.dateTime(it) } ?: "—"}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        status.warning?.let { Text("⚠ $it", style = MaterialTheme.typography.labelSmall, color = c.warning) }
    }
}

@Composable
fun ChipRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier, tagPrefix: String = "chip_") {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (key, label) ->
            FilterChip(selected = key == selected, onClick = { onSelect(key) }, label = { Text(label) }, modifier = Modifier.testTag(tagPrefix + key))
        }
    }
}

/** Accepts both "1,5" and "1.5". */
fun parseNumber(s: String): Double? = s.trim().replace(" ", "").let { t ->
    if (t.count { it == ',' } == 1 && t.contains('.')) t.replace(".", "").replace(',', '.').toDoubleOrNull()
    else t.replace(',', '.').toDoubleOrNull()
}

@Composable
fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, tag: String? = null, suffix: String? = null) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        suffix = suffix?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.then(if (tag != null) Modifier.testTag(tag) else Modifier),
    )
}

@Composable
fun Disclaimer(modifier: Modifier = Modifier) {
    Text(
        "Sanal portföy – gerçek para ile işlem yapılmaz. Günlük %1 bir ölçüm hedefidir, kâr vaadi değildir. " +
            "Geçmiş başarı gelecekteki sonucu garanti etmez. Yatırım tavsiyesi değildir.",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

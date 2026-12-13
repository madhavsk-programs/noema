package app.noema.family.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noema.family.R
import app.noema.family.ui.Muted
import app.noema.family.ui.OrangeText
import app.noema.family.ui.Paper
import org.json.JSONObject

/** "Next nap likely 1:40–2:10 pm" with the reasons behind it. */
@Composable
fun NextNapCard(insights: JSONObject) {
    val nap = insights.optJSONObject("next_nap") ?: return
    val from = localTime(nap.optString("from"))
    val to = localTime(nap.optString("to"))
    val basis = nap.optJSONArray("basis")?.let { a -> List(a.length()) { a.getString(it) } }?.joinToString(" · ") ?: ""
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Bedtime, contentDescription = null, tint = OrangeText)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(if (nap.optString("kind") == "bedtime") R.string.next_bedtime else R.string.next_nap, from, to), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (basis.isNotBlank()) Text(basis, color = Muted)
            }
        }
    }
}

/**
 * Crying today, hour by hour, against this baby's usual (bars = usual, top line = still normal,
 * dots = today; a dot above the line means unusual). Read as a sentence by TalkBack.
 */
@Composable
fun TodayVsUsualCard(insights: JSONObject) {
    val series = insights.optJSONArray("crying_by_hour") ?: return
    if (!insights.optBoolean("baseline_ready")) {
        Text(stringResource(R.string.learning_normal, insights.optInt("days_of_history")), color = Muted,
            modifier = Modifier.padding(vertical = 8.dp))
        return
    }
    val hours = (6..22).mapNotNull { h -> (0 until series.length()).map { series.getJSONObject(it) }.firstOrNull { it.optInt("hour") == h } }
    val unusual = hours.filter { !it.isNull("today") && !it.isNull("usual_high") && it.optDouble("today") > it.optDouble("usual_high") }
    val summary = if (unusual.isEmpty()) stringResource(R.string.chart_all_usual)
    else stringResource(R.string.chart_unusual_at, unusual.joinToString { hourLabel(it.optInt("hour")) })
    val usualColor = Color(0xFFE9D8C4)
    val lineColor = Color(0xFF8C7B6B)
    val todayColor = OrangeText
    val alarm = app.noema.family.ui.Danger
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.today_vs_usual), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = summary }) {
                val maxV = hours.maxOf { maxOf(it.optDouble("usual_high", 0.0).takeIf { v -> !v.isNaN() } ?: 0.0,
                    it.optDouble("today", 0.0).takeIf { v -> !v.isNaN() } ?: 0.0) }.coerceAtLeast(2.0)
                val slot = size.width / hours.size
                fun y(v: Double) = size.height - (v / maxV * size.height).toFloat()
                hours.forEachIndexed { i, h ->
                    val x = i * slot
                    if (!h.isNull("usual")) drawRoundRect(usualColor, Offset(x + slot * 0.15f, y(h.optDouble("usual"))),
                        Size(slot * 0.7f, size.height - y(h.optDouble("usual"))), CornerRadius(6f))
                    if (!h.isNull("usual_high")) drawLine(lineColor, Offset(x + slot * 0.1f, y(h.optDouble("usual_high"))),
                        Offset(x + slot * 0.9f, y(h.optDouble("usual_high"))), strokeWidth = 3f)
                    if (!h.isNull("today")) {
                        val over = !h.isNull("usual_high") && h.optDouble("today") > h.optDouble("usual_high")
                        drawCircle(if (over) alarm else todayColor, 9f, Offset(x + slot / 2, y(h.optDouble("today"))))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(6, 10, 14, 18, 22).forEach { Text(hourLabel(it), color = Muted, style = MaterialTheme.typography.bodySmall) }
            }
            Text(summary, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.chart_legend), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun hourLabel(h: Int) = when {
    h == 0 -> "12 am"
    h < 12 -> "$h am"
    h == 12 -> "12 pm"
    else -> "${h - 12} pm"
}

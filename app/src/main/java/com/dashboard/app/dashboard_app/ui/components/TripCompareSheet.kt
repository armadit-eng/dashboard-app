package com.dashboard.app.dashboard_app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.ui.theme.LocalCockpitColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class CompareDirection { LOWER_BETTER, HIGHER_BETTER, NEUTRAL }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripCompareSheet(
    tripA: TripRecord,
    tripB: TripRecord,
    onSwapTrips: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalCockpitColors.current
    val fmt = SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault())
    val durAMin = ((tripA.endTimeMs - tripA.startTimeMs).coerceAtLeast(0L) / 60_000.0)
    val durBMin = ((tripB.endTimeMs - tripB.startTimeMs).coerceAtLeast(0L) / 60_000.0)
    val costARp = ((tripA.energyWh / 1000.0) * 1445.0)
    val costBRp = ((tripB.energyWh / 1000.0) * 1445.0)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surfaceCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.CompareArrows, contentDescription = null, tint = c.accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(8.dp))
                Text("Bandingkan 2 Trip", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = onSwapTrips,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("trip_compare_swap_button")
                ) {
                    Text("Tukar A↔B", fontSize = 12.sp)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup perbandingan trip")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompareHeaderCard(
                    badge = "TRIP A",
                    badgeColor = c.accent,
                    trip = tripA,
                    subtitle = fmt.format(Date(tripA.endTimeMs)),
                    modifier = Modifier.weight(1f)
                )
                CompareHeaderCard(
                    badge = "TRIP B",
                    badgeColor = c.accentSecondary,
                    trip = tripB,
                    subtitle = fmt.format(Date(tripB.endTimeMs)),
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(color = c.borderSubtle)

            CompareMetricRow(
                label = "Efisiensi",
                valA = tripA.whPerKm,
                valB = tripB.whPerKm,
                fmtVal = { "${String.format(Locale.US, "%.1f", it)} Wh/km" },
                direction = CompareDirection.LOWER_BETTER
            )
            CompareMetricRow(
                label = "Jarak Tempuh",
                valA = tripA.distanceKm,
                valB = tripB.distanceKm,
                fmtVal = { "${String.format(Locale.US, "%.2f", it)} km" },
                direction = CompareDirection.NEUTRAL
            )
            CompareMetricRow(
                label = "Durasi",
                valA = durAMin,
                valB = durBMin,
                fmtVal = { "${it.roundToInt()} mnt" },
                direction = CompareDirection.LOWER_BETTER
            )
            CompareMetricRow(
                label = "Kecepatan Rata²",
                valA = tripA.avgSpeedKmh,
                valB = tripB.avgSpeedKmh,
                fmtVal = { "${it.roundToInt()} km/j" },
                direction = CompareDirection.HIGHER_BETTER
            )
            CompareMetricRow(
                label = "Top Speed",
                valA = tripA.maxSpeedKmh,
                valB = tripB.maxSpeedKmh,
                fmtVal = { "${it.roundToInt()} km/j" },
                direction = CompareDirection.NEUTRAL
            )
            CompareMetricRow(
                label = "Energi Terpakai",
                valA = tripA.energyWh,
                valB = tripB.energyWh,
                fmtVal = { "${it.roundToInt()} Wh" },
                direction = CompareDirection.LOWER_BETTER
            )
            CompareMetricRow(
                label = "Energi Regen",
                valA = tripA.regenWh,
                valB = tripB.regenWh,
                fmtVal = { "+${it.roundToInt()} Wh" },
                direction = CompareDirection.HIGHER_BETTER
            )
            CompareMetricRow(
                label = "Daya Puncak",
                valA = tripA.maxPowerW,
                valB = tripB.maxPowerW,
                fmtVal = { "${it.roundToInt()} W" },
                direction = CompareDirection.NEUTRAL
            )
            CompareMetricRow(
                label = "Suhu Baterai Maks",
                valA = tripA.maxTbatC ?: 0.0,
                valB = tripB.maxTbatC ?: 0.0,
                fmtVal = { if (it <= 0.1) "—" else "${it.roundToInt()} °C" },
                direction = CompareDirection.LOWER_BETTER,
                allowHighlight = (tripA.maxTbatC ?: 0.0) > 0.1 && (tripB.maxTbatC ?: 0.0) > 0.1
            )
            CompareMetricRow(
                label = "Estimasi Biaya",
                valA = costARp,
                valB = costBRp,
                fmtVal = { "Rp ${it.roundToInt()}" },
                direction = CompareDirection.LOWER_BETTER
            )

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun CompareHeaderCard(
    badge: String,
    badgeColor: Color,
    trip: TripRecord,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    val c = LocalCockpitColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = c.surfaceElevated,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.18f)) {
                Text(
                    text = badge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            Text(
                "${trip.startArea.ifBlank { "Mulai" }} → ${trip.endArea.ifBlank { "Selesai" }}",
                fontWeight = FontWeight.Bold,
                fontSize = 12.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(subtitle, fontSize = 11.sp, color = c.textMuted)
        }
    }
}

@Composable
private fun CompareMetricRow(
    label: String,
    valA: Double,
    valB: Double,
    fmtVal: (Double) -> String,
    direction: CompareDirection,
    allowHighlight: Boolean = true
) {
    val c = LocalCockpitColors.current
    val diff = valB - valA
    val pct = if (abs(valA) > 0.01) ((diff / abs(valA)) * 100.0) else 0.0
    val deltaStr = if (abs(valA) < 0.01 && abs(valB) < 0.01) "—"
    else {
        val sign = if (pct > 0.5) "+" else ""
        "$sign${pct.roundToInt()}%"
    }
    val aWins = allowHighlight && when (direction) {
        CompareDirection.LOWER_BETTER -> valA + 0.05 < valB
        CompareDirection.HIGHER_BETTER -> valA > valB + 0.05
        CompareDirection.NEUTRAL -> false
    }
    val bWins = allowHighlight && when (direction) {
        CompareDirection.LOWER_BETTER -> valB + 0.05 < valA
        CompareDirection.HIGHER_BETTER -> valB > valA + 0.05
        CompareDirection.NEUTRAL -> false
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceElevated
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, fontSize = 12.sp, color = c.textMuted, modifier = Modifier.weight(1.25f))
            Text(
                fmtVal(valA),
                fontSize = 12.5.sp,
                fontWeight = if (aWins) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (aWins) c.accent else Color.Unspecified,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
            Text(
                fmtVal(valB),
                fontSize = 12.5.sp,
                fontWeight = if (bWins) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (bWins) c.accent else Color.Unspecified,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
            Text(
                deltaStr,
                fontSize = 11.sp,
                color = if (bWins) c.accent else if (aWins) c.warning else c.textMuted,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                modifier = Modifier.width(44.dp)
            )
        }
    }
}

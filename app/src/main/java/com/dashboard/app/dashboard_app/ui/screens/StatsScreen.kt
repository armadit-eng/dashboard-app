package com.dashboard.app.dashboard_app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.EvStation
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashboard.app.dashboard_app.engine.RoutePhysics
import com.dashboard.app.dashboard_app.engine.TelemetryEngine
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.ui.components.ChartSeries
import com.dashboard.app.dashboard_app.ui.components.CockpitCard
import com.dashboard.app.dashboard_app.ui.components.MultiSeriesChart
import com.dashboard.app.dashboard_app.ui.components.TripCompareSheet
import com.dashboard.app.dashboard_app.ui.components.TripReplayCard
import com.dashboard.app.dashboard_app.ui.theme.LocalCockpitColors
import com.dashboard.app.dashboard_app.viewmodel.DashboardUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    state: DashboardUiState,
    onApplyCalFactor: (Double) -> Unit,
    onTogglePhysAutoCal: (Boolean) -> Unit,
    onDeleteTrip: (String) -> Unit,
    onShareText: (text: String, subject: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalCockpitColors.current
    val trips = state.tripHistory
    val totalKm = trips.sumOf { it.distanceKm } + state.liveTrip.distanceKm
    val totalWh = trips.sumOf { it.energyWh } + state.liveTrip.energyWh
    val savings = TelemetryEngine.computeFuelSavings(totalKm, totalWh)
    val goal = state.settings.weeklyGoalKm.coerceAtLeast(10.0)
    val dateFmt = remember { SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault()) }

    var selectedTrip by remember { mutableStateOf<TripRecord?>(null) }
    var compareMode by remember { mutableStateOf(false) }
    var compareSelectionIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var showCompareSheet by remember { mutableStateOf(false) }

    val comparePair = remember(compareSelectionIds, trips) {
        if (compareSelectionIds.size == 2) {
            val a = trips.firstOrNull { it.id == compareSelectionIds[0] }
            val b = trips.firstOrNull { it.id == compareSelectionIds[1] }
            if (a != null && b != null) a to b else null
        } else null
    }

    if (showCompareSheet && comparePair != null) {
        TripCompareSheet(
            tripA = comparePair.first,
            tripB = comparePair.second,
            onSwapTrips = {
                compareSelectionIds = compareSelectionIds.reversed()
            },
            onDismiss = { showCompareSheet = false }
        )
    }

    selectedTrip?.let { t ->
        ModalBottomSheet(
            onDismissRequest = { selectedTrip = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    "${t.startArea.ifEmpty { "Mulai" }} → ${t.endArea.ifEmpty { "Selesai" }}",
                    style = MaterialTheme.typography.headlineSmall
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Jarak ${String.format(Locale.US, "%.2f", t.distanceKm)} km • ${t.energyWh.roundToInt()} Wh • ${String.format(Locale.US, "%.1f", t.whPerKm)} Wh/km",
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "Kecepatan maks ${t.maxSpeedKmh.roundToInt()} km/h • Rata-rata ${t.avgSpeedKmh.roundToInt()} km/h • Regen +${t.regenWh.roundToInt()} Wh",
                    fontSize = 12.5.sp,
                    color = c.textMuted
                )
                if (t.pathPoints.size >= 2 || t.samples.size >= 2) {
                    Spacer(Modifier.height(12.dp))
                    TripReplayCard(trip = t)
                }
                if (t.samples.size >= 2) {
                    Spacer(Modifier.height(12.dp))
                    MultiSeriesChart(
                        series = listOf(
                            ChartSeries("Speed", t.samples.map { it.speedKmh }, c.accent),
                            ChartSeries("Power/100", t.samples.map { it.powerW / 100.0 }, c.warning)
                        ),
                        gridColor = c.borderSubtle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = t.pathPoints.isNotEmpty(),
                        onClick = {
                            onShareText(RoutePhysics.exportTripGpx(t), "Trip GPX ${t.id}")
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("export_trip_gpx_button")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Ekspor GPX")
                    }
                    OutlinedButton(
                        onClick = {
                            onDeleteTrip(t.id)
                            selectedTrip = null
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("delete_trip_button")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = c.danger)
                        Spacer(Modifier.width(4.dp))
                        Text("Hapus", color = c.danger)
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Statistik & Penghematan",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                if (trips.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (trips.size >= 2) {
                            OutlinedButton(
                                onClick = {
                                    compareMode = !compareMode
                                    compareSelectionIds = emptyList()
                                    showCompareSheet = false
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("toggle_trip_compare_button")
                            ) {
                                Icon(Icons.Rounded.CompareArrows, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (compareMode) "Batal" else "Bandingkan", fontSize = 12.sp)
                            }
                        }
                        FilledTonalButton(
                            onClick = {
                                onShareText(RoutePhysics.exportTripsCsv(trips), "Riwayat Trip EV (CSV)")
                            },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("export_trips_csv_button")
                        ) {
                            Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("CSV", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Lifetime KPIs
        item {
            CockpitCard {
                Text("RINGKASAN SEUMUR HIDUP", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    KpiCol("Total Jarak", "${String.format(Locale.US, "%.1f", totalKm)} km", c.accent, Modifier.weight(1f))
                    KpiCol("Hemat BBM", "Rp ${savings.netSavingsRp}", c.accentSecondary, Modifier.weight(1f))
                    KpiCol("CO₂ Tersimpan", "${String.format(Locale.US, "%.1f", savings.co2SavedKg)} kg", c.regen, Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    "Target Mingguan: ${String.format(Locale.US, "%.1f", totalKm)} / ${goal.roundToInt()} km",
                    fontSize = 12.sp,
                    color = c.textMuted
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (totalKm / goal).coerceIn(0.0, 1.0).toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    color = c.accent,
                    trackColor = c.surfaceElevated
                )
            }
        }

        // Rider Badges
        item {
            CockpitCard {
                Text("LENCANA PENGENDARA", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.badges.chunked(2).forEach { rowBadges ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowBadges.forEach { b ->
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(14.dp),
                                    color = c.surfaceElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (b.unlocked) c.accent else c.borderSubtle
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Rounded.EmojiEvents,
                                            contentDescription = b.title,
                                            tint = if (b.unlocked) c.accent else c.textMuted,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(b.title, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                b.description,
                                                fontSize = 10.5.sp,
                                                color = c.textMuted,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                            if (rowBadges.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // Daily Challenge & Personal Records & Efficiency Trend
        item {
            val ch = state.dailyChallenge
            val pr = state.personalRecords
            val trend = state.efficiencyTrend
            CockpitCard {
                Text("TANTANGAN HARIAN & REKOR PRIBADI", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (ch.completed) "${ch.title} (Selesai)" else ch.title,
                    fontWeight = FontWeight.SemiBold,
                    color = if (ch.completed) c.accent else Color.Unspecified
                )
                Text(ch.description, fontSize = 12.sp, color = c.textMuted)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { ch.progress.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    color = if (ch.completed) c.accent else c.accentSecondary,
                    trackColor = c.surfaceElevated
                )
                if (trips.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        KpiCol("Rekor Jarak", "${String.format(Locale.US, "%.1f", pr.longestTripKm)} km", c.accent, Modifier.weight(1f))
                        KpiCol("Top Speed", "${pr.topSpeedKmh.roundToInt()} km/h", c.warning, Modifier.weight(1f))
                        KpiCol("Best Wh/km", pr.bestWhPerKm?.let { String.format(Locale.US, "%.1f", it) } ?: "—", c.regen, Modifier.weight(1f))
                    }
                }
                if (trend != null) {
                    Spacer(Modifier.height(10.dp))
                    val improved = trend.deltaPct <= 0.0
                    val arrow = if (improved) "Lebih hemat" else "Lebih boros"
                    Text(
                        text = "Tren Efisiensi: ${String.format(Locale.US, "%.1f", trend.recentAvgWhKm)} Wh/km ($arrow ${String.format(Locale.US, "%.1f", kotlin.math.abs(trend.deltaPct))}% vs 3 trip sebelumnya)",
                        fontSize = 12.sp,
                        color = if (improved) c.accent else c.warning
                    )
                }
            }
        }

        // Charging Analytics Summary
        item {
            val chg = state.chargingSummary
            CockpitCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.EvStation, contentDescription = null, tint = c.regen, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ANALISIS PENGISIAN DAYA", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                }
                Spacer(Modifier.height(10.dp))
                if (chg.sessionCount == 0) {
                    Text(
                        "Belum ada sesi charging tercatat. Sesi pengisian stasioner otomatis terekam saat charger terpasang.",
                        fontSize = 12.5.sp,
                        color = c.textMuted
                    )
                } else {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        KpiCol("Total Masuk", "${String.format(Locale.US, "%.2f", chg.totalEnergyKwh)} kWh", c.regen, Modifier.weight(1f))
                        KpiCol("Estimasi Biaya", "Rp ${chg.estimatedCostRp}", c.accentSecondary, Modifier.weight(1f))
                        KpiCol("Rata² Charger", "${chg.avgPowerW.roundToInt()} W", c.accent, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${chg.sessionCount} sesi • Total durasi ${chg.totalDurationMin} menit",
                        fontSize = 11.5.sp,
                        color = c.textMuted
                    )
                    if (state.chargingLogs.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        state.chargingLogs.take(3).forEach { log ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "${log.startSocPct.roundToInt()}% → ${log.endSocPct.roundToInt()}% (${log.locationLabel.ifBlank { "Charging" }})",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "+${log.energyAddedWh.roundToInt()} Wh • ${log.durationMin}m",
                                    fontSize = 12.sp,
                                    color = c.regen,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Calibration suggestions & Auto-Cal toggle
        item {
            CockpitCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("KALIBRASI RUTE OTOMATIS", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                        Text("Auto-Cal Fisika saat tiba di tujuan (${String.format(Locale.US, "%.2f", state.settings.routeCalFactor)}x)", fontSize = 12.sp)
                    }
                    Switch(
                        checked = state.settings.physAutoCal,
                        onCheckedChange = onTogglePhysAutoCal,
                        modifier = Modifier.testTag("phys_autocal_switch")
                    )
                }
                if (state.calibLogs.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    state.calibLogs.take(3).forEach { cal ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, tint = c.accentSecondary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${String.format(Locale.US, "%.1f", cal.distanceKm)} km: Prediksi ${cal.predictedWh.roundToInt()} Wh vs Aktual ${cal.actualWh.roundToInt()} Wh",
                                    fontSize = 12.5.sp
                                )
                                Text(
                                    "Saran faktor kalibrasi: ${String.format(Locale.US, "%.3f", cal.suggestedFactor)}",
                                    fontSize = 11.5.sp,
                                    color = c.textMuted
                                )
                            }
                            TextButton(
                                onClick = { onApplyCalFactor(cal.suggestedFactor) },
                                modifier = Modifier.testTag("apply_calib_${cal.id}")
                            ) {
                                Text("Terapkan")
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "RIWAYAT PERJALANAN",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.textMuted,
                    modifier = Modifier.weight(1f)
                )
                if (compareMode) {
                    Text(
                        "Pilih 2 trip (${compareSelectionIds.size}/2)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.accent
                    )
                }
            }
        }

        if (compareMode && compareSelectionIds.size == 2) {
            item {
                Button(
                    onClick = { showCompareSheet = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_trip_compare_sheet_button")
                ) {
                    Icon(Icons.Rounded.CompareArrows, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Bandingkan 2 Trip Terpilih")
                }
            }
        }

        if (trips.isEmpty()) {
            item {
                CockpitCard {
                    Text(
                        "Belum ada trip tersimpan. Tekan \"Simpan Trip\" di Kokpit setelah berkendara.",
                        color = c.textMuted
                    )
                }
            }
        } else {
            items(trips, key = { it.id }) { t ->
                val selIdx = compareSelectionIds.indexOf(t.id)
                val isSelectedForCompare = selIdx >= 0
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable {
                            if (compareMode) {
                                compareSelectionIds = when {
                                    isSelectedForCompare -> compareSelectionIds.filterNot { it == t.id }
                                    compareSelectionIds.size < 2 -> compareSelectionIds + t.id
                                    else -> listOf(compareSelectionIds[1], t.id)
                                }
                            } else {
                                selectedTrip = t
                            }
                        }
                        .testTag("trip_item_${t.id}"),
                    shape = RoundedCornerShape(18.dp),
                    color = if (isSelectedForCompare) c.accent.copy(alpha = 0.12f) else c.surfaceCard,
                    border = BorderStroke(
                        width = if (isSelectedForCompare) 1.5.dp else 1.dp,
                        color = if (isSelectedForCompare) c.accent else c.borderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isSelectedForCompare) {
                            Surface(
                                shape = CircleShape,
                                color = if (selIdx == 0) c.accent else c.accentSecondary,
                                modifier = Modifier.size(26.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = if (selIdx == 0) "A" else "B",
                                        color = Color.Black,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            Icon(Icons.Rounded.Route, contentDescription = null, tint = c.accent)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${t.startArea.ifEmpty { "Mulai" }} → ${t.endArea.ifEmpty { "Selesai" }}",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${dateFmt.format(Date(t.endTimeMs))} • ${String.format(Locale.US, "%.2f", t.distanceKm)} km • ${t.energyWh.roundToInt()} Wh",
                                fontSize = 12.sp,
                                color = c.textMuted
                            )
                        }
                        if (t.ridingScore != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = c.accent.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    "Skor ${t.ridingScore}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.accent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KpiCol(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    val c = LocalCockpitColors.current
    Column(modifier = modifier) {
        Text(label, fontSize = 11.5.sp, color = c.textMuted)
        Spacer(Modifier.height(2.dp))
        Text(value, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = color)
    }
}

package com.dashboard.app.dashboard_app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashboard.app.dashboard_app.engine.TelemetryEngine
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.ui.theme.LocalCockpitColors
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TripReplayCard(
    trip: TripRecord,
    modifier: Modifier = Modifier
) {
    val c = LocalCockpitColors.current
    val analysis = remember(trip.id, trip.samples.size, trip.pathPoints.size) {
        TelemetryEngine.buildTripReplayAnalysis(trip)
    }
    var scrubFrac by remember(trip.id) { mutableFloatStateOf(0f) }
    val samples = trip.samples
    val activeIdx = if (samples.isNotEmpty()) {
        (scrubFrac * samples.lastIndex).roundToInt().coerceIn(0, samples.lastIndex)
    } else -1
    val activeSample = samples.getOrNull(activeIdx)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = c.surfaceElevated,
        border = BorderStroke(1.dp, c.borderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("PETA REPLAY & HEATMAP RUTE", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = c.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (analysis.elevGainM >= 1.0) {
                        Text("+${analysis.elevGainM.roundToInt()}m elev", fontSize = 11.sp, color = c.accentSecondary)
                    }
                    analysis.socDropPct?.let { drop ->
                        val sign = if (drop >= 0) "-" else "+"
                        Text("SOC $sign${String.format(Locale.US, "%.1f", kotlin.math.abs(drop))}%", fontSize = 11.sp, color = c.warning)
                    }
                }
            }

            if (analysis.segments.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0A111A))
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pad = 18.dp.toPx()
                        val w = (size.width - pad * 2f).coerceAtLeast(10f)
                        val h = (size.height - pad * 2f).coerceAtLeast(10f)
                        val side = minOf(w, h)
                        val offX = pad + (w - side) / 2f
                        val offY = pad + (h - side) / 2f

                        fun mapPt(nx: Float, ny: Float): Offset =
                            Offset(offX + nx * side, offY + ny * side)

                        // Grid reference lines
                        drawLine(
                            color = Color(0x16FFFFFF),
                            start = Offset(0f, size.height / 2f),
                            end = Offset(size.width, size.height / 2f),
                            strokeWidth = 1.dp.toPx()
                        )
                        drawLine(
                            color = Color(0x16FFFFFF),
                            start = Offset(size.width / 2f, 0f),
                            end = Offset(size.width / 2f, size.height),
                            strokeWidth = 1.dp.toPx()
                        )

                        analysis.segments.forEach { seg ->
                            val segColor = when {
                                seg.isRegen -> c.regen
                                seg.speedKmh >= 55.0 -> c.danger
                                seg.speedKmh >= 35.0 -> c.warning
                                else -> c.accent
                            }
                            drawLine(
                                color = segColor,
                                start = mapPt(seg.x0, seg.y0),
                                end = mapPt(seg.x1, seg.y1),
                                strokeWidth = 4.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        val first = analysis.segments.first()
                        val last = analysis.segments.last()
                        val startPx = mapPt(first.x0, first.y0)
                        val endPx = mapPt(last.x1, last.y1)
                        drawCircle(color = Color(0xFF22C55E), radius = 5.5.dp.toPx(), center = startPx)
                        drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = endPx, style = Stroke(width = 2.dp.toPx()))

                        if (activeIdx in analysis.samplePositions.indices) {
                            val (sx, sy) = analysis.samplePositions[activeIdx]
                            val cursorPx = mapPt(sx, sy)
                            drawCircle(color = Color.White.copy(alpha = 0.28f), radius = 12.dp.toPx(), center = cursorPx)
                            drawCircle(color = Color.White, radius = 6.dp.toPx(), center = cursorPx)
                            drawCircle(color = c.accent, radius = 3.5.dp.toPx(), center = cursorPx)
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    HeatmapLegendDot("Regen", c.regen)
                    HeatmapLegendDot("<35 km/h", c.accent)
                    HeatmapLegendDot("35–55", c.warning)
                    HeatmapLegendDot(">55 km/h", c.danger)
                }
            } else {
                Text(
                    "Track GPS belum tersedia untuk trip ini.",
                    fontSize = 12.sp,
                    color = c.textMuted
                )
            }

            if (activeSample != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "${activeSample.speedKmh.roundToInt()} km/h",
                        fontWeight = FontWeight.Bold,
                        color = c.accent,
                        fontSize = 13.sp
                    )
                    Text(
                        "${activeSample.powerW.roundToInt()} W",
                        fontWeight = FontWeight.SemiBold,
                        color = if (activeSample.powerW < -30) c.regen else c.warning,
                        fontSize = 13.sp
                    )
                    Text(
                        "SOC ${activeSample.socPct.roundToInt()}%",
                        fontSize = 12.sp,
                        color = c.textMuted
                    )
                    Text(
                        "${String.format(Locale.US, "%.1f", activeSample.voltageV)}V • ${activeSample.tempC.roundToInt()}°C",
                        fontSize = 12.sp,
                        color = c.textMuted
                    )
                }
                if (samples.size >= 2) {
                    Slider(
                        value = scrubFrac,
                        onValueChange = { scrubFrac = it },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("trip_replay_scrubber")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Daya Rata²: ${analysis.avgPowerW.roundToInt()} W",
                    fontSize = 11.5.sp,
                    color = c.textMuted
                )
                Text(
                    "Puncak: ${analysis.peakPowerW.roundToInt()} W",
                    fontSize = 11.5.sp,
                    color = c.textMuted
                )
            }
        }
    }
}

@Composable
private fun HeatmapLegendDot(label: String, color: Color) {
    val c = LocalCockpitColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 10.5.sp, color = c.textMuted)
    }
}

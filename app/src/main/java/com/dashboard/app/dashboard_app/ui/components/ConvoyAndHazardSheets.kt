package com.dashboard.app.dashboard_app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashboard.app.dashboard_app.engine.RoutePhysics
import com.dashboard.app.dashboard_app.model.AppSettings
import com.dashboard.app.dashboard_app.model.AvasPreset
import com.dashboard.app.dashboard_app.model.AvasSpeedMode
import com.dashboard.app.dashboard_app.model.ConvoyWireCodec
import com.dashboard.app.dashboard_app.model.GeoPointX
import com.dashboard.app.dashboard_app.model.KonvoiConnStatus
import com.dashboard.app.dashboard_app.model.KonvoiMember
import com.dashboard.app.dashboard_app.model.KonvoiUiState
import com.dashboard.app.dashboard_app.model.PlannedStop
import com.dashboard.app.dashboard_app.model.RoadHazard
import com.dashboard.app.dashboard_app.model.RoadHazardType
import com.dashboard.app.dashboard_app.ui.theme.LocalCockpitColors
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KonvoiBottomSheet(
    konvoi: KonvoiUiState,
    settings: AppSettings,
    riderLocation: GeoPointX?,
    onGenerateNewCode: () -> String,
    onUpdateRiderAndBroker: (riderName: String, brokerUrl: String, username: String, password: String) -> Unit,
    onJoinOrCreate: (code: String, riderName: String) -> Unit,
    onLeaveKonvoi: () -> Unit,
    onSetKumpulHere: () -> Boolean,
    onSendPing: () -> Boolean,
    onRouteToStop: (PlannedStop) -> Unit,
    onShareInvite: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalCockpitColors.current
    var riderDraft by remember(konvoi.riderName) { mutableStateOf(konvoi.riderName) }
    var codeDraft by remember(konvoi.code) { mutableStateOf(konvoi.code) }
    var showBrokerConfig by remember { mutableStateOf(false) }
    var brokerDraft by remember(settings.konvoiBrokerUrl) { mutableStateOf(settings.konvoiBrokerUrl) }
    var userDraft by remember(settings.konvoiBrokerUsername) { mutableStateOf(settings.konvoiBrokerUsername) }
    var passDraft by remember(settings.konvoiBrokerPassword) { mutableStateOf(settings.konvoiBrokerPassword) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val statusColor = when (konvoi.connStatus) {
        KonvoiConnStatus.CONNECTED -> Color(0xFF10B981)
        KonvoiConnStatus.CONNECTING, KonvoiConnStatus.RECONNECTING -> c.warning
        KonvoiConnStatus.ERROR -> c.danger
        KonvoiConnStatus.IDLE -> c.textMuted
    }
    val statusText = when (konvoi.connStatus) {
        KonvoiConnStatus.CONNECTED -> "Terhubung (${konvoi.brokerLabel})"
        KonvoiConnStatus.CONNECTING -> "Menghubungkan…"
        KonvoiConnStatus.RECONNECTING -> "Menghubungkan ulang…"
        KonvoiConnStatus.ERROR -> konvoi.connStatus.label
        KonvoiConnStatus.IDLE -> "Siaga"
    }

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
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = c.accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Live Konvoi (EMQX)", style = MaterialTheme.typography.headlineSmall)
                    Text(statusText, fontSize = 12.sp, color = statusColor, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup konvoi")
                }
            }

            if (feedback != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = c.accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, c.accent.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = feedback!!,
                        fontSize = 12.sp,
                        color = c.accent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            OutlinedTextField(
                value = riderDraft,
                onValueChange = { riderDraft = it.take(24) },
                label = { Text("Nama Pengendara") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("konvoi_rider_name_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = codeDraft,
                    onValueChange = { codeDraft = ConvoyWireCodec.normalizeCode(it) },
                    label = { Text("Kode Grup (6 karakter)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("konvoi_code_input")
                )
                OutlinedButton(
                    onClick = {
                        val gen = onGenerateNewCode()
                        codeDraft = gen
                        feedback = "Kode baru dibuat: $gen"
                    },
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("konvoi_generate_code_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Buat Kode")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onUpdateRiderAndBroker(riderDraft, brokerDraft, userDraft, passDraft)
                        onJoinOrCreate(codeDraft, riderDraft)
                        feedback = "Konvoi ${ConvoyWireCodec.normalizeCode(codeDraft).ifBlank { "baru" }} aktif."
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("konvoi_join_button")
                ) {
                    Text(if (konvoi.active) "Perbarui & Sinkron" else "Gabung / Aktifkan")
                }
                if (konvoi.active) {
                    OutlinedButton(
                        onClick = {
                            onLeaveKonvoi()
                            feedback = "Keluar dari grup konvoi."
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = c.danger),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("konvoi_leave_button")
                    ) {
                        Text("Keluar")
                    }
                }
            }

            if (konvoi.active || codeDraft.isNotBlank()) {
                val activeCode = konvoi.code.ifBlank { codeDraft }
                OutlinedButton(
                    onClick = {
                        val link = "Gabung Live Konvoi EV Dashboard!\nKode Grup: $activeCode\nTautan: https://dashboard.local/?konvoi=$activeCode"
                        onShareInvite(link)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("konvoi_share_invite_button")
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Bagikan Undangan ($activeCode)")
                }
            }

            if (konvoi.active) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            feedback = if (onSetKumpulHere()) {
                                "Titik kumpul dikirim ke semua anggota."
                            } else {
                                "Menunggu sinyal GPS sebelum menandai titik kumpul."
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("konvoi_set_kumpul_button")
                    ) {
                        Icon(Icons.Rounded.Flag, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Titik Kumpul", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            feedback = if (onSendPing()) "Ping kumpul terkirim!" else "Gagal mengirim ping."
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("konvoi_ping_button")
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Ping Kumpul", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Kumpul point card
            konvoi.kumpulPoint?.let { kp ->
                val distLabel = riderLocation?.let {
                    String.format(Locale.US, " • %.2f km", RoutePhysics.haversineKm(it, GeoPointX(kp.lat, kp.lng)))
                }.orEmpty()
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0x26F59E0B),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Flag, contentDescription = null, tint = Color(0xFFF59E0B))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Titik Kumpul (${kp.by})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                "${ConvoyWireCodec.formatAgeShort(System.currentTimeMillis(), kp.tsMs)}$distLabel",
                                fontSize = 11.5.sp,
                                color = c.textMuted
                            )
                        }
                        Button(
                            onClick = {
                                onRouteToStop(
                                    PlannedStop(
                                        id = "kumpul_${kp.tsMs}",
                                        label = "Titik Kumpul (${kp.by})",
                                        lat = kp.lat,
                                        lng = kp.lng
                                    )
                                )
                                onDismiss()
                            },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("konvoi_route_kumpul_button")
                        ) {
                            Text("Arahkan", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Collapsible EMQX Custom Broker Settings
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { showBrokerConfig = !showBrokerConfig }
                    .testTag("konvoi_broker_toggle"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Pengaturan Broker EMQX", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Icon(
                    if (showBrokerConfig) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "Buka pengaturan broker",
                    tint = c.textMuted
                )
            }
            if (showBrokerConfig) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = c.surfaceElevated,
                    border = BorderStroke(1.dp, c.borderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Kosongkan URL untuk menggunakan broker publik otomatis (EMQX WSS + cadangan HiveMQ).",
                            fontSize = 11.5.sp,
                            color = c.textMuted
                        )
                        OutlinedTextField(
                            value = brokerDraft,
                            onValueChange = { brokerDraft = it },
                            label = { Text("URL Broker (wss://… atau ssl://…)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = userDraft,
                                onValueChange = { userDraft = it },
                                label = { Text("Username") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = passDraft,
                                onValueChange = { passDraft = it },
                                label = { Text("Password") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        TextButton(
                            onClick = {
                                onUpdateRiderAndBroker(riderDraft, brokerDraft, userDraft, passDraft)
                                feedback = "Pengaturan broker disimpan."
                            },
                            modifier = Modifier
                                .align(Alignment.End)
                                .height(48.dp)
                        ) {
                            Text("Simpan Broker")
                        }
                    }
                }
            }

            HorizontalDivider(color = c.borderSubtle)
            Text(
                "ANGGOTA KONVOI (${konvoi.members.size})",
                style = MaterialTheme.typography.labelMedium,
                color = c.textMuted
            )
            if (konvoi.members.isEmpty()) {
                Text(
                    if (konvoi.active) "Menunggu pengendara lain bergabung dengan kode ${konvoi.code}…"
                    else "Aktifkan konvoi dan bagikan kode grup ke teman berkendara Anda.",
                    fontSize = 12.5.sp,
                    color = c.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                konvoi.members.forEach { member ->
                    KonvoiMemberCard(
                        member = member,
                        riderLocation = riderLocation,
                        onRouteToMember = {
                            onRouteToStop(
                                PlannedStop(
                                    id = "km_${member.id}",
                                    label = "Rekan ${member.name}",
                                    lat = member.lat,
                                    lng = member.lng
                                )
                            )
                            onDismiss()
                        }
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun KonvoiMemberCard(
    member: KonvoiMember,
    riderLocation: GeoPointX?,
    onRouteToMember: () -> Unit
) {
    val c = LocalCockpitColors.current
    val socColor = when {
        member.socPct == null -> c.textMuted
        member.socPct <= 20.0 -> c.danger
        member.socPct <= 40.0 -> c.warning
        else -> Color(0xFF10B981)
    }
    val distStr = riderLocation?.let { origin ->
        val dst = GeoPointX(member.lat, member.lng)
        val km = RoutePhysics.haversineKm(origin, dst)
        val brg = ConvoyWireCodec.compassAbbr(RoutePhysics.bearingDeg(origin, dst))
        if (km < 1.0) "${(km * 1000).roundToInt()}m $brg"
        else String.format(Locale.US, "%.1fkm %s", km, brg)
    } ?: "—"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = c.surfaceElevated,
        border = BorderStroke(1.dp, c.borderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(member.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Surface(shape = CircleShape, color = socColor.copy(alpha = 0.18f)) {
                        Text(
                            text = member.socPct?.let { "${it.roundToInt()}%" } ?: "—%",
                            color = socColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${member.speedKmh.roundToInt()} km/j • $distStr • ${ConvoyWireCodec.formatAgeShort(System.currentTimeMillis(), member.tsMs)}",
                    fontSize = 12.sp,
                    color = c.textMuted
                )
            }
            OutlinedButton(
                onClick = onRouteToMember,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("konvoi_route_member_${member.id}")
            ) {
                Icon(Icons.Rounded.Navigation, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Arahkan", fontSize = 12.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HazardReportSheet(
    hazards: List<RoadHazard>,
    riderLocation: GeoPointX?,
    settings: AppSettings,
    onSubmitReport: (RoadHazardType, String) -> Boolean,
    onRemoveHazard: (String) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalCockpitColors.current
    var selectedType by remember { mutableStateOf(RoadHazardType.BANJIR) }
    var noteDraft by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    val nearby = remember(hazards, riderLocation) {
        if (riderLocation == null) hazards.take(20)
        else hazards
            .map { it to RoutePhysics.haversineKm(riderLocation, GeoPointX(it.lat, it.lng)) }
            .filter { it.second <= 4.0 }
            .sortedBy { it.second }
            .map { it.first }
            .take(20)
    }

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
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = c.warning, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(8.dp))
                Text("Kondisi Jalan & Rawan Banjir", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup laporan kondisi jalan")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Peringatan Batas Kecepatan Jalan", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    Text("Tampilkan rambu OSM & alarm suara saat melebihi batas", fontSize = 11.5.sp, color = c.textMuted)
                }
                Switch(
                    checked = settings.speedLimitAlertEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(speedLimitAlertEnabled = it)) },
                    modifier = Modifier.testTag("speed_limit_alert_switch")
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Peringatan Rawan Jalan & Komunitas", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                    Text("Deteksi polisi tidur, genangan/banjir & jalan rusak", fontSize = 11.5.sp, color = c.textMuted)
                }
                Switch(
                    checked = settings.hazardAlertEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(hazardAlertEnabled = it)) },
                    modifier = Modifier.testTag("hazard_alert_switch")
                )
            }

            HorizontalDivider(color = c.borderSubtle)
            Text("LAPOR KONDISI DI LOKASI SAYA", style = MaterialTheme.typography.labelMedium, color = c.textMuted)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RoadHazardType.entries.forEach { t ->
                    FilterChip(
                        selected = selectedType == t,
                        onClick = { selectedType = t },
                        label = { Text(t.label) },
                        modifier = Modifier.testTag("hazard_type_${t.id}")
                    )
                }
            }

            OutlinedTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it.take(60) },
                label = { Text("Catatan singkat (opsional, maks 60 karakter)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hazard_note_input")
            )

            if (feedback != null) {
                Text(feedback!!, fontSize = 12.sp, color = c.accent, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = {
                    val ok = onSubmitReport(selectedType, noteDraft)
                    if (ok) {
                        noteDraft = ""
                        feedback = "Laporan ${selectedType.label} terkirim ke komunitas sekitar."
                    } else {
                        feedback = "Menunggu sinyal GPS sebelum mengirim laporan."
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("submit_hazard_button")
            ) {
                Text("Kirim Laporan di Lokasi Sekarang")
            }

            HorizontalDivider(color = c.borderSubtle)
            Text("TITIK TERDETEKSI SEKITAR (${nearby.size})", style = MaterialTheme.typography.labelMedium, color = c.textMuted)

            if (nearby.isEmpty()) {
                Text(
                    "Belum ada titik rawan terdeteksi dalam radius 4 km.",
                    fontSize = 12.sp,
                    color = c.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                nearby.forEach { hz ->
                    val distStr = riderLocation?.let {
                        val m = (RoutePhysics.haversineKm(it, GeoPointX(hz.lat, hz.lng)) * 1000.0).roundToInt()
                        if (m < 1000) "${m}m" else String.format(Locale.US, "%.1fkm", m / 1000.0)
                    }.orEmpty()
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = c.surfaceElevated,
                        border = BorderStroke(1.dp, c.borderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = Color(hz.hazardType.colorHex).copy(alpha = 0.22f)
                            ) {
                                Text(
                                    text = hz.hazardType.shortBadge,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(hz.hazardType.colorHex),
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(hz.hazardType.label, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                val details = listOfNotNull(
                                    distStr.takeIf { it.isNotBlank() },
                                    hz.note.takeIf { it.isNotBlank() },
                                    if (hz.src == "osm") "Peta OSM" else "Komunitas (${hz.by.ifBlank { "Rider" }})"
                                ).joinToString(" • ")
                                Text(details, fontSize = 11.5.sp, color = c.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (hz.src != "osm") {
                                TextButton(
                                    onClick = { onRemoveHazard(hz.id) },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("hazard_safe_${hz.id}")
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Sudah Aman", fontSize = 11.5.sp, color = Color(0xFF10B981))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AvasSettingsSheet(
    settings: AppSettings,
    currentSpeedKmh: Double?,
    testActive: Boolean,
    onSetEnabled: (Boolean) -> Unit,
    onSetPreset: (AvasPreset) -> Unit,
    onSetSpeedMode: (AvasSpeedMode) -> Unit,
    onSetVolume: (Int) -> Unit,
    onTriggerTestSweep: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalCockpitColors.current
    val preset = AvasPreset.fromId(settings.avasPresetId)
    val mode = AvasSpeedMode.fromId(settings.avasSpeedModeId)
    val spd = currentSpeedKmh ?: 0.0
    val isCurrentlySounding = testActive || (settings.avasEnabled && spd >= 2.0 && (mode == AvasSpeedMode.ALL || spd < 28.0))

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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = c.accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Suara Motor EV (AVAS)", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        when {
                            testActive -> "Tes sapuan suara 0 → 40 km/j…"
                            !settings.avasEnabled -> "Nonaktif"
                            isCurrentlySounding -> "Berbunyi aktif (${spd.roundToInt()} km/j)"
                            else -> "Siaga (${spd.roundToInt()} km/j)"
                        },
                        fontSize = 12.sp,
                        color = if (isCurrentlySounding) c.accent else c.textMuted,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = settings.avasEnabled,
                    onCheckedChange = onSetEnabled,
                    modifier = Modifier.testTag("avas_enable_switch")
                )
            }

            Text(
                "Menghasilkan suara harmonik sintetis pelindung pejalan kaki mengikuti kecepatan & bukaan gas secara real-time.",
                fontSize = 12.sp,
                color = c.textMuted
            )

            Text("PILIH KARAKTER SUARA", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
            AvasPreset.entries.forEach { p ->
                val selected = p == preset
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) c.accent.copy(alpha = 0.14f) else c.surfaceElevated,
                    border = BorderStroke(1.2.dp, if (selected) c.accent else c.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSetPreset(p) }
                        .testTag("avas_preset_${p.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = if (selected) c.accent else c.textMuted,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(p.label, fontWeight = FontWeight.Bold, color = if (selected) c.accent else Color.Unspecified)
                            Text(p.subtitle, fontSize = 11.5.sp, color = c.textMuted)
                        }
                    }
                }
            }

            Text("RENTANG KECEPATAN", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AvasSpeedMode.entries.forEach { sm ->
                    FilterChip(
                        selected = sm == mode,
                        onClick = { onSetSpeedMode(sm) },
                        label = { Text(sm.label) },
                        modifier = Modifier.testTag("avas_mode_${sm.id}")
                    )
                }
            }

            Text(
                "Volume AVAS: ${settings.avasVolumePct.coerceIn(10, 100)}%",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Slider(
                value = settings.avasVolumePct.coerceIn(10, 100).toFloat(),
                onValueChange = { onSetVolume(it.roundToInt()) },
                valueRange = 10f..100f,
                modifier = Modifier.testTag("avas_volume_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onTriggerTestSweep,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("avas_test_sweep_button")
                ) {
                    Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Tes Suara (0 → 40 km/j)")
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Tutup")
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

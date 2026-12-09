package com.dashboard.app.dashboard_app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class KonvoiConnStatus(val label: String) {
    IDLE("Siaga"),
    CONNECTING("Menghubungkan…"),
    CONNECTED("Terhubung EMQX"),
    RECONNECTING("Menghubungkan Ulang…"),
    ERROR("Koneksi Terputus")
}

data class KonvoiMember(
    val id: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val speedKmh: Double = 0.0,
    val socPct: Double? = null,
    val headingDeg: Double = 0.0,
    val tsMs: Long = System.currentTimeMillis()
)

data class KonvoiKumpulPoint(
    val lat: Double,
    val lng: Double,
    val by: String,
    val tsMs: Long
)

data class KonvoiPingEvent(
    val by: String,
    val tsMs: Long
)

data class KonvoiUiState(
    val active: Boolean = false,
    val code: String = "",
    val riderName: String = "Rider EV",
    val clientId: String = "",
    val connStatus: KonvoiConnStatus = KonvoiConnStatus.IDLE,
    val brokerLabel: String = "EMQX",
    val members: List<KonvoiMember> = emptyList(),
    val kumpulPoint: KonvoiKumpulPoint? = null,
    val lastPing: KonvoiPingEvent? = null,
    val lastAlertMessage: String? = null
)

enum class RoadHazardType(
    val id: String,
    val label: String,
    val shortBadge: String,
    val ttlMs: Long,
    val colorHex: Long
) {
    MACET("macet", "Rawan Macet", "Macet", 3L * 3_600_000L, 0xFFF59E0BL),
    BANJIR("banjir", "Banjir / Genangan", "Banjir", 6L * 3_600_000L, 0xFF0288D1L),
    RUSAK("rusak", "Jalan Rusak", "Rusak", 14L * 86_400_000L, 0xFFEF4444L),
    POLISI_TIDUR("polisi_tidur", "Polisi Tidur", "P. Tidur", 30L * 86_400_000L, 0xFFA855F7L);

    companion object {
        fun fromId(id: String?): RoadHazardType =
            entries.firstOrNull { it.id == id } ?: RUSAK
    }
}

@Serializable
data class RoadHazard(
    val id: String,
    val typeId: String,
    val lat: Double,
    val lng: Double,
    val note: String = "",
    val tsMs: Long = 0L,
    val expMs: Long = 0L,
    val by: String = "",
    val src: String = "komunitas"
) {
    val hazardType: RoadHazardType
        get() = RoadHazardType.fromId(typeId)
}

data class RoadHazardAlert(
    val hazard: RoadHazard,
    val distanceM: Double
)

data class RoadSpeedLimitState(
    val limitKmh: Int? = null,
    val source: String = "",
    val roadName: String = "",
    val highwayClass: String = "",
    val overspeed: Boolean = false
)

enum class AvasPreset(val id: String, val label: String, val subtitle: String) {
    CYBER("cyber", "Cyber EV", "Halus futuristik + harmonik"),
    SPORT("sport", "Sport Turbine", "Agresif nada turbin listrik"),
    CHIME("chime", "Halus Komplek", "Lembut khusus gang & perumahan");

    companion object {
        fun fromId(id: String?): AvasPreset =
            entries.firstOrNull { it.id == id } ?: CYBER
    }
}

enum class AvasSpeedMode(val id: String, val label: String) {
    AUTO_28("auto28", "Auto < 28 km/j"),
    ALL("all", "Semua Kecepatan");

    companion object {
        fun fromId(id: String?): AvasSpeedMode =
            entries.firstOrNull { it.id == id } ?: AUTO_28
    }
}

sealed interface KonvoiCtrlEvent {
    data class Kumpul(val point: KonvoiKumpulPoint) : KonvoiCtrlEvent
    data class Ping(val event: KonvoiPingEvent) : KonvoiCtrlEvent
}

sealed interface HazardWireEvent {
    data class Upsert(val hazard: RoadHazard) : HazardWireEvent
    data class Remove(val id: String) : HazardWireEvent
}

object ConvoyWireCodec {
    private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val GEOHASH_BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    fun generateCode(): String = buildString(6) {
        append("GS")
        repeat(4) {
            append(CODE_ALPHABET[(Math.random() * CODE_ALPHABET.length).toInt().coerceIn(0, CODE_ALPHABET.lastIndex)])
        }
    }

    fun generateClientId(): String =
        "android_${java.lang.Long.toString(System.currentTimeMillis(), 36)}_${
            ((Math.random() * 1_679_615).toInt()).coerceIn(0, 1_679_615).toString(36)
        }"

    fun normalizeCode(raw: String?): String =
        (raw ?: "").uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "").take(8)

    fun extractCodeFromText(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        Regex("""(?:konvoi=|konvoi/|kode\s*(?:grup|konvoi)?\s*[:=]\s*)([A-Za-z0-9]{4,8})""", RegexOption.IGNORE_CASE)
            .find(t)?.let { return normalizeCode(it.groupValues[1]) }
        val compact = normalizeCode(t)
        if (t.length <= 10 && compact.length in 4..8 && compact == t.uppercase(Locale.US).trim()) {
            return compact
        }
        return null
    }

    fun memberTopic(code: String, clientId: String): String =
        "gesits/v1/konvoi/${normalizeCode(code)}/m/$clientId"

    fun memberWildcardTopic(code: String): String =
        "gesits/v1/konvoi/${normalizeCode(code)}/m/+"

    fun ctrlTopic(code: String): String =
        "gesits/v1/konvoi/${normalizeCode(code)}/ctrl"

    fun hazardTopic(geohash4: String): String =
        "gesits/v1/hazards/$geohash4"

    private val jsonParser = Json { ignoreUnknownKeys = true }

    private fun parseObj(payload: String): JsonObject? =
        runCatching { jsonParser.parseToJsonElement(payload).jsonObject }.getOrNull()

    private fun JsonObject.str(key: String, fallback: String = ""): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: fallback

    private fun JsonObject.dbl(key: String): Double =
        (this[key] as? JsonPrimitive)?.doubleOrNull ?: Double.NaN

    private fun JsonObject.lngVal(key: String, fallback: Long): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: fallback

    private fun JsonObject.bool(key: String, fallback: Boolean = false): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: fallback

    fun encodeMemberJson(
        clientId: String,
        name: String,
        lat: Double,
        lng: Double,
        speedKmh: Double,
        socPct: Double?,
        headingDeg: Double,
        tsMs: Long,
        leaving: Boolean = false
    ): String = buildJsonObject {
        put("id", clientId)
        put("name", name.ifBlank { "Rider EV" }.take(24))
        put("lat", (lat * 100_000.0).roundToInt() / 100_000.0)
        put("lng", (lng * 100_000.0).roundToInt() / 100_000.0)
        put("spd", speedKmh.roundToInt().coerceAtLeast(0))
        if (socPct != null && socPct.isFinite()) {
            put("soc", socPct.roundToInt().coerceIn(0, 100))
        } else {
            put("soc", JsonNull)
        }
        put("hdg", ((headingDeg.roundToInt() % 360) + 360) % 360)
        put("ts", tsMs)
        if (leaving) put("leaving", true)
    }.toString()

    fun decodeMemberJson(payload: String, selfId: String): Pair<String, KonvoiMember?>? {
        val obj = parseObj(payload) ?: return null
        val id = obj.str("id").trim()
        if (id.isEmpty() || id == selfId) return null
        if (obj.bool("leaving", false)) {
            return id to null
        }
        val lat = obj.dbl("lat")
        val lng = obj.dbl("lng")
        if (!lat.isFinite() || !lng.isFinite() || abs(lat) > 90.0 || abs(lng) > 180.0) return null
        val socVal = obj.dbl("soc").takeIf { it.isFinite() }
        val name = obj.str("name", "Rider").ifBlank { "Rider" }.take(24)
        val spd = obj.dbl("spd").let { if (it.isFinite() && it >= 0.0) it else 0.0 }
        val hdg = obj.dbl("hdg").let { if (it.isFinite()) it else 0.0 }
        val ts = obj.lngVal("ts", System.currentTimeMillis())
        return id to KonvoiMember(
            id = id,
            name = name,
            lat = lat,
            lng = lng,
            speedKmh = spd,
            socPct = socVal,
            headingDeg = hdg,
            tsMs = ts
        )
    }

    fun encodeKumpulJson(lat: Double, lng: Double, by: String, tsMs: Long = System.currentTimeMillis()): String =
        buildJsonObject {
            put("type", "kumpul")
            put("lat", lat)
            put("lng", lng)
            put("by", by.ifBlank { "Rider" }.take(24))
            put("ts", tsMs)
        }.toString()

    fun encodePingJson(by: String, tsMs: Long = System.currentTimeMillis()): String =
        buildJsonObject {
            put("type", "ping")
            put("by", by.ifBlank { "Rider" }.take(24))
            put("ts", tsMs)
        }.toString()

    fun decodeCtrlJson(payload: String): KonvoiCtrlEvent? {
        val obj = parseObj(payload) ?: return null
        val type = obj.str("type")
        val by = obj.str("by", "Rider").ifBlank { "Rider" }.take(24)
        val ts = obj.lngVal("ts", System.currentTimeMillis())
        return when (type) {
            "kumpul" -> {
                val lat = obj.dbl("lat")
                val lng = obj.dbl("lng")
                if (!lat.isFinite() || !lng.isFinite()) null
                else KonvoiCtrlEvent.Kumpul(KonvoiKumpulPoint(lat = lat, lng = lng, by = by, tsMs = ts))
            }
            "ping" -> KonvoiCtrlEvent.Ping(KonvoiPingEvent(by = by, tsMs = ts))
            else -> null
        }
    }

    fun encodeGeoHash4(lat: Double, lng: Double): String {
        var minLat = -90.0
        var maxLat = 90.0
        var minLng = -180.0
        var maxLng = 180.0
        val sb = StringBuilder(4)
        var bit = 0
        var ch = 0
        var even = true
        while (sb.length < 4) {
            if (even) {
                val mid = (minLng + maxLng) / 2.0
                if (lng >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    minLng = mid
                } else {
                    maxLng = mid
                }
            } else {
                val mid = (minLat + maxLat) / 2.0
                if (lat >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    minLat = mid
                } else {
                    maxLat = mid
                }
            }
            even = !even
            if (++bit == 5) {
                sb.append(GEOHASH_BASE32[ch])
                bit = 0
                ch = 0
            }
        }
        return sb.toString()
    }

    fun encodeHazardJson(hazard: RoadHazard): String =
        buildJsonObject {
            put("id", hazard.id)
            put("type", hazard.typeId)
            put("lat", hazard.lat)
            put("lng", hazard.lng)
            put("note", hazard.note.take(60))
            put("ts", hazard.tsMs)
            put("exp", hazard.expMs)
            put("by", hazard.by.take(24))
            put("src", hazard.src)
        }.toString()

    fun encodeRemoveHazardJson(id: String): String =
        buildJsonObject {
            put("id", id)
            put("remove", true)
        }.toString()

    fun decodeHazardJson(payload: String, nowMs: Long = System.currentTimeMillis()): HazardWireEvent? {
        val obj = parseObj(payload) ?: return null
        val id = obj.str("id").trim()
        if (id.isEmpty()) return null
        if (obj.bool("remove", false)) {
            return HazardWireEvent.Remove(id)
        }
        val lat = obj.dbl("lat")
        val lng = obj.dbl("lng")
        if (!lat.isFinite() || !lng.isFinite()) return null
        val rawType = obj.str("type")
        if (RoadHazardType.entries.none { it.id == rawType }) return null
        val type = RoadHazardType.fromId(rawType)
        val ts = obj.lngVal("ts", nowMs)
        val exp = obj.lngVal("exp", nowMs + type.ttlMs)
        if (exp <= nowMs) return null
        return HazardWireEvent.Upsert(
            RoadHazard(
                id = id,
                typeId = type.id,
                lat = lat,
                lng = lng,
                note = obj.str("note").take(60),
                tsMs = ts,
                expMs = exp,
                by = obj.str("by", "Rider").take(24),
                src = "komunitas"
            )
        )
    }

    fun compassAbbr(deg: Double): String {
        val dirs = listOf("U", "TL", "T", "TG", "S", "BD", "B", "BL")
        val idx = (((((deg % 360.0) + 360.0) % 360.0) / 45.0).roundToInt()) % 8
        return dirs[idx]
    }

    fun formatAgeShort(nowMs: Long, tsMs: Long): String {
        val ageSec = ((nowMs - tsMs) / 1000L).coerceAtLeast(0L)
        return when {
            ageSec < 8L -> "baru saja"
            ageSec < 60L -> "${ageSec}d"
            else -> "${ageSec / 60L}m"
        }
    }
}

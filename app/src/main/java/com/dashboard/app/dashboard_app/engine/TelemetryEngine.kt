package com.dashboard.app.dashboard_app.engine

import com.dashboard.app.dashboard_app.model.AlertSeverity
import com.dashboard.app.dashboard_app.model.AppAlert
import com.dashboard.app.dashboard_app.model.AppSettings
import com.dashboard.app.dashboard_app.model.AtNavSlotConfig
import com.dashboard.app.dashboard_app.model.Battery2Data
import com.dashboard.app.dashboard_app.model.BatterySourcePriority
import com.dashboard.app.dashboard_app.model.BmsProtocol
import com.dashboard.app.dashboard_app.model.ChargingIndicatorState
import com.dashboard.app.dashboard_app.model.ChargingLogEntry
import com.dashboard.app.dashboard_app.model.ChargingSummary
import com.dashboard.app.dashboard_app.model.ConnectionStateX
import com.dashboard.app.dashboard_app.model.ControllerProtocol
import com.dashboard.app.dashboard_app.model.DailyChallenge
import com.dashboard.app.dashboard_app.model.EffectiveTelemetry
import com.dashboard.app.dashboard_app.model.EfficiencyTrend
import com.dashboard.app.dashboard_app.model.Esp32Data
import com.dashboard.app.dashboard_app.model.FardriverData
import com.dashboard.app.dashboard_app.model.FuelSavingsSummary
import com.dashboard.app.dashboard_app.model.JkBmsData
import com.dashboard.app.dashboard_app.model.LiveTripMetrics
import com.dashboard.app.dashboard_app.model.MaintHealthLevel
import com.dashboard.app.dashboard_app.model.MaintenanceStatus
import com.dashboard.app.dashboard_app.model.MotorData
import com.dashboard.app.dashboard_app.model.PersonalRecords
import com.dashboard.app.dashboard_app.model.RidingScoreState
import com.dashboard.app.dashboard_app.model.SprintPhase
import com.dashboard.app.dashboard_app.model.SprintTimerState
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.model.TripReplayAnalysis
import com.dashboard.app.dashboard_app.model.TripTrackSegment
import com.dashboard.app.dashboard_app.model.kMotorErrorDefs
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class IntegrateResult(
    val trip: LiveTripMetrics,
    val score: RidingScoreState,
    val wasMoving: Boolean
)

object TelemetryEngine {
    const val STALE_MS = 10_000L
    const val INTEGRATE_MAX_GAP_MS = 4_500L

    private val leadingNumberRegex = Regex("""[-+]?\d+(?:\.\d+)?""")

    fun parseMotorAtLine(
        rawLine: String,
        current: MotorData,
        nowMs: Long = System.currentTimeMillis(),
        onValidOdo: ((Double) -> Unit)? = null,
        onCorruptOdo: ((String) -> Unit)? = null
    ): MotorData? {
        val line = rawLine.trim()
        if (line.isEmpty() || line.equals("OK", ignoreCase = true)) return null
        val cleanLine = if (line.contains("AT+", ignoreCase = true) && line.indexOf("+CBAT", ignoreCase = true) > 3) {
            line.substring(line.indexOf("+CBAT", ignoreCase = true))
        } else line
        val eqIdx = cleanLine.indexOf('=')
        val colIdx = cleanLine.indexOf(':')
        val sep = when {
            eqIdx > 0 && colIdx > 0 -> min(eqIdx, colIdx)
            eqIdx > 0 -> eqIdx
            colIdx > 0 -> colIdx
            else -> -1
        }
        if (sep <= 0) return null

        val key = cleanLine.substring(0, sep)
            .trim()
            .uppercase(Locale.US)
            .removePrefix("AT+")
            .removePrefix("+")
        val valStr = cleanLine.substring(sep + 1).trim().replace("\"", "")
        val numVal = valStr.toDoubleOrNull()
            ?: leadingNumberRegex.find(valStr)?.value?.toDoubleOrNull()

        return when {
            key.contains("SPD") && numVal != null ->
                current.copy(speedKmh = max(0.0, numVal), lastUpdatedMs = nowMs)
            key.contains("RPM") && numVal != null ->
                current.copy(rpm = max(0, numVal.roundToInt()), lastUpdatedMs = nowMs)
            key.contains("TIME") ->
                current.copy(timeStr = valStr, lastUpdatedMs = nowMs)
            key.contains("VBAT") && numVal != null ->
                current.copy(vbat = numVal, lastUpdatedMs = nowMs)
            key.contains("IBAT") && numVal != null ->
                current.copy(ibat = numVal, lastUpdatedMs = nowMs)
            key.contains("TRT") && numVal != null ->
                current.copy(throttlePct = numVal.coerceIn(0.0, 100.0), lastUpdatedMs = nowMs)
            key.contains("SOC") && numVal != null ->
                current.copy(socPct = numVal.coerceIn(0.0, 100.0), lastUpdatedMs = nowMs)
            key.contains("SOH") && numVal != null ->
                current.copy(sohPct = numVal.coerceIn(0.0, 100.0), lastUpdatedMs = nowMs)
            key.contains("CBAT") && numVal != null ->
                current.copy(cbatCycles = max(0, numVal.roundToInt()), lastUpdatedMs = nowMs)
            key.contains("ODO") && numVal != null -> {
                if (numVal >= 0 && numVal < 400_000) {
                    onValidOdo?.invoke(numVal)
                    current.copy(odoKm = numVal, lastUpdatedMs = nowMs)
                } else {
                    onCorruptOdo?.invoke("ODO korup diabaikan: $numVal")
                    current
                }
            }
            key.contains("ERR") -> {
                val cleaned = valStr.replaceFirst(Regex("^0x", RegexOption.IGNORE_CASE), "")
                val parsedMask = valStr.toIntOrNull() ?: cleaned.toIntOrNull(16) ?: (numVal?.toInt() ?: 0)
                current.copy(errMask = parsedMask, lastUpdatedMs = nowMs)
            }
            key.contains("MODE") && numVal != null ->
                current.copy(modeIndex = numVal.roundToInt(), lastUpdatedMs = nowMs)
            key.contains("PARK") && numVal != null ->
                current.copy(isPark = numVal.roundToInt() == 1, lastUpdatedMs = nowMs)
            key.contains("TINV") && numVal != null ->
                current.copy(tempInverterC = numVal, lastUpdatedMs = nowMs)
            key.contains("TMOT") && numVal != null ->
                current.copy(tempMotorC = numVal, lastUpdatedMs = nowMs)
            key.contains("TBAT") && numVal != null ->
                current.copy(tempBatteryC = numVal, lastUpdatedMs = nowMs)
            else -> null
        }
    }

    fun buildJkCommandFrame(reg: Int): ByteArray {
        val cmd = ByteArray(20)
        cmd[0] = 0xAA.toByte()
        cmd[1] = 0x55.toByte()
        cmd[2] = 0x90.toByte()
        cmd[3] = 0xEB.toByte()
        cmd[4] = (reg and 0xFF).toByte()
        cmd[5] = 0x00
        var sum = 0
        for (i in 0 until 19) {
            sum += cmd[i].toInt() and 0xFF
        }
        cmd[19] = (sum and 0xFF).toByte()
        return cmd
    }

    fun parseJkBms300ByteFrame(
        buf: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
        onError: ((String) -> Unit)? = null
    ): JkBmsData? {
        if (buf.size < 300) return null
        if ((buf[0].toInt() and 0xFF) != 0x55 ||
            (buf[1].toInt() and 0xFF) != 0xAA ||
            (buf[2].toInt() and 0xFF) != 0xEB ||
            (buf[3].toInt() and 0xFF) != 0x90
        ) return null
        if ((buf[4].toInt() and 0xFF) != 0x02) return null

        var crc = 0
        for (i in 0 until 299) {
            crc += buf[i].toInt() and 0xFF
        }
        if ((crc and 0xFF) != (buf[299].toInt() and 0xFF)) {
            onError?.invoke("Checksum frame JK-BMS tidak cocok")
            return null
        }

        fun u16le(off: Int): Int =
            (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

        fun i16le(off: Int): Int {
            val v = u16le(off)
            return if (v >= 0x8000) v - 0x10000 else v
        }

        fun u32le(off: Int): Long =
            (buf[off].toLong() and 0xFF) or
                ((buf[off + 1].toLong() and 0xFF) shl 8) or
                ((buf[off + 2].toLong() and 0xFF) shl 16) or
                ((buf[off + 3].toLong() and 0xFF) shl 24)

        fun i32le(off: Int): Long {
            val v = u32le(off)
            return if (v >= 0x80000000L) v - 0x100000000L else v
        }

        data class VariantDecoded(
            val offset: Int,
            val offset2: Int,
            val cells: List<Double>,
            val vpack: Double,
            val ipack: Double
        )

        fun decodeVariant(offset: Int): VariantDecoded {
            val maxCells = 24 + (offset / 2)
            val list = mutableListOf<Double>()
            for (i in 0 until maxCells) {
                val v = u16le(6 + i * 2) * 0.001
                if (v > 0.5 && v < 5.5) {
                    list.add(v)
                }
            }
            val offset2 = offset * 2
            val vpack = u32le(118 + offset2) * 0.001
            val ipack = i32le(126 + offset2) * 0.001
            return VariantDecoded(offset, offset2, list, vpack, ipack)
        }

        val v24 = decodeVariant(0)
        val v32 = decodeVariant(16)
        val sum24 = v24.cells.sum()
        val sum32 = v32.cells.sum()
        val err24 = if (v24.vpack > 0.0) abs(sum24 - v24.vpack) / v24.vpack else 99.0
        val err32 = if (v32.vpack > 0.0) abs(sum32 - v32.vpack) / v32.vpack else 99.0
        val picked = if (err24 <= err32) v24 else v32

        val offset = picked.offset
        val offset2 = picked.offset2
        val cells = picked.cells
        val vpack = picked.vpack
        val ibat = picked.ipack

        val temp1 = i16le(130 + offset2) * 0.1
        val temp2 = i16le(132 + offset2) * 0.1
        val tempMos = if (offset == 16) {
            i16le(112 + offset2) * 0.1
        } else {
            i16le(134 + offset2) * 0.1
        }
        val balStatus = buf[140 + offset2].toInt() and 0xFF
        val balAction = balStatus != 0
        val soc = (buf[141 + offset2].toInt() and 0xFF).toDouble().coerceIn(0.0, 100.0)
        val remainAh = u32le(142 + offset2) * 0.001
        val capAh = u32le(146 + offset2) * 0.001
        val cycles = u32le(150 + offset2).toInt()
        val sohRaw = buf[158 + offset2].toInt() and 0xFF
        val soh = if (sohRaw in 1..100) sohRaw.toDouble() else null

        var minCell: Double? = null
        var maxCell: Double? = null
        var minIdx = -1
        var maxIdx = -1
        cells.forEachIndexed { idx, c ->
            if (minCell == null || c < minCell!!) {
                minCell = c
                minIdx = idx
            }
            if (maxCell == null || c > maxCell!!) {
                maxCell = c
                maxIdx = idx
            }
        }
        val delta = if (minCell != null && maxCell != null) maxCell!! - minCell!! else null

        return JkBmsData(
            protocolLabel = BmsProtocol.JIKONG.shortLabel,
            vpack = vpack,
            ibat = ibat,
            socPct = soc,
            sohPct = soh,
            temp1C = temp1,
            temp2C = temp2,
            tempMosC = tempMos,
            deltaCellV = delta,
            minCellV = minCell,
            maxCellV = maxCell,
            minCellIndex = minIdx,
            maxCellIndex = maxIdx,
            cellCount = cells.size,
            cellVoltages = cells,
            cycles = cycles,
            remainAh = remainAh,
            capacityAh = capAh,
            balancingActive = balAction,
            balanceStatus = balStatus,
            lastUpdatedMs = nowMs
        )
    }

    // ==================== FARDRIVER CONTROLLER PROTOCOL (16B 0xAA) ====================

    val FARDRIVER_WAKE_CMD: ByteArray = byteArrayOf(
        0xAA.toByte(), 0x13, 0xEC.toByte(), 0x07, 0x01, 0xF1.toByte(), 0xA2.toByte(), 0x5D
    )

    private val FARDRIVER_FLASH_READ_ADDR = intArrayOf(
        0xE2, 0xE8, 0xEE, 0x00, 0x06, 0x0C, 0x12,
        0xE2, 0xE8, 0xEE, 0x18, 0x1E, 0x24, 0x2A,
        0xE2, 0xE8, 0xEE, 0x30, 0x5D, 0x63, 0x69,
        0xE2, 0xE8, 0xEE, 0x7C, 0x82, 0x88, 0x8E,
        0xE2, 0xE8, 0xEE, 0x94, 0x9A, 0xA0, 0xA6,
        0xE2, 0xE8, 0xEE, 0xAC, 0xB2, 0xB8, 0xBE,
        0xE2, 0xE8, 0xEE, 0xC4, 0xCA, 0xD0,
        0xE2, 0xE8, 0xEE, 0xD6, 0xDC, 0xF4, 0xFA
    )

    fun parseFardriver16ByteFrame(
        buf: ByteArray,
        current: FardriverData,
        polePairs: Int = 20,
        wheelCircMm: Int = 1580,
        currentScale: Double = 0.25,
        nowMs: Long = System.currentTimeMillis()
    ): FardriverData? {
        if (buf.size < 16) return null
        if ((buf[0].toInt() and 0xFF) != 0xAA) return null
        val pktId = buf[1].toInt() and 0x3F
        if (pktId !in FARDRIVER_FLASH_READ_ADDR.indices) return null

        fun u16le(off: Int): Int =
            (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

        fun i16le(off: Int): Int {
            val v = u16le(off)
            return if (v >= 0x8000) v - 0x10000 else v
        }

        val flashAddr = FARDRIVER_FLASH_READ_ADDR[pktId]
        val nextCount = current.framesCount + 1
        return when (flashAddr) {
            0xE2 -> {
                val hall = buf[3].toInt() and 0xFF
                val gear = buf[4].toInt() and 0x03
                val rawRpm = u16le(5)
                val errFlags = buf[7].toInt() and 0xFF
                val iq = i16le(8) * currentScale
                val id = i16le(10) * currentScale
                val mechRpm = if (polePairs > 1) rawRpm.toDouble() / polePairs.toDouble() else rawRpm.toDouble()
                val speedKmh = mechRpm * (wheelCircMm.coerceIn(500, 3000) / 1_000_000.0) * 60.0
                current.copy(
                    hallPosition = hall,
                    gear = gear,
                    rpm = rawRpm,
                    speedKmh = max(0.0, speedKmh),
                    errorFlags = errFlags,
                    iqCurrentA = iq,
                    idCurrentA = id,
                    framesCount = nextCount,
                    lastUpdatedMs = nowMs
                )
            }
            0xE8 -> {
                val volt = u16le(2) * 0.1
                val lineI = i16le(4) * currentScale
                val modRatio = buf[6].toInt() and 0xFF
                val workState = buf[8].toInt() and 0xFF
                val thrRaw = buf[13].toInt() and 0xFF
                val thrPct = ((thrRaw / 255.0) * 100.0).coerceIn(0.0, 100.0)
                current.copy(
                    voltageV = if (volt in 5.0..200.0) volt else current.voltageV,
                    lineCurrentA = lineI,
                    modRatio = modRatio,
                    workState = workState,
                    throttlePct = thrPct,
                    framesCount = nextCount,
                    lastUpdatedMs = nowMs
                )
            }
            0x06 -> {
                val rawMos = buf[3].toInt() and 0xFF
                val mosC = if (rawMos in 0..145) rawMos.toDouble() else (rawMos - 40).toDouble()
                current.copy(
                    mosTempC = mosC.coerceIn(-40.0, 160.0),
                    framesCount = nextCount,
                    lastUpdatedMs = nowMs
                )
            }
            0xDC -> {
                val rawMot = buf[2].toInt() and 0xFF
                val motC = if (rawMot in 0..165) rawMot.toDouble() else (rawMot - 40).toDouble()
                val thrAdc = u16le(3)
                val thrAdcPct = (((thrAdc - 800) / 3000.0) * 100.0).coerceIn(0.0, 100.0)
                current.copy(
                    motorTempC = motC.coerceIn(-40.0, 180.0),
                    throttlePct = current.throttlePct ?: thrAdcPct,
                    framesCount = nextCount,
                    lastUpdatedMs = nowMs
                )
            }
            else -> current.copy(framesCount = nextCount, lastUpdatedMs = nowMs)
        }
    }

    // ==================== ANT BMS PROTOCOL (140B AA55 & 7EA1) ====================

    val ANT_LEGACY_POLL_CMD: ByteArray = byteArrayOf(0xDB.toByte(), 0xDB.toByte(), 0x00, 0x00, 0x00, 0x00)
    val ANT_V2_POLL_CMD: ByteArray = byteArrayOf(
        0x7E.toByte(), 0xA1.toByte(), 0x01, 0x00, 0x00, 0xBE.toByte(), 0x18, 0x55, 0xAA.toByte(), 0x55
    )

    private fun u16be(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

    private fun i16be(buf: ByteArray, off: Int): Int {
        val v = u16be(buf, off)
        return if (v >= 0x8000) v - 0x10000 else v
    }

    private fun u32be(buf: ByteArray, off: Int): Long =
        ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)

    private fun i32be(buf: ByteArray, off: Int): Long {
        val v = u32be(buf, off)
        return if (v >= 0x80000000L) v - 0x100000000L else v
    }

    fun crc16Modbus(buf: ByteArray, start: Int, endExclusive: Int): Int {
        var crc = 0xFFFF
        for (idx in start until endExclusive) {
            crc = crc xor (buf[idx].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x0001) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    fun parseAntBms140ByteFrame(
        buf: ByteArray,
        nowMs: Long = System.currentTimeMillis()
    ): JkBmsData? {
        if (buf.size < 140) return null
        val b0 = buf[0].toInt() and 0xFF
        val b1 = buf[1].toInt() and 0xFF
        val b2 = buf[2].toInt() and 0xFF
        val b3 = buf[3].toInt() and 0xFF
        if (b0 != 0xAA || b1 != 0x55 || b2 != 0xAA || (b3 != 0xFF && b3 != 0x55)) return null

        val vpack = u16be(buf, 4) * 0.1
        val cells = mutableListOf<Double>()
        for (i in 0 until 32) {
            val cv = u16be(buf, 6 + i * 2) * 0.001
            if (cv > 0.5 && cv < 5.5) cells.add(cv)
        }
        val ibat = i32be(buf, 70) * 0.1
        val soc = (buf[74].toInt() and 0xFF).toDouble().coerceIn(0.0, 100.0)

        fun scaleAntAh(raw: Long): Double = when {
            raw <= 0L -> 0.0
            raw > 500_000L -> raw * 0.000001
            else -> raw * 0.001
        }
        val capAh = scaleAntAh(u32be(buf, 75))
        val remainAh = scaleAntAh(u32be(buf, 79))
        val cycleAh = scaleAntAh(u32be(buf, 83))
        val cycles = if (capAh > 1.0 && cycleAh > 0.0) (cycleAh / capAh).roundToInt() else null

        val mosTempRaw = i16be(buf, 91).toDouble()
        val temp1Raw = i16be(buf, 95).toDouble()
        val temp2Raw = i16be(buf, 97).toDouble()
        val tempMos = if (mosTempRaw in -40.0..150.0) mosTempRaw else null
        val temp1 = if (temp1Raw in -40.0..150.0 && temp1Raw != 0.0) temp1Raw else i16be(buf, 93).toDouble().takeIf { it in -40.0..150.0 }
        val temp2 = if (temp2Raw in -40.0..150.0 && temp2Raw != 0.0) temp2Raw else null

        val chgMos = (buf[103].toInt() and 0xFF) == 1
        val dsgMos = (buf[104].toInt() and 0xFF) == 1
        val balActive = (buf[105].toInt() and 0xFF) != 0

        val minCell = cells.minOrNull()
        val maxCell = cells.maxOrNull()
        val minIdx = minCell?.let { m -> cells.indexOfFirst { it == m } } ?: -1
        val maxIdx = maxCell?.let { m -> cells.indexOfFirst { it == m } } ?: -1
        val delta = if (minCell != null && maxCell != null) maxCell - minCell else null

        return JkBmsData(
            protocolLabel = BmsProtocol.ANT.shortLabel,
            vpack = vpack,
            ibat = ibat,
            socPct = soc,
            temp1C = temp1,
            temp2C = temp2,
            tempMosC = tempMos,
            deltaCellV = delta,
            minCellV = minCell,
            maxCellV = maxCell,
            minCellIndex = minIdx,
            maxCellIndex = maxIdx,
            cellCount = cells.size,
            cellVoltages = cells,
            cycles = cycles,
            remainAh = if (remainAh > 0.0) remainAh else null,
            capacityAh = if (capAh > 0.0) capAh else null,
            balancingActive = balActive,
            balanceStatus = if (balActive) 1 else 0,
            mosChargeOn = chgMos,
            mosDischargeOn = dsgMos,
            lastUpdatedMs = nowMs
        )
    }

    fun parseAntV2Frame(
        buf: ByteArray,
        current: JkBmsData,
        nowMs: Long = System.currentTimeMillis()
    ): JkBmsData? {
        if (buf.size < 20) return null
        if ((buf[0].toInt() and 0xFF) != 0x7E || (buf[1].toInt() and 0xFF) != 0xA1) return null
        if ((buf[buf.size - 2].toInt() and 0xFF) != 0xAA || (buf[buf.size - 1].toInt() and 0xFF) != 0x55) return null
        val crcOffset = buf.size - 4
        val rxCrc = (buf[crcOffset].toInt() and 0xFF) or ((buf[crcOffset + 1].toInt() and 0xFF) shl 8)
        val calcCrc = crc16Modbus(buf, 1, crcOffset)
        if (rxCrc != calcCrc) return null

        val cmd = buf[2].toInt() and 0xFF
        if (cmd != 0x11 && cmd != 0x01) return null
        // Status packet 0x11 carries temp sensor count at byte 8, cell count at byte 9, followed by cell voltages (2B LE each)
        val dataLen = buf[5].toInt() and 0xFF
        if (buf.size < 10 + dataLen) return null
        val ntcCount = (buf[8].toInt() and 0xFF).coerceIn(0, 10)
        val cellCount = (buf[9].toInt() and 0xFF).coerceIn(0, 32)
        val cells = mutableListOf<Double>()
        var cursor = 10 + ntcCount * 2
        // Extract cell voltages (2 bytes LE each, 1 mV) when payload holds them
        if (cursor + cellCount * 2 <= crcOffset) {
            for (i in 0 until cellCount) {
                val mv = (buf[cursor].toInt() and 0xFF) or ((buf[cursor + 1].toInt() and 0xFF) shl 8)
                val v = mv * 0.001
                if (v in 0.5..5.5) cells.add(v)
                cursor += 2
            }
        }
        val t1 = if (ntcCount >= 1 && 10 + 1 < crcOffset) {
            val raw = ((buf[10].toInt() and 0xFF) or ((buf[11].toInt() and 0xFF) shl 8))
            val signed = if (raw >= 0x8000) raw - 0x10000 else raw
            signed.toDouble().takeIf { it in -40.0..150.0 }
        } else current.temp1C
        val t2 = if (ntcCount >= 2 && 12 + 1 < crcOffset) {
            val raw = ((buf[12].toInt() and 0xFF) or ((buf[13].toInt() and 0xFF) shl 8))
            val signed = if (raw >= 0x8000) raw - 0x10000 else raw
            signed.toDouble().takeIf { it in -40.0..150.0 }
        } else current.temp2C

        val minC = cells.minOrNull()
        val maxC = cells.maxOrNull()
        val delta = if (minC != null && maxC != null) maxC - minC else current.deltaCellV
        val vSum = if (cells.isNotEmpty()) cells.sum() else current.vpack
        return current.copy(
            protocolLabel = BmsProtocol.ANT.shortLabel,
            vpack = vSum,
            temp1C = t1,
            temp2C = t2,
            cellCount = if (cells.isNotEmpty()) cells.size else current.cellCount,
            cellVoltages = if (cells.isNotEmpty()) cells else current.cellVoltages,
            minCellV = minC ?: current.minCellV,
            maxCellV = maxC ?: current.maxCellV,
            deltaCellV = delta,
            lastUpdatedMs = nowMs
        )
    }

    // ==================== DALY BMS PROTOCOL (13B 0xA5) ====================

    fun buildDalyCommandFrame(cmdId: Int): ByteArray {
        val frame = ByteArray(13)
        frame[0] = 0xA5.toByte()
        frame[1] = 0x40.toByte()
        frame[2] = (cmdId and 0xFF).toByte()
        frame[3] = 0x08.toByte()
        var sum = 0
        for (i in 0 until 12) sum += frame[i].toInt() and 0xFF
        frame[12] = (sum and 0xFF).toByte()
        return frame
    }

    fun parseDaly13ByteFrame(
        buf: ByteArray,
        current: JkBmsData,
        cellAccumulator: MutableMap<Int, Double> = mutableMapOf(),
        nowMs: Long = System.currentTimeMillis()
    ): JkBmsData? {
        if (buf.size < 13) return null
        if ((buf[0].toInt() and 0xFF) != 0xA5) return null
        var sum = 0
        for (i in 0 until 12) sum += buf[i].toInt() and 0xFF
        if ((sum and 0xFF) != (buf[12].toInt() and 0xFF)) return null

        val cmd = buf[2].toInt() and 0xFF
        val withProto = current.copy(protocolLabel = BmsProtocol.DALY.shortLabel)
        return when (cmd) {
            0x90 -> {
                val vpack = u16be(buf, 4) * 0.1
                val rawI = u16be(buf, 8)
                val ibat = (rawI - 30_000) * 0.1
                val soc = (u16be(buf, 10) * 0.1).coerceIn(0.0, 100.0)
                withProto.copy(vpack = vpack, ibat = ibat, socPct = soc, lastUpdatedMs = nowMs)
            }
            0x91 -> {
                val maxV = u16be(buf, 4) * 0.001
                val maxIdx = (buf[6].toInt() and 0xFF) - 1
                val minV = u16be(buf, 7) * 0.001
                val minIdx = (buf[9].toInt() and 0xFF) - 1
                withProto.copy(
                    maxCellV = maxV,
                    maxCellIndex = maxIdx,
                    minCellV = minV,
                    minCellIndex = minIdx,
                    deltaCellV = max(0.0, maxV - minV),
                    lastUpdatedMs = nowMs
                )
            }
            0x92 -> {
                val maxT = (buf[4].toInt() and 0xFF) - 40.0
                val minT = (buf[6].toInt() and 0xFF) - 40.0
                withProto.copy(temp1C = maxT, temp2C = minT, lastUpdatedMs = nowMs)
            }
            0x93 -> {
                val chgMos = (buf[5].toInt() and 0xFF) == 1
                val dsgMos = (buf[6].toInt() and 0xFF) == 1
                val remainAh = u32be(buf, 8) * 0.001
                withProto.copy(
                    mosChargeOn = chgMos,
                    mosDischargeOn = dsgMos,
                    remainAh = remainAh,
                    lastUpdatedMs = nowMs
                )
            }
            0x94 -> {
                val cellCount = (buf[4].toInt() and 0xFF).coerceIn(0, 48)
                val cycles = u16be(buf, 10)
                withProto.copy(
                    cellCount = if (cellCount > 0) cellCount else withProto.cellCount,
                    cycles = cycles,
                    lastUpdatedMs = nowMs
                )
            }
            0x95 -> {
                val frameNum = buf[4].toInt() and 0xFF
                if (frameNum == 0xFF || frameNum > 16) return withProto
                val baseCell = if (frameNum >= 1) (frameNum - 1) * 3 else 0
                for (i in 0 until 3) {
                    val mv = u16be(buf, 5 + i * 2) * 0.001
                    val cIdx = baseCell + i
                    val limit = if (withProto.cellCount > 0) withProto.cellCount else 32
                    if (cIdx < limit && mv in 0.5..5.5) {
                        cellAccumulator[cIdx] = mv
                    }
                }
                val ordered = cellAccumulator.entries.sortedBy { it.key }.map { it.value }
                if (ordered.isEmpty()) return withProto
                val minV = ordered.min()
                val maxV = ordered.max()
                withProto.copy(
                    cellVoltages = ordered,
                    cellCount = if (withProto.cellCount > 0) withProto.cellCount else ordered.size,
                    minCellV = minV,
                    maxCellV = maxV,
                    minCellIndex = ordered.indexOf(minV),
                    maxCellIndex = ordered.indexOf(maxV),
                    deltaCellV = maxV - minV,
                    lastUpdatedMs = nowMs
                )
            }
            0x96 -> {
                val anyFault = (4..11).any { (buf[it].toInt() and 0xFF) != 0 }
                val faultSummary = if (anyFault) {
                    (4..11).joinToString(" ") { String.format(Locale.US, "%02X", buf[it].toInt() and 0xFF) }
                } else null
                withProto.copy(faultText = faultSummary, lastUpdatedMs = nowMs)
            }
            else -> null
        }
    }

    // ==================== JBD / XIAOXIANG BMS PROTOCOL (0xDD ... 0x77) ====================

    val JBD_READ_BASIC_CMD: ByteArray = byteArrayOf(
        0xDD.toByte(), 0xA5.toByte(), 0x03, 0x00, 0xFF.toByte(), 0xFD.toByte(), 0x77
    )
    val JBD_READ_CELLS_CMD: ByteArray = byteArrayOf(
        0xDD.toByte(), 0xA5.toByte(), 0x04, 0x00, 0xFF.toByte(), 0xFC.toByte(), 0x77
    )

    fun parseJbdFrame(
        buf: ByteArray,
        current: JkBmsData,
        nowMs: Long = System.currentTimeMillis()
    ): JkBmsData? {
        if (buf.size < 7) return null
        if ((buf[0].toInt() and 0xFF) != 0xDD || (buf.last().toInt() and 0xFF) != 0x77) return null
        val cmd = buf[1].toInt() and 0xFF
        val status = buf[2].toInt() and 0xFF
        val len = buf[3].toInt() and 0xFF
        if (status != 0x00 || buf.size < 4 + len + 3) return null

        var sum = 0
        for (i in 2 until (4 + len)) sum += buf[i].toInt() and 0xFF
        val expectedCrc = (0x10000 - (sum and 0xFFFF)) and 0xFFFF
        val actualCrc = u16be(buf, 4 + len)
        if (expectedCrc != actualCrc) return null

        val p = 4 // payload start
        val withProto = current.copy(protocolLabel = BmsProtocol.JBD.shortLabel)
        return when (cmd) {
            0x03 -> {
                if (len < 23) return null
                val vpack = u16be(buf, p) * 0.01
                val ibat = i16be(buf, p + 2) * 0.01
                val remainAh = u16be(buf, p + 4) * 0.01
                val capAh = u16be(buf, p + 6) * 0.01
                val cycles = u16be(buf, p + 8)
                val balLow = u16be(buf, p + 12)
                val balHigh = u16be(buf, p + 14)
                val balMask = balLow or (balHigh shl 16)
                val protFlags = u16be(buf, p + 16)
                val soc = (buf[p + 19].toInt() and 0xFF).toDouble().coerceIn(0.0, 100.0)
                val fetStatus = buf[p + 20].toInt() and 0xFF
                val cells = buf[p + 21].toInt() and 0xFF
                val ntcCount = buf[p + 22].toInt() and 0xFF

                val temps = mutableListOf<Double>()
                if (ntcCount > 0 && len >= 23 + ntcCount * 2) {
                    for (i in 0 until ntcCount) {
                        val tC = (u16be(buf, p + 23 + i * 2) - 2731) * 0.1
                        if (tC in -40.0..150.0) temps.add(tC)
                    }
                } else if (ntcCount > 0 && len >= 23 + ntcCount) {
                    for (i in 0 until ntcCount) {
                        val tC = (buf[p + 23 + i].toInt() and 0xFF) - 40.0
                        if (tC in -40.0..150.0) temps.add(tC)
                    }
                }

                withProto.copy(
                    vpack = vpack,
                    ibat = ibat,
                    remainAh = remainAh,
                    capacityAh = capAh,
                    cycles = cycles,
                    balancingActive = balMask != 0,
                    balanceStatus = if (balMask != 0) 1 else 0,
                    socPct = soc,
                    mosChargeOn = (fetStatus and 0x01) != 0,
                    mosDischargeOn = (fetStatus and 0x02) != 0,
                    cellCount = if (cells > 0) cells else withProto.cellCount,
                    temp1C = temps.getOrNull(0) ?: withProto.temp1C,
                    temp2C = temps.getOrNull(1) ?: withProto.temp2C,
                    tempMosC = temps.getOrNull(2) ?: withProto.tempMosC,
                    faultText = if (protFlags != 0) "Proteksi 0x${protFlags.toString(16).uppercase(Locale.US)}" else null,
                    lastUpdatedMs = nowMs
                )
            }
            0x04 -> {
                val count = len / 2
                val cellList = mutableListOf<Double>()
                for (i in 0 until count) {
                    val v = u16be(buf, p + i * 2) * 0.001
                    if (v in 0.5..5.5) cellList.add(v)
                }
                if (cellList.isEmpty()) return withProto
                val minV = cellList.min()
                val maxV = cellList.max()
                withProto.copy(
                    cellCount = cellList.size,
                    cellVoltages = cellList,
                    minCellV = minV,
                    maxCellV = maxV,
                    minCellIndex = cellList.indexOf(minV),
                    maxCellIndex = cellList.indexOf(maxV),
                    deltaCellV = maxV - minV,
                    lastUpdatedMs = nowMs
                )
            }
            else -> null
        }
    }

    fun computeEffective(
        motor: MotorData,
        motorState: ConnectionStateX,
        jk: JkBmsData,
        jkState: ConnectionStateX,
        esp1: Esp32Data,
        esp1State: ConnectionStateX,
        b2: Battery2Data,
        esp2State: ConnectionStateX,
        gpsSpeedKmh: Double?,
        trip: LiveTripMetrics,
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis(),
        fardriver: FardriverData = FardriverData()
    ): EffectiveTelemetry {
        val useFardriver = settings.controllerProtocol != ControllerProtocol.MID_AT
        val midAlive = !useFardriver && motorState == ConnectionStateX.CONNECTED && (nowMs - motor.lastUpdatedMs) < STALE_MS
        val fdAlive = useFardriver && motorState == ConnectionStateX.CONNECTED && (nowMs - fardriver.lastUpdatedMs) < STALE_MS
        val ctrlAlive = midAlive || fdAlive
        val jkAlive = jkState == ConnectionStateX.CONNECTED && (nowMs - jk.lastUpdatedMs) < STALE_MS
        val esp1Alive = esp1State == ConnectionStateX.CONNECTED && (nowMs - esp1.lastUpdatedMs) < STALE_MS
        val esp2Alive = esp2State == ConnectionStateX.CONNECTED && (nowMs - b2.lastUpdatedMs) < STALE_MS

        val speedKmh: Double? = when {
            midAlive && motor.speedKmh != null -> motor.speedKmh
            fdAlive && fardriver.speedKmh != null -> fardriver.speedKmh
            esp1Alive && esp1.speedKmh != null -> esp1.speedKmh
            else -> gpsSpeedKmh
        }

        val throttlePct: Double? = when {
            midAlive && motor.throttlePct != null -> motor.throttlePct
            fdAlive && fardriver.throttlePct != null -> fardriver.throttlePct
            esp1Alive && esp1.throttlePct != null -> esp1.throttlePct
            else -> null
        }

        val bmsLabel = jk.protocolLabel.ifBlank { settings.bmsProtocol.shortLabel }
        val preferBms = settings.batteryPriority == BatterySourcePriority.JIKONG
        val b1Source: String
        var b1Soc: Double? = null
        var b1Vbat: Double? = null
        var b1Ibat: Double? = null
        var b1Temp: Double? = null
        var b1Soh: Double? = null

        // Keep Controller (MID or Fardriver) and Smart BMS strictly separated — never mix
        // fields across devices when computing the active Battery 1 physics source.
        if ((preferBms && jkAlive) || (!ctrlAlive && jkAlive)) {
            b1Source = bmsLabel
            b1Soc = jk.socPct
            b1Vbat = jk.vpack
            b1Ibat = jk.ibat
            b1Temp = jk.temp1C
            b1Soh = jk.sohPct
        } else if (fdAlive) {
            b1Source = "Fardriver"
            b1Vbat = fardriver.voltageV
            // Fardriver bus current: positive when motoring, negative when regen.
            // TelemetryEngine convention: negative = discharging/motoring, positive = charging/regen.
            b1Ibat = fardriver.lineCurrentA?.let { -it }
            b1Temp = fardriver.mosTempC ?: fardriver.motorTempC
        } else if (midAlive) {
            b1Source = "Motor MID"
            b1Soc = motor.socPct
            b1Vbat = motor.vbat
            b1Ibat = motor.ibat
            b1Temp = motor.tempBatteryC
            b1Soh = motor.sohPct
        } else {
            b1Source = "—"
        }

        val b2Active = esp2Alive && (b2.socPct != null || b2.vbat != null)
        val b2Soc = if (b2Active) b2.socPct else null
        val b2Vbat = if (b2Active) b2.vbat else null
        val b2Ibat = if (b2Active) b2.ibat else null
        val b2Temp = if (b2Active) b2.tempC else null
        val b2Soh = if (b2Active) b2.sohPct else null

        val w1 = settings.b1NominalV * settings.b1CapacityAh
        val w2 = settings.b2NominalV * settings.b2CapacityAh

        val combinedSoc: Double? = if (b1Soc != null && b2Soc != null) {
            (b1Soc * w1 + b2Soc * w2) / (w1 + w2)
        } else {
            b1Soc ?: b2Soc
        }

        val combinedSoh: Double? = if (b1Soh != null && b2Soh != null) {
            (b1Soh * w1 + b2Soh * w2) / (w1 + w2)
        } else {
            b1Soh ?: b2Soh
        }

        val p1 = if (b1Vbat != null && b1Ibat != null) -(b1Vbat * b1Ibat) else null
        val p2 = if (b2Active) {
            b2.powerW ?: if (b2Vbat != null && b2Ibat != null) -(b2Vbat * b2Ibat) else null
        } else null

        val combinedPowerW = if (p1 != null && p2 != null) (p1 + p2) else (p1 ?: p2)
        val combinedCurrentA = if (b1Ibat != null && b2Ibat != null) (b1Ibat + b2Ibat) else (b1Ibat ?: b2Ibat)
        val avgVoltageV = if (b1Vbat != null && b2Vbat != null) (b1Vbat + b2Vbat) / 2.0 else (b1Vbat ?: b2Vbat)

        val spd = speedKmh ?: 0.0
        val curr = combinedCurrentA ?: 0.0
        val isRegen = curr > 0.3 && spd > 1.0
        val isCharging = curr > 0.3 && spd <= 1.0

        val refWhKm = settings.refWhPerKm.coerceIn(10.0, 90.0)
        val measuredWhKm = trip.rawWhPerKm
        val blendedWhKm = when {
            trip.distanceKm >= 1.5 && measuredWhKm > 1.0 -> measuredWhKm
            trip.distanceKm > 0.1 && measuredWhKm > 1.0 -> {
                val k0 = 0.3 * (1.0 - trip.distanceKm / 1.5)
                k0 * refWhKm + (1.0 - k0) * measuredWhKm
            }
            else -> refWhKm
        }

        val totalCapWh: Double
        val maxPackWh: Double
        when {
            b1Soc != null && b2Soc != null -> {
                totalCapWh = (w1 * (b1Soc / 100.0)) + (w2 * (b2Soc / 100.0))
                maxPackWh = w1 + w2
            }
            b1Soc != null -> {
                totalCapWh = w1 * (b1Soc / 100.0)
                maxPackWh = w1
            }
            b2Soc != null -> {
                totalCapWh = w2 * (b2Soc / 100.0)
                maxPackWh = w2
            }
            else -> {
                totalCapWh = 0.0
                maxPackWh = w1
            }
        }

        val hasSoc = b1Soc != null || b2Soc != null
        val rangeKm: Double? = if (hasSoc && blendedWhKm > 1.0) max(0.0, totalCapWh / blendedWhKm) else null

        var chargeEtaHours: Double? = null
        if (isCharging && combinedPowerW != null && combinedPowerW < -20.0) {
            val remainingWhToFull = max(0.0, maxPackWh - totalCapWh)
            chargeEtaHours = remainingWhToFull / abs(combinedPowerW)
        }

        val errMaskActive = if (fdAlive) fardriver.errorFlags else motor.errMask
        val activeErrors = kMotorErrorDefs.filter { ((errMaskActive ushr it.bit) and 1) == 1 }
        val odoKm = motor.odoKm ?: settings.odoBackupKm
        val modeIdx = esp1.modeIndex ?: if (fdAlive) fardriver.gear else motor.modeIndex
        val modeLabel = when (modeIdx) {
            0 -> "ECO"
            1 -> "URBAN"
            2 -> "SPORT"
            else -> "—"
        }

        val activeRpm = when {
            midAlive && motor.rpm != null -> motor.rpm
            fdAlive && fardriver.rpm != null -> fardriver.rpm
            else -> speedKmh?.let { (it * 51.45).roundToInt() }
        }

        return EffectiveTelemetry(
            speedKmh = speedKmh,
            rpm = activeRpm,
            throttlePct = throttlePct,
            b1SocPct = b1Soc,
            b1Vbat = b1Vbat,
            b1Ibat = b1Ibat,
            b1TempC = b1Temp,
            b1SohPct = b1Soh,
            b1SourceLabel = b1Source,
            b2Active = b2Active,
            b2SocPct = b2Soc,
            b2Vbat = b2Vbat,
            b2Ibat = b2Ibat,
            b2TempC = b2Temp,
            combinedSocPct = combinedSoc,
            combinedSohPct = combinedSoh,
            combinedPowerW = combinedPowerW,
            combinedCurrentA = combinedCurrentA,
            avgVoltageV = avgVoltageV,
            isCharging = isCharging,
            isRegen = isRegen,
            rangeKm = rangeKm,
            blendedWhPerKm = blendedWhKm,
            totalAvailableWh = totalCapWh,
            chargeEtaHours = chargeEtaHours,
            odoKm = odoKm,
            modeLabel = modeLabel,
            isPark = esp1.isPark ?: motor.isPark,
            sideStandDown = esp1Alive && esp1.sideStandDown,
            cruiseActive = esp1Alive && esp1.cruiseActive,
            reverseActive = esp1Alive && esp1.reverseActive,
            activeErrors = activeErrors
        )
    }

    fun chargingIndicator(eff: EffectiveTelemetry): ChargingIndicatorState {
        val soc = eff.combinedSocPct
        if (eff.isRegen) return ChargingIndicatorState.REGEN
        if (eff.isCharging) return ChargingIndicatorState.CHARGING
        if (soc != null && soc >= 99.5) return ChargingIndicatorState.FULL
        return ChargingIndicatorState.NOT_CHARGING
    }

    fun integrateSample(
        prevTrip: LiveTripMetrics,
        prevScore: RidingScoreState,
        eff: EffectiveTelemetry,
        nowMs: Long,
        wasMoving: Boolean
    ): IntegrateResult {
        val trip = if (prevTrip.startTimeMs == 0L) {
            prevTrip.copy(
                startTimeMs = nowMs,
                startSocPct = eff.combinedSocPct,
                lastSampleMs = nowMs
            )
        } else prevTrip

        val dtMs = if (trip.lastSampleMs > 0L) nowMs - trip.lastSampleMs else 0L
        if (dtMs <= 0L || dtMs > INTEGRATE_MAX_GAP_MS) {
            return IntegrateResult(
                trip = trip.copy(lastSampleMs = nowMs),
                score = prevScore,
                wasMoving = wasMoving
            )
        }

        val dtSec = dtMs / 1000.0
        val dtHr = dtMs / 3_600_000.0
        val spd = eff.speedKmh ?: 0.0
        val nowMoving = spd > 1.5
        val distDeltaKm = if (nowMoving) spd * dtHr else 0.0

        val p1 = if (eff.b1Vbat != null && eff.b1Ibat != null) eff.b1Vbat * eff.b1Ibat else 0.0
        val p2 = if (eff.b2Vbat != null && eff.b2Ibat != null) eff.b2Vbat * eff.b2Ibat else 0.0
        val totalI = eff.combinedCurrentA ?: 0.0
        val totalP = -(p1 + p2)

        var energyAdd = 0.0
        var ahAdd = 0.0
        var regenAdd = 0.0
        var chargeAdd = 0.0

        when {
            totalI < 0.0 -> {
                energyAdd = abs(totalP) * dtHr
                ahAdd = abs(totalI) * dtHr
            }
            totalI > 0.0 && spd > 1.0 -> regenAdd = abs(totalP) * dtHr
            totalI > 0.0 && spd <= 1.0 -> chargeAdd = abs(totalP) * dtHr
        }

        val stopInc = if (wasMoving && !nowMoving && trip.distanceKm > 0.05) 1 else 0
        val moveIncSec = if (nowMoving) max(1, dtSec.roundToInt()) else 0

        val vNow = eff.avgVoltageV
        val tNow = eff.b1TempC ?: eff.b2TempC
        val nextTrip = trip.copy(
            distanceKm = trip.distanceKm + distDeltaKm,
            energyWh = trip.energyWh + energyAdd,
            consumedAh = trip.consumedAh + ahAdd,
            regenWh = trip.regenWh + regenAdd,
            chargeWh = trip.chargeWh + chargeAdd,
            maxSpeedKmh = max(trip.maxSpeedKmh, spd),
            maxPowerW = max(trip.maxPowerW, if (totalP > 0) totalP else 0.0),
            maxRegenW = max(trip.maxRegenW, if (eff.isRegen) abs(totalP) else 0.0),
            maxCurrentA = max(trip.maxCurrentA, abs(totalI)),
            minVbat = vNow?.let { min(trip.minVbat ?: it, it) } ?: trip.minVbat,
            maxVbat = vNow?.let { max(trip.maxVbat ?: it, it) } ?: trip.maxVbat,
            maxTbatC = tNow?.let { max(trip.maxTbatC ?: it, it) } ?: trip.maxTbatC,
            movingSeconds = trip.movingSeconds + moveIncSec,
            stopCount = trip.stopCount + stopInc,
            lastSampleMs = nowMs,
            startSocPct = trip.startSocPct ?: eff.combinedSocPct
        )

        val nextScore = if (eff.speedKmh != null && (nowMoving || abs(totalP) > 50.0)) {
            prevScore.copy(
                samples = prevScore.samples + 1,
                ecoViolations = prevScore.ecoViolations + if (totalP > 2500.0) 1 else 0,
                hardBrakes = prevScore.hardBrakes + if ((prevScore.lastSpeedKmh - spd) > 15.0) 1 else 0,
                regenEvents = prevScore.regenEvents + if (totalI > 0.0 && spd > 5.0) 1 else 0,
                lastSpeedKmh = spd
            )
        } else {
            prevScore.copy(lastSpeedKmh = spd)
        }

        return IntegrateResult(trip = nextTrip, score = nextScore, wasMoving = nowMoving)
    }

    fun evaluateAlarms(
        eff: EffectiveTelemetry,
        jk: JkBmsData,
        b2: Battery2Data,
        settings: AppSettings
    ): List<AppAlert> {
        if (!settings.alarmMasterOn) return emptyList()
        val now = System.currentTimeMillis()
        val alerts = mutableListOf<AppAlert>()

        val soc = eff.combinedSocPct
        if (settings.alarmSocLowOn && soc != null && soc < settings.alarmSocThreshold) {
            alerts.add(
                AppAlert(
                    id = "soc_low",
                    title = "Baterai Lemah (${soc.roundToInt()}%)",
                    message = "SOC di bawah ${settings.alarmSocThreshold}%. Segera cari SPKLU terdekat.",
                    severity = if (soc <= 10) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                    timestampMs = now
                )
            )
        }

        if (settings.alarmChargeLimitOn && eff.isCharging && soc != null && soc >= settings.alarmChargeLimitPct) {
            alerts.add(
                AppAlert(
                    id = "charge_limit",
                    title = "Batas Pengisian Tercapai (${soc.roundToInt()}%)",
                    message = "SOC mencapai target ${settings.alarmChargeLimitPct}%. Anda dapat mencabut charger untuk umur baterai optimal.",
                    severity = AlertSeverity.INFO,
                    timestampMs = now
                )
            )
        }

        val temps = listOfNotNull(eff.b1TempC, eff.b2TempC, jk.tempMosC)
        if (temps.isNotEmpty()) {
            val maxT = temps.max()
            if (settings.alarmTempHighOn && maxT > settings.alarmTempThresholdC) {
                alerts.add(
                    AppAlert(
                        id = "temp_high",
                        title = "Suhu Baterai/MOS Tinggi (${maxT.roundToInt()}°C)",
                        message = "Melebihi ambang ${settings.alarmTempThresholdC}°C. Kurangi beban akselerasi.",
                        severity = AlertSeverity.WARNING,
                        timestampMs = now
                    )
                )
            }
        }

        val sohs = listOfNotNull(eff.b1SohPct, b2.sohPct)
        if (sohs.isNotEmpty()) {
            val minSoh = sohs.min()
            if (settings.alarmSohLowOn && minSoh < 75.0) {
                alerts.add(
                    AppAlert(
                        id = "soh_low",
                        title = "Kesehatan Baterai Menurun (${minSoh.roundToInt()}%)",
                        message = "SOH di bawah 75%. Pertimbangkan kalibrasi atau servis sel.",
                        severity = AlertSeverity.INFO,
                        timestampMs = now
                    )
                )
            }
        }

        val deltas = listOfNotNull(jk.deltaCellV, b2.deltaCellV)
        if (deltas.isNotEmpty()) {
            val maxDelta = deltas.max()
            if (settings.alarmDeltaCellOn && maxDelta > 0.080) {
                alerts.add(
                    AppAlert(
                        id = "delta_cell",
                        title = "Ketidakseimbangan Sel (${String.format(Locale.US, "%.3f", maxDelta)} V)",
                        message = "Delta sel > 80 mV. Lakukan balancing pengisian hingga penuh.",
                        severity = AlertSeverity.WARNING,
                        timestampMs = now
                    )
                )
            }
        }

        if (eff.activeErrors.isNotEmpty()) {
            alerts.add(
                AppAlert(
                    id = "motor_err",
                    title = "${eff.activeErrors.size} Error Motor Aktif",
                    message = eff.activeErrors.joinToString(", ") { it.label },
                    severity = AlertSeverity.CRITICAL,
                    timestampMs = now
                )
            )
        }

        return alerts
    }

    fun computeMaintenanceStatus(odoKm: Double?, settings: AppSettings): MaintenanceStatus? {
        if (settings.maintLastOdoKm <= 0 && (odoKm ?: 0.0) <= 0) return null
        val cur = odoKm ?: settings.odoBackupKm
        val interval = max(100.0, settings.maintIntervalKm)
        val next = settings.maintLastOdoKm + interval
        val remaining = max(0.0, next - cur)
        val overdue = max(0.0, cur - next)
        val pct = ((cur - settings.maintLastOdoKm) / interval).coerceIn(0.0, 1.0)
        val level = when {
            pct >= 1.0 -> MaintHealthLevel.DUE
            pct >= 0.85 -> MaintHealthLevel.WARN
            else -> MaintHealthLevel.OK
        }
        return MaintenanceStatus(
            lastServiceOdoKm = settings.maintLastOdoKm,
            intervalKm = interval,
            nextServiceOdoKm = next,
            remainingKm = remaining,
            overdueKm = overdue,
            progressPct = pct,
            level = level
        )
    }

    fun computeFuelSavings(totalKm: Double, totalEnergyWh: Double): FuelSavingsSummary {
        val petrolLiters = totalKm / 40.0
        val petrolCost = (petrolLiters * 10_000.0).roundToInt()
        val elecKwh = totalEnergyWh / 1000.0
        val elecCost = (elecKwh * 1447.0).roundToInt()
        val petrolCo2Kg = petrolLiters * 2.31
        val gridCo2Kg = elecKwh * 0.724
        return FuelSavingsSummary(
            totalKm = totalKm,
            petrolCostRp = petrolCost,
            electricityCostRp = elecCost,
            netSavingsRp = max(0, petrolCost - elecCost),
            co2SavedKg = max(0.0, petrolCo2Kg - gridCo2Kg)
        )
    }

    fun formatAtNavText(raw: String): String {
        val ascii = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\x20-\\x7E]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (ascii.length > 20) ascii.substring(0, 20).trim() else ascii
    }

    fun buildAtNavSlots(
        eff: EffectiveTelemetry,
        trip: LiveTripMetrics,
        roadName: String,
        areaName: String,
        weatherMood: String,
        slots: AtNavSlotConfig,
        isNavigating: Boolean = false,
        navStepInstruction: String = "",
        distToNextStepM: Double = 0.0,
        remainingDistKm: Double = 0.0,
        etaMin: Double = 0.0
    ): List<String> {
        val out = mutableListOf<String>()
        if (isNavigating && navStepInstruction.isNotBlank()) {
            val distStr = if (distToNextStepM >= 1000.0) {
                "${String.format(Locale.US, "%.1f", distToNextStepM / 1000.0)}k"
            } else {
                "${distToNextStepM.roundToInt().coerceAtLeast(0)}m"
            }
            val turnLine = formatAtNavText("$distStr $navStepInstruction")
            if (turnLine.isNotEmpty()) out.add(turnLine)
            if (remainingDistKm > 0.0 || etaMin > 0.0) {
                val etaLine = formatAtNavText(
                    "ETA ${etaMin.roundToInt().coerceAtLeast(1)}m ${String.format(Locale.US, "%.1f", remainingDistKm)}km"
                )
                if (etaLine.isNotEmpty()) out.add(etaLine)
            }
        }
        if (slots.showRange) out.add(if (eff.rangeKm != null) "RNG ${String.format(Locale.US, "%.1f", eff.rangeKm)} km" else "RNG -- km")
        if (slots.showTrip) out.add("TRP ${String.format(Locale.US, "%.1f", trip.distanceKm)} km")
        if (slots.showEnergy) out.add("ENG ${trip.energyWh.roundToInt()} Wh")
        if (slots.showEfficiency) out.add("EFF ${eff.blendedWhPerKm.roundToInt()}Wh/km")
        if (slots.showPower && eff.combinedPowerW != null) {
            out.add("PWR ${eff.combinedPowerW.roundToInt()} W")
        }
        if (slots.showCo2) {
            val savedKg = (trip.distanceKm / 40.0 * 2.31) - (trip.energyWh / 1000.0 * 0.724)
            out.add("CO2 -${String.format(Locale.US, "%.2f", max(0.0, savedKg))}kg")
        }
        if (slots.showLocation && (roadName.isNotBlank() || areaName.isNotBlank())) {
            val loc = listOf(roadName, areaName).filter { it.isNotBlank() }.joinToString(", ")
            out.add(formatAtNavText(loc))
        }
        if (slots.showWeather && weatherMood.isNotBlank()) {
            out.add(formatAtNavText(weatherMood))
        }
        return out
    }

    fun computePersonalRecords(trips: List<TripRecord>): PersonalRecords {
        if (trips.isEmpty()) return PersonalRecords()
        val longest = trips.maxOf { it.distanceKm }
        val topSpd = trips.maxOf { it.maxSpeedKmh }
        val topRegen = trips.maxOf { it.regenWh }
        val validEff = trips.filter { it.distanceKm >= 0.5 && it.energyWh > 5.0 && !it.isPartial }
        val bestEff = validEff.minOfOrNull { it.whPerKm }
        val bestScore = trips.mapNotNull { it.ridingScore }.maxOrNull()
        return PersonalRecords(
            longestTripKm = longest,
            topSpeedKmh = topSpd,
            highestRegenWh = topRegen,
            bestWhPerKm = bestEff,
            bestScore = bestScore
        )
    }

    fun computeEfficiencyTrend(trips: List<TripRecord>): EfficiencyTrend? {
        val valid = trips.filter { it.distanceKm >= 0.3 && it.energyWh > 2.0 && !it.isPartial }
        if (valid.size < 4) return null
        val recent = valid.take(3).map { it.whPerKm }.average()
        val prev = valid.drop(3).take(3).map { it.whPerKm }.average()
        if (prev <= 1.0) return null
        val delta = ((recent - prev) / prev) * 100.0
        return EfficiencyTrend(recentAvgWhKm = recent, prevAvgWhKm = prev, deltaPct = delta)
    }

    fun computeDailyChallenge(trips: List<TripRecord>, nowMs: Long = System.currentTimeMillis()): DailyChallenge {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dayStart = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todays = trips.filter { it.endTimeMs >= dayStart }
        val daySeed = cal.get(Calendar.DAY_OF_YEAR) % 3
        return when (daySeed) {
            0 -> {
                val km = todays.sumOf { it.distanceKm }
                DailyChallenge(
                    title = "Target Jarak Harian (10 km)",
                    description = "${String.format(Locale.US, "%.1f", km)} / 10.0 km ditempuh hari ini",
                    progress = (km / 10.0).coerceIn(0.0, 1.0),
                    completed = km >= 10.0
                )
            }
            1 -> {
                val regen = todays.sumOf { it.regenWh }
                DailyChallenge(
                    title = "Pemburu Regen (+15 Wh)",
                    description = "${regen.roundToInt()} / 15 Wh energi dipulihkan hari ini",
                    progress = (regen / 15.0).coerceIn(0.0, 1.0),
                    completed = regen >= 15.0
                )
            }
            else -> {
                val best = todays.mapNotNull { it.ridingScore }.maxOrNull() ?: 0
                DailyChallenge(
                    title = "Pengendara Eco (Skor >= 85)",
                    description = if (best > 0) "Skor terbaik hari ini: $best / 85" else "Catat 1 trip dengan Skor >= 85",
                    progress = (best / 85.0).coerceIn(0.0, 1.0),
                    completed = best >= 85
                )
            }
        }
    }

    fun computeIdleDrainPct(
        lastParkSocPct: Double?,
        lastParkTsMs: Long,
        currentSocPct: Double?,
        nowMs: Long = System.currentTimeMillis()
    ): Double? {
        if (lastParkSocPct == null || currentSocPct == null || lastParkTsMs <= 0L) return null
        val elapsedMs = nowMs - lastParkTsMs
        if (elapsedMs < 10 * 60_000L) return null
        val drop = lastParkSocPct - currentSocPct
        return if (drop in 0.8..35.0) drop else null
    }

    fun summarizeChargingLogs(
        logs: List<ChargingLogEntry>,
        tariffRpPerKwh: Double = 1447.0
    ): ChargingSummary {
        if (logs.isEmpty()) return ChargingSummary()
        val totalWh = logs.sumOf { max(0.0, it.energyAddedWh) }
        val totalKwh = totalWh / 1000.0
        val totalMin = logs.sumOf { max(0, it.durationMin) }
        val avgPower = if (totalMin > 0) {
            totalWh / (totalMin / 60.0)
        } else {
            logs.map { it.avgPowerW }.filter { it > 0.0 }.let { list ->
                if (list.isEmpty()) 0.0 else list.average()
            }
        }
        return ChargingSummary(
            sessionCount = logs.size,
            totalEnergyKwh = totalKwh,
            totalDurationMin = totalMin,
            estimatedCostRp = (totalKwh * tariffRpPerKwh).roundToInt(),
            avgPowerW = avgPower
        )
    }

    fun buildTripReplayAnalysis(trip: TripRecord): TripReplayAnalysis {
        val samples = trip.samples
        val alts = samples.mapNotNull { it.altM }
        var elevGain = 0.0
        if (alts.size >= 2) {
            var prevAlt = alts.first()
            for (i in 1 until alts.size) {
                val delta = alts[i] - prevAlt
                if (delta > 0.8) {
                    elevGain += delta
                    prevAlt = alts[i]
                } else if (delta < -0.8) {
                    prevAlt = alts[i]
                }
            }
        }
        val posSamples = samples.filter { it.powerW > 0.0 }
        val avgPower = if (posSamples.isNotEmpty()) posSamples.map { it.powerW }.average() else 0.0
        val peakPower = max(trip.maxPowerW, samples.maxOfOrNull { it.powerW } ?: 0.0)
        val socSamples = samples.filter { it.socPct in 1.0..100.0 }
        val socDrop = if (socSamples.size >= 2) {
            (socSamples.first().socPct - socSamples.last().socPct).takeIf { abs(it) >= 0.1 }
        } else null

        val gpsSamples = samples.mapIndexedNotNull { idx, pt ->
            val lat = pt.lat
            val lng = pt.lng
            if (lat != null && lng != null && (abs(lat) > 0.001 || abs(lng) > 0.001)) {
                Triple(idx, lat, lng)
            } else null
        }

        val rawCoords: List<Pair<Double, Double>> = when {
            gpsSamples.size >= 2 -> gpsSamples.map { it.second to it.third }
            trip.pathPoints.size >= 2 -> trip.pathPoints.map { it.lat to it.lng }
            else -> emptyList()
        }

        if (rawCoords.size < 2) {
            return TripReplayAnalysis(
                minAltM = alts.minOrNull(),
                maxAltM = alts.maxOrNull(),
                elevGainM = elevGain,
                avgPowerW = avgPower,
                peakPowerW = peakPower,
                socDropPct = socDrop
            )
        }

        val avgLat = rawCoords.map { it.first }.average()
        val cosLat = cos(avgLat * PI / 180.0).coerceAtLeast(0.15)
        val proj = rawCoords.map { (lat, lng) -> (lng * cosLat) to lat }
        val minX = proj.minOf { it.first }
        val maxX = proj.maxOf { it.first }
        val minY = proj.minOf { it.second }
        val maxY = proj.maxOf { it.second }
        val spanX = (maxX - minX).coerceAtLeast(1e-6)
        val spanY = (maxY - minY).coerceAtLeast(1e-6)
        val span = max(spanX, spanY)
        val padX = (1.0 - spanX / span) / 2.0
        val padY = (1.0 - spanY / span) / 2.0

        fun norm(p: Pair<Double, Double>): Pair<Float, Float> {
            val nx = (padX + (p.first - minX) / span).toFloat().coerceIn(0f, 1f)
            // Latitude increases upward, canvas Y increases downward
            val ny = (1.0 - (padY + (p.second - minY) / span)).toFloat().coerceIn(0f, 1f)
            return nx to ny
        }

        val normPts = proj.map(::norm)
        val segments = mutableListOf<TripTrackSegment>()
        if (gpsSamples.size >= 2) {
            for (i in 0 until normPts.lastIndex) {
                val p0 = normPts[i]
                val p1 = normPts[i + 1]
                val sIdx = gpsSamples[i + 1].first
                val sample = samples[sIdx]
                segments.add(
                    TripTrackSegment(
                        x0 = p0.first,
                        y0 = p0.second,
                        x1 = p1.first,
                        y1 = p1.second,
                        speedKmh = sample.speedKmh,
                        powerW = sample.powerW,
                        isRegen = sample.powerW < -30.0 || sample.currentA > 0.4,
                        sampleIndex = sIdx
                    )
                )
            }
        } else {
            val totalSeg = normPts.lastIndex
            for (i in 0 until totalSeg) {
                val p0 = normPts[i]
                val p1 = normPts[i + 1]
                val mappedIdx = if (samples.isNotEmpty()) {
                    ((i.toDouble() / totalSeg) * samples.lastIndex).roundToInt().coerceIn(0, samples.lastIndex)
                } else null
                val sample = mappedIdx?.let { samples[it] }
                segments.add(
                    TripTrackSegment(
                        x0 = p0.first,
                        y0 = p0.second,
                        x1 = p1.first,
                        y1 = p1.second,
                        speedKmh = sample?.speedKmh ?: trip.avgSpeedKmh,
                        powerW = sample?.powerW ?: avgPower,
                        isRegen = sample != null && (sample.powerW < -30.0 || sample.currentA > 0.4),
                        sampleIndex = mappedIdx
                    )
                )
            }
        }

        val samplePositions = if (samples.isNotEmpty()) {
            val gpsPosByIdx = gpsSamples.mapIndexed { idxPos, triple -> triple.first to normPts[idxPos] }.toMap()
            samples.indices.map { idx ->
                gpsPosByIdx[idx] ?: run {
                    val frac = if (samples.size > 1) idx.toDouble() / samples.lastIndex else 0.0
                    val ptIdx = (frac * normPts.lastIndex).roundToInt().coerceIn(0, normPts.lastIndex)
                    normPts[ptIdx]
                }
            }
        } else normPts

        return TripReplayAnalysis(
            segments = segments,
            samplePositions = samplePositions,
            minAltM = alts.minOrNull(),
            maxAltM = alts.maxOrNull(),
            elevGainM = elevGain,
            avgPowerW = avgPower,
            peakPowerW = peakPower,
            socDropPct = socDrop
        )
    }

    fun updateSprintTimer(
        prev: SprintTimerState,
        speedKmh: Double?,
        powerW: Double?,
        nowMs: Long,
        targetSpeedKmh: Double = 50.0
    ): SprintTimerState {
        val spd = speedKmh ?: 0.0
        val pwr = max(0.0, powerW ?: 0.0)
        return when (prev.phase) {
            SprintPhase.IDLE -> {
                if (spd <= 2.5) {
                    prev.copy(phase = SprintPhase.ARMED, startTimeMs = 0L, elapsedMs = 0L, peakAccelPowerW = 0.0)
                } else {
                    prev
                }
            }
            SprintPhase.ARMED -> {
                when {
                    spd <= 2.5 -> prev
                    spd >= targetSpeedKmh -> prev.copy(phase = SprintPhase.IDLE, startTimeMs = 0L, elapsedMs = 0L)
                    else -> prev.copy(
                        phase = SprintPhase.RUNNING,
                        startTimeMs = nowMs,
                        elapsedMs = 0L,
                        peakAccelPowerW = pwr
                    )
                }
            }
            SprintPhase.RUNNING -> {
                if (spd <= 2.5) {
                    prev.copy(phase = SprintPhase.ARMED, startTimeMs = 0L, elapsedMs = 0L, peakAccelPowerW = 0.0)
                } else {
                    val elapsed = (nowMs - prev.startTimeMs).coerceAtLeast(0L)
                    val peak = max(prev.peakAccelPowerW, pwr)
                    when {
                        elapsed > 45_000L -> prev.copy(
                            phase = SprintPhase.IDLE,
                            startTimeMs = 0L,
                            elapsedMs = 0L
                        )
                        spd >= targetSpeedKmh -> {
                            if (elapsed >= 500L) {
                                val nextBest = prev.bestZeroTo50Ms?.let { min(it, elapsed) } ?: elapsed
                                prev.copy(
                                    phase = SprintPhase.COMPLETED,
                                    elapsedMs = elapsed,
                                    lastZeroTo50Ms = elapsed,
                                    bestZeroTo50Ms = nextBest,
                                    peakAccelPowerW = peak
                                )
                            } else {
                                prev.copy(phase = SprintPhase.IDLE, startTimeMs = 0L, elapsedMs = 0L)
                            }
                        }
                        else -> prev.copy(elapsedMs = elapsed, peakAccelPowerW = peak)
                    }
                }
            }
            SprintPhase.COMPLETED -> {
                if (spd <= 2.5) {
                    prev.copy(phase = SprintPhase.ARMED, startTimeMs = 0L, elapsedMs = 0L)
                } else {
                    prev
                }
            }
        }
    }
}

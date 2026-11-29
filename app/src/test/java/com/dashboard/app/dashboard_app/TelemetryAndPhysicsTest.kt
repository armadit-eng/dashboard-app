package com.dashboard.app.dashboard_app

import com.dashboard.app.dashboard_app.engine.OfflinePlaceEntry
import com.dashboard.app.dashboard_app.engine.OfflineRoadClass
import com.dashboard.app.dashboard_app.engine.OfflineRoutingGraph
import com.dashboard.app.dashboard_app.engine.OsmWayInput
import com.dashboard.app.dashboard_app.engine.RoutePhysics
import com.dashboard.app.dashboard_app.engine.TelemetryEngine
import com.dashboard.app.dashboard_app.model.AppSettings
import com.dashboard.app.dashboard_app.model.Battery2Data
import com.dashboard.app.dashboard_app.model.BmsProtocol
import com.dashboard.app.dashboard_app.model.ChargingLogEntry
import com.dashboard.app.dashboard_app.model.ConnectionStateX
import com.dashboard.app.dashboard_app.model.ControllerProtocol
import com.dashboard.app.dashboard_app.model.Esp32Data
import com.dashboard.app.dashboard_app.model.FardriverData
import com.dashboard.app.dashboard_app.model.GeoPointX
import com.dashboard.app.dashboard_app.model.JkBmsData
import com.dashboard.app.dashboard_app.model.LiveTripMetrics
import com.dashboard.app.dashboard_app.model.MapStyleOption
import com.dashboard.app.dashboard_app.model.MotorData
import com.dashboard.app.dashboard_app.model.PlannedStop
import com.dashboard.app.dashboard_app.model.RidingScoreState
import com.dashboard.app.dashboard_app.model.SprintPhase
import com.dashboard.app.dashboard_app.model.SprintTimerState
import com.dashboard.app.dashboard_app.model.TelemetryPoint
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.service.AppUpdateService
import com.dashboard.app.dashboard_app.service.RemoteApisService
import com.dashboard.app.dashboard_app.service.SpkluImportParser
import com.dashboard.app.dashboard_app.service.TileCacheService
import android.view.Surface
import androidx.compose.ui.geometry.Offset
import com.dashboard.app.dashboard_app.hardware.MotovlogMediaHelper
import com.dashboard.app.dashboard_app.ui.components.MapRangeMath
import com.dashboard.app.dashboard_app.ui.components.NfsRadarMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class TelemetryAndPhysicsTest {

    @Test
    fun parsesMotorAtLinesAndIgnoresCorruptOdo() {
        var m = MotorData()
        m = TelemetryEngine.parseMotorAtLine("+SPD=48.5", m)!!
        m = TelemetryEngine.parseMotorAtLine("+VBAT=73.4", m)!!
        m = TelemetryEngine.parseMotorAtLine("+IBAT=-12.0", m)!!
        m = TelemetryEngine.parseMotorAtLine("+ERR=0x09", m)!!
        m = TelemetryEngine.parseMotorAtLine("AT+TINV:38.5 °C", m)!!
        m = TelemetryEngine.parseMotorAtLine("+TMOT=46.2 C", m)!!
        m = TelemetryEngine.parseMotorAtLine("+TBAT=\"33.1\"", m)!!
        m = TelemetryEngine.parseMotorAtLine("AT+TIME=\"0915\"", m)!!
        m = TelemetryEngine.parseMotorAtLine("+RPM=1840", m)!!

        assertEquals(48.5, m.speedKmh!!, 0.001)
        assertEquals(73.4, m.vbat!!, 0.001)
        assertEquals(-12.0, m.ibat!!, 0.001)
        assertEquals(9, m.errMask)
        assertEquals(38.5, m.tempInverterC!!, 0.001)
        assertEquals(46.2, m.tempMotorC!!, 0.001)
        assertEquals(33.1, m.tempBatteryC!!, 0.001)
        assertEquals("0915", m.timeStr)
        assertEquals(1840, m.rpm)

        var backedUpOdo: Double? = null
        m = TelemetryEngine.parseMotorAtLine(
            "+ODO=1250",
            m,
            onValidOdo = { backedUpOdo = it }
        )!!
        assertEquals(1250.0, backedUpOdo!!, 0.001)

        var corruptMsg: String? = null
        m = TelemetryEngine.parseMotorAtLine(
            "+ODO=410000",
            m,
            onCorruptOdo = { corruptMsg = it }
        )!!
        assertEquals(1250.0, m.odoKm!!, 0.001)
        assertNotNull(corruptMsg)
    }

    @Test
    fun parsesMotorCbatVariants() {
        var m = MotorData()
        m = TelemetryEngine.parseMotorAtLine("+CBAT=42", m)!!
        assertEquals(42, m.cbatCycles)
        m = TelemetryEngine.parseMotorAtLine("AT+CBAT=\"105\"", m)!!
        assertEquals(105, m.cbatCycles)
        m = TelemetryEngine.parseMotorAtLine("AT+CBAT?+CBAT=77", m)!!
        assertEquals(77, m.cbatCycles)
        m = TelemetryEngine.parseMotorAtLine("+CBAT: 18 cycles", m)!!
        assertEquals(18, m.cbatCycles)
    }

    @Test
    fun buildsAndParsesJkBms300ByteFrame() {
        val cmd = TelemetryEngine.buildJkCommandFrame(0x96)
        assertEquals(20, cmd.size)
        assertEquals(0xAA.toByte(), cmd[0])
        assertEquals(0x55.toByte(), cmd[1])
        assertEquals(0x90.toByte(), cmd[2])
        assertEquals(0xEB.toByte(), cmd[3])

        fun writeU32Le(buf: ByteArray, off: Int, value: Long) {
            buf[off] = (value and 0xFF).toByte()
            buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[off + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        fun writeI16Le(buf: ByteArray, off: Int, value: Int) {
            buf[off] = (value and 0xFF).toByte()
            buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        fun finalizeFrame(buf: ByteArray) {
            var crc = 0
            for (i in 0 until 299) crc += buf[i].toInt() and 0xFF
            buf[299] = (crc and 0xFF).toByte()
        }

        // 1. 24S frame (offset = 0, offset2 = 0)
        val frame24 = ByteArray(300)
        frame24[0] = 0x55.toByte()
        frame24[1] = 0xAA.toByte()
        frame24[2] = 0xEB.toByte()
        frame24[3] = 0x90.toByte()
        frame24[4] = 0x02.toByte()
        for (i in 0 until 20) {
            writeI16Le(frame24, 6 + i * 2, 3800)
        }
        writeU32Le(frame24, 118, 76_000L) // vpack 76.0V
        writeU32Le(frame24, 126, (-12_500L) and 0xFFFFFFFFL) // -12.5A
        writeI16Le(frame24, 130, 315) // temp1 31.5C
        writeI16Le(frame24, 132, 322) // temp2 32.2C
        writeI16Le(frame24, 134, 386) // tempMos 38.6C (offset=0 -> 134)
        frame24[140] = 1
        frame24[141] = 82
        writeU32Le(frame24, 142, 24_600L) // 24.6 Ah remain
        writeU32Le(frame24, 146, 30_000L) // 30.0 Ah cap
        writeU32Le(frame24, 150, 57L) // 57 cycles
        frame24[158] = 98 // SOH 98%
        finalizeFrame(frame24)

        val p24 = TelemetryEngine.parseJkBms300ByteFrame(frame24)
        assertNotNull(p24)
        assertEquals(20, p24!!.cellCount)
        assertEquals(76.0, p24.vpack!!, 0.01)
        assertEquals(-12.5, p24.ibat!!, 0.01)
        assertEquals(31.5, p24.temp1C!!, 0.05)
        assertEquals(32.2, p24.temp2C!!, 0.05)
        assertEquals(38.6, p24.tempMosC!!, 0.05)
        assertEquals(1, p24.balanceStatus)
        assertEquals(82.0, p24.socPct!!, 0.01)
        assertEquals(24.6, p24.remainAh!!, 0.01)
        assertEquals(30.0, p24.capacityAh!!, 0.01)
        assertEquals(57, p24.cycles)
        assertEquals(98.0, p24.sohPct!!, 0.01)

        // 2. 32S / HW v11 frame (offset = 16, offset2 = 32)
        val frame32 = ByteArray(300)
        frame32[0] = 0x55.toByte()
        frame32[1] = 0xAA.toByte()
        frame32[2] = 0xEB.toByte()
        frame32[3] = 0x90.toByte()
        frame32[4] = 0x02.toByte()
        for (i in 0 until 21) {
            writeI16Le(frame32, 6 + i * 2, 3650)
        }
        val off2 = 32
        writeI16Le(frame32, 112 + off2, 412) // tempMos 41.2C (offset=16 -> 112+32)
        writeU32Le(frame32, 118 + off2, 76_650L) // vpack 76.65V
        writeU32Le(frame32, 126 + off2, (-8_400L) and 0xFFFFFFFFL) // -8.4A
        writeI16Le(frame32, 130 + off2, 294) // temp1 29.4C
        writeI16Le(frame32, 132 + off2, 301) // temp2 30.1C
        frame32[140 + off2] = 2 // discharging balance
        frame32[141 + off2] = 64 // SOC 64%
        writeU32Le(frame32, 142 + off2, 19_200L)
        writeU32Le(frame32, 146 + off2, 30_000L)
        writeU32Le(frame32, 150 + off2, 128L) // 128 cycles
        frame32[158 + off2] = 94 // SOH 94%
        finalizeFrame(frame32)

        val p32 = TelemetryEngine.parseJkBms300ByteFrame(frame32)
        assertNotNull(p32)
        assertEquals(21, p32!!.cellCount)
        assertEquals(76.65, p32.vpack!!, 0.01)
        assertEquals(-8.4, p32.ibat!!, 0.01)
        assertEquals(29.4, p32.temp1C!!, 0.05)
        assertEquals(30.1, p32.temp2C!!, 0.05)
        assertEquals(41.2, p32.tempMosC!!, 0.05)
        assertEquals(2, p32.balanceStatus)
        assertEquals(64.0, p32.socPct!!, 0.01)
        assertEquals(128, p32.cycles)
        assertEquals(94.0, p32.sohPct!!, 0.01)
    }

    @Test
    fun keepsMidBatteryAndJkBmsStrictlySeparatedInComputeEffective() {
        val now = 1_700_000_000_000L
        val motor = MotorData(
            vbat = 73.0,
            ibat = -10.0,
            socPct = 75.0,
            sohPct = 95.0,
            tempBatteryC = 34.0,
            cbatCycles = 41,
            lastUpdatedMs = now
        )
        // JK-BMS connected with sohPct = null, temp1C = 29.0
        val jk = JkBmsData(
            vpack = 74.2,
            ibat = -9.5,
            socPct = 81.0,
            sohPct = null,
            temp1C = 29.0,
            cycles = 12,
            lastUpdatedMs = now
        )
        val effJk = TelemetryEngine.computeEffective(
            motor = motor,
            motorState = ConnectionStateX.CONNECTED,
            jk = jk,
            jkState = ConnectionStateX.CONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(),
            esp2State = ConnectionStateX.DISCONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = AppSettings(batteryPriorityId = "jikong"),
            nowMs = now
        )
        assertEquals("JK-BMS", effJk.b1SourceLabel)
        assertEquals(81.0, effJk.b1SocPct!!, 0.01)
        assertEquals(74.2, effJk.b1Vbat!!, 0.01)
        assertEquals(29.0, effJk.b1TempC!!, 0.01)
        assertNull(effJk.b1SohPct) // Must NOT fall back to Motor MID's 95.0%
    }

    @Test
    fun mergesDualBatteryWeightedSocAndIntegratesEnergy() {
        val now = 1_700_000_000_000L
        val settings = AppSettings(
            b1NominalV = 72.0,
            b1CapacityAh = 20.0,
            b2NominalV = 72.0,
            b2CapacityAh = 20.0
        )
        val eff = TelemetryEngine.computeEffective(
            motor = MotorData(
                speedKmh = 36.0,
                vbat = 72.0,
                ibat = -10.0,
                socPct = 80.0,
                lastUpdatedMs = now
            ),
            motorState = ConnectionStateX.CONNECTED,
            jk = JkBmsData(),
            jkState = ConnectionStateX.DISCONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(
                vbat = 72.0,
                ibat = -10.0,
                socPct = 60.0,
                lastUpdatedMs = now
            ),
            esp2State = ConnectionStateX.CONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = settings,
            nowMs = now
        )

        assertEquals(70.0, eff.combinedSocPct!!, 0.1)
        assertEquals(1440.0, eff.combinedPowerW!!, 0.1)

        val res = TelemetryEngine.integrateSample(
            prevTrip = LiveTripMetrics(
                startTimeMs = now - 1000L,
                lastSampleMs = now - 1000L
            ),
            prevScore = RidingScoreState(),
            eff = eff,
            nowMs = now,
            wasMoving = false
        )
        assertEquals(0.01, res.trip.distanceKm, 0.001)
        assertEquals(0.4, res.trip.energyWh, 0.02)
        assertTrue(res.wasMoving)
    }

    @Test
    fun rangeIsNullWithoutBatteryDataAndPositiveWithIt() {
        val now = 1_700_000_000_000L
        fun eff(motor: MotorData, state: ConnectionStateX) = TelemetryEngine.computeEffective(
            motor = motor,
            motorState = state,
            jk = JkBmsData(),
            jkState = ConnectionStateX.DISCONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(),
            esp2State = ConnectionStateX.DISCONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = AppSettings(),
            nowMs = now
        )

        assertNull(eff(MotorData(), ConnectionStateX.DISCONNECTED).rangeKm)

        val withSoc = eff(MotorData(socPct = 80.0, vbat = 72.0, lastUpdatedMs = now), ConnectionStateX.CONNECTED)
        assertTrue((withSoc.rangeKm ?: 0.0) > 0.0)
    }

    @Test
    fun parsesGoogleMapsCoordsAndComputesElevationEnergy() {
        val gp = RoutePhysics.parseCoordinatesOrGoogleMapsUrl(
            "https://maps.google.com/?q=@-6.917464,107.619125,15z"
        )
        assertNotNull(gp)
        assertEquals(-6.917464, gp!!.lat, 0.0001)
        assertEquals(107.619125, gp.lng, 0.0001)

        val res = RoutePhysics.buildElevationAndEnergy(
            sampledPoints = listOf(
                GeoPointX(-6.917, 107.619),
                GeoPointX(-6.907, 107.619),
                GeoPointX(-6.897, 107.619)
            ),
            elevations = listOf(700.0, 760.0, 720.0),
            totalDistanceKm = 2.2,
            durationMin = 6.0,
            bikeKg = 95.0,
            riderKg = 70.0,
            loadKg = 5.0,
            calFactor = 1.0,
            totalPackWh = 1440.0,
            currentSocPct = 80.0
        )
        assertEquals(3, res.samples.size)
        assertEquals(60.0, res.estimate.totalAscentM, 0.1)
        assertEquals(40.0, res.estimate.totalDescentM, 0.1)
        assertTrue(res.estimate.socAtArrivalPct!! < 80.0)
    }

    @Test
    fun computesPersonalRecordsEfficiencyTrendAndIdleDrain() {
        val baseTs = 1_700_000_000_000L
        val trips = (0 until 6).map { i ->
            val eWh = if (i < 3) 220.0 else 300.0
            TripRecord(
                id = "t_$i",
                startTimeMs = baseTs - i * 3600_000L,
                endTimeMs = baseTs - i * 3600_000L + 600_000L,
                distanceKm = 10.0,
                energyWh = eWh,
                regenWh = (i + 1) * 5.0,
                maxSpeedKmh = 50.0 + i * 3.0,
                avgSpeedKmh = 35.0,
                maxPowerW = 2400.0,
                ridingScore = 80 + i
            )
        }
        val pr = TelemetryEngine.computePersonalRecords(trips)
        assertEquals(10.0, pr.longestTripKm, 0.01)
        assertEquals(65.0, pr.topSpeedKmh, 0.01)
        assertEquals(30.0, pr.highestRegenWh, 0.01)
        assertEquals(22.0, pr.bestWhPerKm!!, 0.01)
        assertEquals(85, pr.bestScore)

        val trend = TelemetryEngine.computeEfficiencyTrend(trips)
        assertNotNull(trend)
        assertTrue(trend!!.deltaPct < -15.0)

        val drain = TelemetryEngine.computeIdleDrainPct(80.0, baseTs - 3600_000L, 77.5, baseTs)
        assertEquals(2.5, drain!!, 0.01)
        assertNull(TelemetryEngine.computeIdleDrainPct(80.0, baseTs - 60_000L, 77.0, baseTs))
    }

    @Test
    fun resolvesCartoTileKeyAndDetectsShortUrls() {
        val noKey = TileCacheService.resolveTileUrl(MapStyleOption.DARK_CARTO.tileUrlTemplate, 15, 100, 200, "")
        assertFalse(noKey.contains("?key="))
        assertTrue(noKey.contains("/rastertiles/dark_all/"))
        val withKey = TileCacheService.resolveTileUrl(MapStyleOption.CARTO_VOYAGER.tileUrlTemplate, 15, 100, 200, " ?key=test_carto_key ")
        assertTrue(withKey.endsWith("?key=test_carto_key"))
        assertEquals(MapStyleOption.OSM_STANDARD, AppSettings().let { MapStyleOption.fromId(it.mapStyleId) })
        assertTrue(MapStyleOption.DARK_OSM.isDarkBase)
        assertTrue(MapStyleOption.DARK_OSM.applyDarkFilter)
        assertFalse(MapStyleOption.DARK_OSM.usesCartoKey)

        assertTrue(RemoteApisService.isMapsShortUrl("https://maps.app.goo.gl/AbCd123"))
        assertFalse(RemoteApisService.isMapsShortUrl("Jl. Sudirman Jakarta"))
    }

    @Test
    fun analyzesHillSegmentsAndWeatherHelpers() {
        assertEquals("Utara", RoutePhysics.windDirText(0.0))
        assertEquals("Barat", RoutePhysics.windDirText(270.0))
        assertEquals("curam", RoutePhysics.gradeLabel(8.2))
        assertEquals("sedang", RoutePhysics.gradeLabel(-5.5))

        val points = (0..12).map { i ->
            GeoPointX(-7.0 + i * 0.0022, 111.0)
        }
        val elevs = listOf(100.0, 102.0, 112.0, 126.0, 142.0, 158.0, 160.0, 158.0, 145.0, 130.0, 116.0, 115.0, 115.0)
        val res = RoutePhysics.buildElevationAndEnergy(
            sampledPoints = points,
            elevations = elevs,
            totalDistanceKm = 3.0,
            durationMin = 8.0,
            bikeKg = 95.0,
            riderKg = 70.0,
            loadKg = 5.0,
            calFactor = 1.0,
            totalPackWh = 1440.0,
            currentSocPct = 80.0
        )
        val hills = RoutePhysics.analyzeHillSegments(
            samples = res.samples,
            bikeKg = 95.0,
            riderKg = 70.0,
            loadKg = 5.0,
            calFactor = 1.0,
            totalPackWh = 1440.0
        )
        assertTrue(hills.any { it.isUphill && it.notable })
        assertTrue(hills.any { !it.isUphill && it.notable })
        val climb = hills.first { it.isUphill && it.notable }
        assertTrue(climb.dWh > 0.0)
        assertTrue(climb.gainM > 20.0)
        val descent = hills.first { !it.isUphill && it.notable }
        assertTrue(descent.dWh < 0.0)
    }

    @Test
    fun parsesSpkluImportsAcrossKmlGpxGeoJsonAndCsv() {
        val kml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml><Document><name>Charger Molis Jateng</name>
              <Placemark>
                <name>SPLU Balai Kota</name>
                <description><![CDATA[Colokan Schuko 16A<br/>Gratis parkir]]></description>
                <Point><coordinates>111.01234,-7.34567,0</coordinates></Point>
              </Placemark>
            </Document></kml>
        """.trimIndent()
        val kmlRes = SpkluImportParser.parseKml(kml)
        assertEquals(1, kmlRes.size)
        assertEquals("SPLU Balai Kota", kmlRes.first().name)
        assertEquals(-7.34567, kmlRes.first().lat, 0.0001)
        assertEquals(111.01234, kmlRes.first().lng, 0.0001)
        assertTrue(kmlRes.first().isMolisFriendly)

        val gpx = """
            <gpx><wpt lat="-6.917" lon="107.619"><name>Swap Oyika Bandung</name><desc>24 jam</desc></wpt></gpx>
        """.trimIndent()
        val gpxRes = SpkluImportParser.parseGpx(gpx)
        assertEquals(1, gpxRes.size)
        assertTrue(gpxRes.first().isMolisFriendly)
        assertEquals("Swap Baterai / SPBKLU", gpxRes.first().socketType)

        val geoJson = """
            {"type":"FeatureCollection","features":[
              {"type":"Feature","geometry":{"type":"Point","coordinates":[106.827,-6.175]},
               "properties":{"name":"SPKLU Monas","powerKw":22,"socket":"Type 2 AC"}}
            ]}
        """.trimIndent()
        val jsonRes = SpkluImportParser.parseJsonOrGeoJson(geoJson)
        assertEquals(1, jsonRes.size)
        assertEquals(22.0, jsonRes.first().powerKw!!, 0.01)
        assertFalse(jsonRes.first().isMolisFriendly)

        val csv = """
            Title,URL,Note
            Warung Molis Solo,"https://www.google.com/maps?q=-7.56,110.82",Colokan Schuko aman
            SPLU Stasiun,https://maps.google.com/?q=-7.57,110.83,24 jam
        """.trimIndent()
        val csvRes = SpkluImportParser.parseCsv(csv)
        assertEquals(2, csvRes.size)
        assertEquals("Warung Molis Solo", csvRes.first().name)
        assertEquals(-7.56, csvRes.first().lat, 0.001)
        assertTrue(csvRes.first().isMolisFriendly)
        assertEquals("SPLU Stasiun", csvRes[1].name)
        assertEquals(-7.57, csvRes[1].lat, 0.001)
    }

    @Test
    fun computesParentTileFallbackSliceAcrossZoomLevels() {
        val slice1 = TileCacheService.computeParentFallbackSlice(
            targetZ = 16,
            targetX = 52431,
            targetY = 33981,
            parentZ = 15,
            bmpWidth = 256,
            bmpHeight = 256
        )
        assertNotNull(slice1)
        assertEquals(15, slice1!!.z)
        assertEquals(26215, slice1.x)
        assertEquals(16990, slice1.y)
        assertEquals(128, slice1.srcX)
        assertEquals(128, slice1.srcY)
        assertEquals(128, slice1.srcW)
        assertEquals(128, slice1.srcH)

        val slice2 = TileCacheService.computeParentFallbackSlice(
            targetZ = 17,
            targetX = 104860,
            targetY = 67963,
            parentZ = 15,
            bmpWidth = 256,
            bmpHeight = 256
        )
        assertNotNull(slice2)
        assertEquals(15, slice2!!.z)
        assertEquals(64, slice2.srcW)
        assertEquals(64, slice2.srcH)
        assertTrue(slice2.srcX in 0 until 256)
        assertTrue(slice2.srcY in 0 until 256)
    }

    @Test
    fun buildsActiveTurnByTurnAtNavSlotsWithAsciiNormalization() {
        val slots = TelemetryEngine.buildAtNavSlots(
            eff = TelemetryEngine.computeEffective(
                motor = MotorData(),
                motorState = ConnectionStateX.DISCONNECTED,
                jk = JkBmsData(),
                jkState = ConnectionStateX.DISCONNECTED,
                esp1 = Esp32Data(),
                esp1State = ConnectionStateX.DISCONNECTED,
                b2 = Battery2Data(),
                esp2State = ConnectionStateX.DISCONNECTED,
                gpsSpeedKmh = 35.0,
                trip = LiveTripMetrics(distanceKm = 4.2, energyWh = 110.0),
                settings = AppSettings()
            ),
            trip = LiveTripMetrics(distanceKm = 4.2, energyWh = 110.0),
            roadName = "Jl. Sudirman",
            areaName = "Jakarta",
            weatherMood = "Cerah",
            slots = com.dashboard.app.dashboard_app.model.AtNavSlotConfig(),
            isNavigating = true,
            navStepInstruction = "Belok kanan ke Jl. Jenderal Sudirman",
            distToNextStepM = 240.0,
            remainingDistKm = 6.4,
            etaMin = 12.0
        )
        assertTrue(slots.isNotEmpty())
        assertTrue(slots.first().startsWith("240m Belok kanan"))
        assertTrue(slots.all { it.length <= 20 })
        assertTrue(slots.any { it.startsWith("ETA 12m 6.4km") })
    }

    @Test
    fun slicesDynamicElevationWindowAheadOfRider() {
        // 6.0 km linear elevation route heading north (~0.009 deg lat per km)
        val pts = (0..12).map { i -> GeoPointX(-7.0 + i * 0.0045, 110.0) }
        val elevs = (0..12).map { i -> 100.0 + i * 25.0 }
        val res = RoutePhysics.buildElevationAndEnergy(
            sampledPoints = pts,
            elevations = elevs,
            totalDistanceKm = 6.0,
            durationMin = 15.0,
            bikeKg = 95.0,
            riderKg = 70.0,
            loadKg = 5.0,
            calFactor = 1.0,
            totalPackWh = 1440.0,
            currentSocPct = 80.0
        )
        val totalKm = res.samples.last().distanceKm
        val riderLoc = pts[4] // ~2.0 km into route
        val sliced = RoutePhysics.sliceElevationWindow(
            samples = res.samples,
            riderLocation = riderLoc,
            windowKm = 2.0
        )
        assertTrue(sliced.size >= 2)
        assertEquals(0.0, sliced.first().distanceKm, 0.001)
        assertEquals(2.0, sliced.last().distanceKm, 0.05)
        assertEquals(res.samples[4].elevationM, sliced.first().elevationM, 2.0)
        assertTrue(sliced.last().elevationM > sliced.first().elevationM)

        // Near end of route still returns valid trailing slice
        val tail = RoutePhysics.sliceElevationWindow(
            samples = res.samples,
            riderLocation = pts.last(),
            windowKm = 2.0
        )
        assertTrue(tail.size >= 2)
        assertEquals(0.0, tail.first().distanceKm, 0.001)
        assertTrue(tail.last().distanceKm <= 0.55 && totalKm > 0.5)
    }

    @Test
    fun computesMirrorCaptureRectAcrossXYSizesAndBounds() {
        val fw = 1080
        val fh = 2400
        val outW = 350
        val outH = 220

        val topLeft = MirrorRegionOverlay.computeCaptureBounds(
            fw = fw,
            fh = fh,
            outW = outW,
            outH = outH,
            offsetX = 0f,
            offsetY = 0f,
            scalePct = 60
        )
        assertEquals(0, topLeft.left)
        assertEquals(0, topLeft.top)
        assertEquals(648, topLeft.width)
        assertTrue(topLeft.right <= fw)

        val bottomRight = MirrorRegionOverlay.computeCaptureBounds(
            fw = fw,
            fh = fh,
            outW = outW,
            outH = outH,
            offsetX = 1f,
            offsetY = 1f,
            scalePct = 60
        )
        assertEquals(fw, bottomRight.right)
        assertEquals(fh, bottomRight.bottom)
        assertEquals(topLeft.width, bottomRight.width)
        assertEquals(topLeft.height, bottomRight.height)

        val aspectExpected = outW.toFloat() / outH.toFloat()
        val aspectActual = bottomRight.width.toFloat() / bottomRight.height.toFloat()
        assertEquals(aspectExpected, aspectActual, 0.03f)
    }

    @Test
    fun measuresExactPolylineDistanceOnLongSegmentsForReroute() {
        val poly = listOf(
            GeoPointX(-6.2000, 106.8000),
            GeoPointX(-6.2000, 106.8200) // ~2.2 km straight East segment
        )
        // Dead center along the long segment should be ~0 m even though vertices are > 1.1 km away
        val onSegment = GeoPointX(-6.2000, 106.8100)
        assertTrue(RoutePhysics.distanceToPolylineM(onSegment, poly) < 2.0)

        // ~110 m north of the segment midpoint triggers off-route (> 65 m)
        val offRoute = GeoPointX(-6.1990, 106.8100)
        val dM = RoutePhysics.distanceToPolylineM(offRoute, poly)
        assertTrue(dM in 95.0..125.0)
    }

    @Test
    fun buildsOfflineRoadGraphRoutesWithTurnsAndSerializesCleanly() {
        // Construct a street grid:
        // Node 1 (-6.200, 106.800) -> 2 (-6.196, 106.800) North (Jl. Merdeka, degree-2 pass-through 10 added!)
        // Node 2 -> 3 (-6.196, 106.805) East (Jl. Sudirman)
        // Node 3 -> 4 (-6.200, 106.805) South (Jl. Diponegoro, oneway 4->3 only! so 3->4 blocked)
        // Node 3 -> 5 (-6.193, 106.805) North (Jl. Thamrin)
        val nLat = mapOf(
            1L to -6.2000,
            10L to -6.1980,
            2L to -6.1960,
            3L to -6.1960,
            4L to -6.2000,
            5L to -6.1930
        )
        val nLng = mapOf(
            1L to 106.8000,
            10L to 106.8000,
            2L to 106.8000,
            3L to 106.8050,
            4L to 106.8050,
            5L to 106.8050
        )
        val ways = listOf(
            OsmWayInput(listOf(1L, 10L, 2L), "Jl. Merdeka", OfflineRoadClass.PRIMARY, true, true),
            OsmWayInput(listOf(2L, 3L), "Jl. Sudirman", OfflineRoadClass.SECONDARY, true, true),
            OsmWayInput(listOf(4L, 3L), "Jl. Diponegoro", OfflineRoadClass.TERTIARY, true, false),
            OsmWayInput(listOf(3L, 5L), "Jl. Thamrin", OfflineRoadClass.PRIMARY, true, true)
        )
        val rawPlaces = listOf(
            OfflinePlaceEntry("Gambir", "Kecamatan / Kota", "", -6.1970, 106.8020, "area"),
            OfflinePlaceEntry("Alun-Alun Kota", "Park", "Gambir", -6.1962, 106.8035, "poi")
        )
        val graph = OfflineRoutingGraph.buildFromOsm(
            id = "test_jkt",
            label = "Jakarta Test",
            centerLat = -6.196,
            centerLng = 106.8025,
            radiusKm = 3.0,
            minLat = -6.21,
            maxLat = -6.18,
            minLng = 106.79,
            maxLng = 106.82,
            osmWays = ways,
            osmNodesLat = nLat,
            osmNodesLng = nLng,
            rawPlaces = rawPlaces
        )

        // Binary round-trip test
        val baos = ByteArrayOutputStream()
        graph.writeBinary(baos)
        val reloaded = OfflineRoutingGraph.readBinary(ByteArrayInputStream(baos.toByteArray()), baos.size().toLong())
        assertNotNull(reloaded)

        // Multi-turn route from Jl. Merdeka (-6.199, 106.800) to Jl. Thamrin (-6.194, 106.805)
        val route = reloaded!!.computeRoute(
            origin = GeoPointX(-6.1990, 106.8000),
            stops = listOf(PlannedStop("d1", "Thamrin", -6.1940, 106.8050)),
            settings = AppSettings(),
            currentSocPct = 82.0
        )
        assertNotNull(route)
        assertTrue(route!!.distanceM > 900.0)
        assertTrue(route.steps.any { it.maneuverType == "depart" && it.roadName == "Jl. Merdeka" })
        assertTrue(route.steps.any { it.modifier == "right" && it.roadName == "Jl. Sudirman" })
        assertTrue(route.steps.any { it.modifier == "left" && it.roadName == "Jl. Thamrin" })
        assertEquals("arrive", route.steps.last().maneuverType)

        // Offline reverse geocoding returns road & area
        val rev = reloaded.reverseGeocode(GeoPointX(-6.1980, 106.8001))
        assertNotNull(rev)
        assertEquals("Jl. Merdeka", rev!!.road)
        assertEquals("Gambir", rev.area)

        // Offline search finds streets, areas, and POIs
        val searchStreet = reloaded.searchPlaces("Sudirman")
        assertTrue(searchStreet.any { it.name == "Jl. Sudirman" })
        val searchPoi = reloaded.searchPlaces("Alun-Alun")
        assertTrue(searchPoi.any { it.name == "Alun-Alun Kota" })
    }

    @Test
    fun parsesGoogleMapsSharedListResponseAndIds() {
        val sampleUrl = "https://www.google.com/maps/@/data=!4m3!11m2!2sjogYqDUmJTaKRVpDmG-Wkc3X2wiJAQ!3e3!18m1!1e1?g_st=ac"
        assertEquals("jogYqDUmJTaKRVpDmG-Wkc3X2wiJAQ", SpkluImportParser.extractGoogleMapsListId(sampleUrl))
        assertTrue(SpkluImportParser.isGoogleMapsCollectionUrl(sampleUrl))
        assertEquals(
            "abcDEF1234567890",
            SpkluImportParser.extractGoogleMyMapsId("https://www.google.com/maps/d/viewer?mid=abcDEF1234567890")
        )

        val xssiPayload = """
            )]}'
            [[["jogYqDUmJTaKRVpDmG-Wkc3X2wiJAQ",1],4,[3,1,"https://www.google.com/maps/placelists/list/jogYqDUmJTaKRVpDmG-Wkc3X2wiJAQ"],["Sunuasta Motobiker",""], "MOLIS CHARGING STATION", "lokasi charging", null, null, [
              [null, [null, null, "", null, "Jl. Perintis Kemerdekaan No.3A, Klaten", [null, null, -7.68918, 110.62273], ["1", "2"], "/g/11b74nr6h8"], "PT PLN (Persero) UP3 Klaten", "SPLU koin aman untuk molis"],
              [null, [null, null, "", null, "Jl. Raya Solo - Yogyakarta, Prambanan", [null, null, -7.751931, 110.518523], ["3", "4"], "/g/11hfxknby_"], "PT. Polytron", "Fast charging Polytron socket M23"]
            ], null, null, null, 757]]
        """.trimIndent()

        val parsed = SpkluImportParser.parseGoogleEntityListResponse(xssiPayload)
        assertEquals("MOLIS CHARGING STATION", parsed.listTitle)
        assertEquals("Sunuasta Motobiker", parsed.author)
        assertEquals(757, parsed.totalCount)
        assertEquals(2, parsed.stations.size)

        val s0 = parsed.stations[0]
        assertEquals("PT PLN (Persero) UP3 Klaten", s0.name)
        assertEquals(-7.68918, s0.lat, 0.0001)
        assertEquals(110.62273, s0.lng, 0.0001)
        assertTrue(s0.isMolisFriendly)
        assertTrue(s0.notes.contains("SPLU koin"))
        assertEquals("GMap Molis", s0.sourceLabel)

        val s1 = parsed.stations[1]
        assertEquals("Polytron EV", s1.operatorName)
        assertEquals("Fast / Socket Molis", s1.socketType)
        assertTrue(s1.isMolisFriendly)
    }

    @Test
    fun bundledMolisSeedIsValidAndComplete() {
        val candidates = listOf(
            java.io.File("src/main/res/raw/molis_community_seed.json"),
            java.io.File("app/src/main/res/raw/molis_community_seed.json")
        )
        val seedFile = candidates.firstOrNull { it.exists() }
        assertNotNull(seedFile)
        val raw = seedFile!!.readText()
        val json = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val decoded = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(com.dashboard.app.dashboard_app.model.SpkluStation.serializer()),
            raw
        )
        assertTrue(decoded.size >= 700)
        assertTrue(decoded.all { it.lat in -12.0..7.0 && it.lng in 94.0..142.0 })
        assertTrue(decoded.all { it.isMolisFriendly && it.name.isNotBlank() })
    }

    @Test
    fun exportsAndRoundTripsSpkluAcrossJsonGeoJsonKmlAndCsv() {
        val sample = listOf(
            com.dashboard.app.dashboard_app.model.SpkluStation(
                id = "s1",
                name = "SPLU Alun-Alun \"Jogja\" & Sekitar",
                operatorName = "PLN / SPLU",
                lat = -7.801234,
                lng = 110.364567,
                socketType = "SPLU / Schuko Molis",
                powerKw = 2.2,
                notes = "Koin, aman parkir",
                sourceLabel = "GMap Molis",
                isMolisFriendly = true
            ),
            com.dashboard.app.dashboard_app.model.SpkluStation(
                id = "s2",
                name = "Polytron Fast M23",
                operatorName = "Polytron EV",
                lat = -7.751931,
                lng = 110.518523,
                socketType = "Fast / Socket Molis",
                notes = "Gratis khusus Polytron",
                sourceLabel = "GMap Molis",
                isMolisFriendly = true
            )
        )
        com.dashboard.app.dashboard_app.service.SpkluExportFormat.entries.forEach { fmt ->
            val text = SpkluImportParser.exportStations(sample, fmt)
            assertTrue(text.isNotBlank())
            val reparsed = SpkluImportParser.parseBytes(text.toByteArray(Charsets.UTF_8), fmt.fileName)
            assertEquals("Failed round-trip for ${fmt.name}", 2, reparsed.size)
            assertEquals(-7.801234, reparsed[0].lat, 0.0001)
            assertEquals(110.364567, reparsed[0].lng, 0.0001)
            assertTrue(reparsed[0].isMolisFriendly)
        }
    }

    @Test
    fun parsesFardriver16ByteFramesAndComputesSpeed() {
        fun u16Le(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        // Frame 0 -> flashAddr 0xE2 (RPM, gear, hall, iq, id, errFlags)
        val fE2 = ByteArray(16)
        fE2[0] = 0xAA.toByte()
        fE2[1] = 0
        fE2[3] = 5 // hallPosition
        fE2[4] = 2 // gear SPORT
        u16Le(fE2, 5, 4000) // raw electrical RPM -> 200 mech RPM at 20 polePairs
        fE2[7] = 0x04 // errorFlags
        u16Le(fE2, 8, 100) // iq = 25.0 A at 0.25 scale
        u16Le(fE2, 10, (-20) and 0xFFFF) // id = -5.0 A at 0.25 scale

        var fd = TelemetryEngine.parseFardriver16ByteFrame(
            buf = fE2,
            current = FardriverData(),
            polePairs = 20,
            wheelCircMm = 1580,
            currentScale = 0.25
        )
        assertNotNull(fd)
        assertEquals(5, fd!!.hallPosition)
        assertEquals(2, fd.gear)
        assertEquals(4000, fd.rpm)
        assertEquals(18.96, fd.speedKmh!!, 0.02)
        assertEquals(0x04, fd.errorFlags)
        assertEquals(25.0, fd.iqCurrentA!!, 0.01)
        assertEquals(-5.0, fd.idCurrentA!!, 0.01)

        // Frame 1 -> flashAddr 0xE8 (voltage, lineCurrent, modRatio, workState, throttle)
        val fE8 = ByteArray(16)
        fE8[0] = 0xAA.toByte()
        fE8[1] = 1
        u16Le(fE8, 2, 735) // 73.5 V
        u16Le(fE8, 4, 120) // 30.0 A at 0.25 scale
        fE8[6] = 180.toByte()
        fE8[8] = 3
        fE8[13] = 255.toByte() // 100% throttle
        fd = TelemetryEngine.parseFardriver16ByteFrame(fE8, fd, polePairs = 20, wheelCircMm = 1580, currentScale = 0.25)!!
        assertEquals(73.5, fd.voltageV!!, 0.01)
        assertEquals(30.0, fd.lineCurrentA!!, 0.01)
        assertEquals(180, fd.modRatio)
        assertEquals(3, fd.workState)
        assertEquals(100.0, fd.throttlePct!!, 0.01)

        // Frame 4 -> flashAddr 0x06 (MOSFET temp)
        val f06 = ByteArray(16)
        f06[0] = 0xAA.toByte()
        f06[1] = 4
        f06[3] = 44
        fd = TelemetryEngine.parseFardriver16ByteFrame(f06, fd)!!
        assertEquals(44.0, fd.mosTempC!!, 0.01)

        // Frame 52 -> flashAddr 0xDC (motor temp)
        val fDc = ByteArray(16)
        fDc[0] = 0xAA.toByte()
        fDc[1] = 52
        fDc[2] = 68
        fd = TelemetryEngine.parseFardriver16ByteFrame(fDc, fd)!!
        assertEquals(68.0, fd.motorTempC!!, 0.01)
        assertEquals(4, fd.framesCount)
    }

    @Test
    fun parsesAntBms140ByteFrame() {
        fun u16Be(buf: ByteArray, off: Int, v: Int) {
            buf[off] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 1] = (v and 0xFF).toByte()
        }
        fun u32Be(buf: ByteArray, off: Int, v: Long) {
            buf[off] = ((v ushr 24) and 0xFF).toByte()
            buf[off + 1] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 3] = (v and 0xFF).toByte()
        }

        val frame = ByteArray(140)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55
        frame[2] = 0xAA.toByte()
        frame[3] = 0xFF.toByte()
        u16Be(frame, 4, 770) // 77.0 V
        for (i in 0 until 20) {
            u16Be(frame, 6 + i * 2, 3850) // 3.850 V
        }
        u32Be(frame, 70, (-155L) and 0xFFFFFFFFL) // -15.5 A
        frame[74] = 86 // SOC 86%
        u32Be(frame, 75, 30_000L) // 30.0 Ah
        u32Be(frame, 79, 25_800L) // 25.8 Ah
        u32Be(frame, 83, 450_000L) // 450.0 Ah cycle -> 15 cycles
        u16Be(frame, 91, 37) // MOS 37C
        u16Be(frame, 95, 31) // T1 31C
        u16Be(frame, 97, 33) // T2 33C
        frame[103] = 1 // CHG ON
        frame[104] = 1 // DSG ON
        frame[105] = 1 // Balancing ON

        val parsed = TelemetryEngine.parseAntBms140ByteFrame(frame)
        assertNotNull(parsed)
        assertEquals(BmsProtocol.ANT.shortLabel, parsed!!.protocolLabel)
        assertEquals(77.0, parsed.vpack!!, 0.01)
        assertEquals(-15.5, parsed.ibat!!, 0.01)
        assertEquals(86.0, parsed.socPct!!, 0.01)
        assertEquals(20, parsed.cellCount)
        assertEquals(30.0, parsed.capacityAh!!, 0.01)
        assertEquals(25.8, parsed.remainAh!!, 0.01)
        assertEquals(15, parsed.cycles)
        assertEquals(37.0, parsed.tempMosC!!, 0.01)
        assertEquals(31.0, parsed.temp1C!!, 0.01)
        assertEquals(33.0, parsed.temp2C!!, 0.01)
        assertTrue(parsed.mosChargeOn == true)
        assertTrue(parsed.mosDischargeOn == true)
        assertTrue(parsed.balancingActive == true)
    }

    @Test
    fun parsesDaly13ByteFrames() {
        val cmd90 = TelemetryEngine.buildDalyCommandFrame(0x90)
        assertEquals(13, cmd90.size)
        assertEquals(0xA5.toByte(), cmd90[0])
        assertEquals(0x40.toByte(), cmd90[1])
        assertEquals(0x90.toByte(), cmd90[2])
        assertEquals(((0xA5 + 0x40 + 0x90 + 0x08) and 0xFF).toByte(), cmd90[12])

        fun makeDalyRx(cmd: Int, fill: (ByteArray) -> Unit): ByteArray {
            val f = ByteArray(13)
            f[0] = 0xA5.toByte()
            f[1] = 0x01
            f[2] = (cmd and 0xFF).toByte()
            f[3] = 0x08
            fill(f)
            var sum = 0
            for (i in 0 until 12) sum += f[i].toInt() and 0xFF
            f[12] = (sum and 0xFF).toByte()
            return f
        }
        fun u16Be(buf: ByteArray, off: Int, v: Int) {
            buf[off] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 1] = (v and 0xFF).toByte()
        }

        val cellAcc = mutableMapOf<Int, Double>()
        var bms = JkBmsData()

        // 0x90: 74.2V, -12.5A (raw 29875), 78.5% SOC
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x90) {
            u16Be(it, 4, 742)
            u16Be(it, 8, 29875)
            u16Be(it, 10, 785)
        }, bms, cellAcc)!!
        assertEquals(BmsProtocol.DALY.shortLabel, bms.protocolLabel)
        assertEquals(74.2, bms.vpack!!, 0.01)
        assertEquals(-12.5, bms.ibat!!, 0.01)
        assertEquals(78.5, bms.socPct!!, 0.01)

        // 0x92: temps (offset -40)
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x92) {
            it[4] = 74
            it[6] = 69
        }, bms, cellAcc)!!
        assertEquals(34.0, bms.temp1C!!, 0.01)
        assertEquals(29.0, bms.temp2C!!, 0.01)

        // 0x93: MOS + remaining Ah
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x93) {
            it[5] = 1
            it[6] = 1
            it[8] = 0x00
            it[9] = 0x00
            it[10] = 0x5F
            it[11] = 0xB4.toByte() // 24500 mAh = 24.5 Ah
        }, bms, cellAcc)!!
        assertTrue(bms.mosChargeOn == true)
        assertTrue(bms.mosDischargeOn == true)
        assertEquals(24.5, bms.remainAh!!, 0.01)

        // 0x94: 6 cells, 42 cycles
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x94) {
            it[4] = 6
            u16Be(it, 10, 42)
        }, bms, cellAcc)!!
        assertEquals(6, bms.cellCount)
        assertEquals(42, bms.cycles)

        // 0x95: cell voltages across 2 frames
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x95) {
            it[4] = 1
            u16Be(it, 5, 3890)
            u16Be(it, 7, 3900)
            u16Be(it, 9, 3910)
        }, bms, cellAcc)!!
        bms = TelemetryEngine.parseDaly13ByteFrame(makeDalyRx(0x95) {
            it[4] = 2
            u16Be(it, 5, 3880)
            u16Be(it, 7, 3895)
            u16Be(it, 9, 3905)
        }, bms, cellAcc)!!
        assertEquals(6, bms.cellVoltages.size)
        assertEquals(3.88, bms.minCellV!!, 0.001)
        assertEquals(3.91, bms.maxCellV!!, 0.001)
        assertEquals(0.03, bms.deltaCellV!!, 0.001)
    }

    @Test
    fun parsesJbd03And04Frames() {
        fun u16Be(buf: ByteArray, off: Int, v: Int) {
            buf[off] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 1] = (v and 0xFF).toByte()
        }
        fun buildJbdRx(cmd: Int, payload: ByteArray): ByteArray {
            val out = ByteArray(4 + payload.size + 3)
            out[0] = 0xDD.toByte()
            out[1] = (cmd and 0xFF).toByte()
            out[2] = 0x00 // OK
            out[3] = (payload.size and 0xFF).toByte()
            System.arraycopy(payload, 0, out, 4, payload.size)
            var sum = 0
            for (i in 2 until 4 + payload.size) sum += out[i].toInt() and 0xFF
            val crc = (0x10000 - (sum and 0xFFFF)) and 0xFFFF
            u16Be(out, 4 + payload.size, crc)
            out[out.size - 1] = 0x77
            return out
        }

        val p03 = ByteArray(27)
        u16Be(p03, 0, 7520) // 75.20 V
        u16Be(p03, 2, (-1050) and 0xFFFF) // -10.50 A
        u16Be(p03, 4, 2400) // 24.0 Ah
        u16Be(p03, 6, 3000) // 30.0 Ah
        u16Be(p03, 8, 38) // 38 cycles
        u16Be(p03, 12, 1) // bal mask active
        p03[19] = 80 // SOC 80%
        p03[20] = 0x03 // CHG + DSG ON
        p03[21] = 20 // 20S
        p03[22] = 2 // 2 NTC sensors
        u16Be(p03, 23, 3031) // 30.0 C
        u16Be(p03, 25, 3061) // 33.0 C

        val rx03 = buildJbdRx(0x03, p03)
        var jbd = TelemetryEngine.parseJbdFrame(rx03, JkBmsData())
        assertNotNull(jbd)
        assertEquals(BmsProtocol.JBD.shortLabel, jbd!!.protocolLabel)
        assertEquals(75.20, jbd.vpack!!, 0.01)
        assertEquals(-10.50, jbd.ibat!!, 0.01)
        assertEquals(24.0, jbd.remainAh!!, 0.01)
        assertEquals(30.0, jbd.capacityAh!!, 0.01)
        assertEquals(38, jbd.cycles)
        assertEquals(80.0, jbd.socPct!!, 0.01)
        assertTrue(jbd.mosChargeOn == true)
        assertTrue(jbd.mosDischargeOn == true)
        assertEquals(30.0, jbd.temp1C!!, 0.1)
        assertEquals(33.0, jbd.temp2C!!, 0.1)

        // Corrupt checksum must be rejected
        val badRx = rx03.copyOf()
        badRx[badRx.size - 2] = (badRx[badRx.size - 2].toInt() xor 0xFF).toByte()
        assertNull(TelemetryEngine.parseJbdFrame(badRx, jbd))

        // 0x04 cell voltages (20S)
        val p04 = ByteArray(40)
        for (i in 0 until 20) u16Be(p04, i * 2, 3760)
        jbd = TelemetryEngine.parseJbdFrame(buildJbdRx(0x04, p04), jbd)!!
        assertEquals(20, jbd.cellCount)
        assertEquals(3.76, jbd.minCellV!!, 0.001)
        assertEquals(0.0, jbd.deltaCellV!!, 0.001)
    }

    @Test
    fun keepsFardriverAndSmartBmsSeparatedInComputeEffective() {
        val now = 1_700_000_000_000L
        val fd = FardriverData(
            voltageV = 74.0,
            lineCurrentA = 25.0, // Fardriver + = motoring/discharge
            rpm = 3200,
            speedKmh = 42.5,
            mosTempC = 43.0,
            gear = 2,
            lastUpdatedMs = now
        )
        val antBms = JkBmsData(
            protocolLabel = BmsProtocol.ANT.shortLabel,
            vpack = 77.0,
            ibat = -15.5,
            socPct = 86.0,
            temp1C = 31.0,
            lastUpdatedMs = now
        )
        // Prefer Controller (Fardriver): must use Fardriver V/I (negated for discharge) and NEVER leak MID/BMS SOC
        val effCtrl = TelemetryEngine.computeEffective(
            motor = MotorData(socPct = 70.0, vbat = 71.0, lastUpdatedMs = now),
            motorState = ConnectionStateX.CONNECTED,
            jk = antBms,
            jkState = ConnectionStateX.CONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(),
            esp2State = ConnectionStateX.DISCONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = AppSettings(
                controllerProtocolId = ControllerProtocol.FARDRIVER_BLE.id,
                bmsProtocolId = BmsProtocol.ANT.id,
                batteryPriorityId = "motor"
            ),
            nowMs = now,
            fardriver = fd
        )
        assertEquals("Fardriver", effCtrl.b1SourceLabel)
        assertEquals(74.0, effCtrl.b1Vbat!!, 0.01)
        assertEquals(-25.0, effCtrl.b1Ibat!!, 0.01)
        assertEquals(42.5, effCtrl.speedKmh!!, 0.01)
        assertEquals(3200, effCtrl.rpm)
        assertEquals("SPORT", effCtrl.modeLabel)
        assertNull(effCtrl.b1SocPct)

        // Fardriver negative lineCurrentA -> regen
        val effRegen = TelemetryEngine.computeEffective(
            motor = MotorData(),
            motorState = ConnectionStateX.CONNECTED,
            jk = JkBmsData(),
            jkState = ConnectionStateX.DISCONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(),
            esp2State = ConnectionStateX.DISCONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = AppSettings(controllerProtocolId = ControllerProtocol.FARDRIVER_BLE.id),
            nowMs = now,
            fardriver = fd.copy(lineCurrentA = -10.0)
        )
        assertEquals(10.0, effRegen.b1Ibat!!, 0.01)
        assertTrue(effRegen.isRegen)

        // Prefer Smart BMS (ANT) while using Fardriver speed/RPM
        val effBms = TelemetryEngine.computeEffective(
            motor = MotorData(),
            motorState = ConnectionStateX.CONNECTED,
            jk = antBms,
            jkState = ConnectionStateX.CONNECTED,
            esp1 = Esp32Data(),
            esp1State = ConnectionStateX.DISCONNECTED,
            b2 = Battery2Data(),
            esp2State = ConnectionStateX.DISCONNECTED,
            gpsSpeedKmh = null,
            trip = LiveTripMetrics(),
            settings = AppSettings(
                controllerProtocolId = ControllerProtocol.FARDRIVER_BLE.id,
                bmsProtocolId = BmsProtocol.ANT.id,
                batteryPriorityId = "jikong"
            ),
            nowMs = now,
            fardriver = fd
        )
        assertEquals("ANT BMS", effBms.b1SourceLabel)
        assertEquals(86.0, effBms.b1SocPct!!, 0.01)
        assertEquals(77.0, effBms.b1Vbat!!, 0.01)
        assertEquals(42.5, effBms.speedKmh!!, 0.01)
        assertEquals(3200, effBms.rpm)
    }

    @Test
    fun buildsGalleryMotovlogMediaPathsAndOrientationHint() {
        val name = MotovlogMediaHelper.buildVideoFileName(1_700_000_000_000L)
        assertTrue(name.startsWith("Motovlog_"))
        assertTrue(name.endsWith(".mp4"))

        val relPath = MotovlogMediaHelper.buildGalleryRelativePath()
        assertTrue(relPath.contains(MotovlogMediaHelper.GALLERY_SUBFOLDER))
        assertFalse(relPath.contains("Android/data"))

        assertEquals(90, MotovlogMediaHelper.computeVideoOrientationHint(90, Surface.ROTATION_0))
        assertEquals(0, MotovlogMediaHelper.computeVideoOrientationHint(90, Surface.ROTATION_90))
        assertEquals(180, MotovlogMediaHelper.computeVideoOrientationHint(90, Surface.ROTATION_270))
    }

    @Test
    fun computesNfsRadarRotationAndRimClamping() {
        // Shortest wrap clockwise (355 -> 5 = +10 -> 365) and counter-clockwise (5 -> 355 = -10 -> -5)
        assertEquals(365f, NfsRadarMath.shortestUnwrappedAngleDeg(355f, 5f), 0.01f)
        assertEquals(-5f, NfsRadarMath.shortestUnwrappedAngleDeg(5f, 355f), 0.01f)

        val origin = GeoPointX(-6.2000, 106.8000)
        val northEast = GeoPointX(-6.1980, 106.8020)
        val off = NfsRadarMath.geoToRadarOffsetPx(
            point = northEast,
            center = origin,
            zoom = 16.0,
            baseTilePx = 256.0
        )
        assertTrue(off.x > 0f)
        assertTrue(off.y < 0f)

        // Nearby target remains inside rim
        val (inside, clampedInside) = NfsRadarMath.projectAndClampToRadarRim(
            northUpOffset = Offset(30f, -40f),
            rotationDeg = 0f,
            maxRimRadiusPx = 120f
        )
        assertFalse(clampedInside)
        assertEquals(30f, inside.x, 0.01f)
        assertEquals(-40f, inside.y, 0.01f)

        // Distant target clamps cleanly to rim radius while preserving angle
        val (rimPt, clampedRim) = NfsRadarMath.projectAndClampToRadarRim(
            northUpOffset = Offset(0f, -600f),
            rotationDeg = -90f, // heading East: North (-Y) rotates to left (-X)
            maxRimRadiusPx = 120f
        )
        assertTrue(clampedRim)
        assertEquals(-120f, rimPt.x, 0.1f)
        assertEquals(0f, rimPt.y, 0.1f)
    }

    @Test
    fun computesMercatorRangeCirclePixelsCorrectly() {
        assertEquals(0f, MapRangeMath.kmToMapPixels(0.0, -6.2, 14.0, 256.0), 0.001f)
        val rZ14 = MapRangeMath.kmToMapPixels(10.0, 0.0, 14.0, 256.0)
        val rZ15 = MapRangeMath.kmToMapPixels(10.0, 0.0, 15.0, 256.0)
        assertEquals(rZ14 * 2f, rZ15, 0.05f)

        val rLat60 = MapRangeMath.kmToMapPixels(10.0, 60.0, 14.0, 256.0)
        assertEquals(rZ14 * 2f, rLat60, 0.5f)
    }

    @Test
    fun summarizesChargingLogsAndTripReplayTrack() {
        val summary = TelemetryEngine.summarizeChargingLogs(
            listOf(
                ChargingLogEntry("c1", 1000L, 20.0, 80.0, 900.0, 90, 600.0, "Rumah"),
                ChargingLogEntry("c2", 2000L, 40.0, 90.0, 750.0, 60, 750.0, "SPKLU")
            ),
            tariffRpPerKwh = 1500.0
        )
        assertEquals(2, summary.sessionCount)
        assertEquals(1.65, summary.totalEnergyKwh, 0.001)
        assertEquals(150, summary.totalDurationMin)
        assertEquals(2475, summary.estimatedCostRp)
        assertEquals(660.0, summary.avgPowerW, 0.1)

        val trip = TripRecord(
            id = "t1",
            startTimeMs = 1000L,
            endTimeMs = 5000L,
            distanceKm = 3.2,
            energyWh = 90.0,
            regenWh = 8.0,
            maxSpeedKmh = 62.0,
            avgSpeedKmh = 38.0,
            maxPowerW = 2400.0,
            samples = listOf(
                TelemetryPoint(1000L, 12.0, 20.0, 500.0, 90.0, 76.0, -7.0, 32.0, -6.200, 106.800, 15.0),
                TelemetryPoint(2000L, 42.0, 60.0, 1800.0, 89.0, 75.0, -24.0, 33.0, -6.198, 106.802, 25.0),
                TelemetryPoint(3000L, 60.0, 85.0, -240.0, 88.2, 76.5, 3.1, 34.0, -6.196, 106.804, 21.0)
            )
        )
        val replay = TelemetryEngine.buildTripReplayAnalysis(trip)
        assertEquals(2, replay.segments.size)
        assertEquals(3, replay.samplePositions.size)
        assertFalse(replay.segments[0].isRegen)
        assertTrue(replay.segments[1].isRegen)
        assertEquals(10.0, replay.elevGainM, 0.1)
        assertEquals(1.8, replay.socDropPct!!, 0.05)
        assertEquals(2400.0, replay.peakPowerW, 0.1)
    }

    @Test
    fun tracksZeroToFiftySprintTimerStateMachine() {
        var st = SprintTimerState()
        // Mid-ride opening stays IDLE until bike stops
        st = TelemetryEngine.updateSprintTimer(st, 25.0, 900.0, 1000L)
        assertEquals(SprintPhase.IDLE, st.phase)

        // Stop -> ARMED
        st = TelemetryEngine.updateSprintTimer(st, 0.0, 0.0, 2000L)
        assertEquals(SprintPhase.ARMED, st.phase)

        // Launch -> RUNNING
        st = TelemetryEngine.updateSprintTimer(st, 6.0, 1400.0, 2500L)
        assertEquals(SprintPhase.RUNNING, st.phase)

        // Mid sprint updates elapsed & peak power
        st = TelemetryEngine.updateSprintTimer(st, 34.0, 2900.0, 5200L)
        assertEquals(SprintPhase.RUNNING, st.phase)
        assertEquals(2700L, st.elapsedMs)
        assertEquals(2900.0, st.peakAccelPowerW, 0.1)

        // Reach 50 km/h -> COMPLETED (4.60s)
        st = TelemetryEngine.updateSprintTimer(st, 51.2, 2600.0, 7100L)
        assertEquals(SprintPhase.COMPLETED, st.phase)
        assertEquals(4600L, st.lastZeroTo50Ms)
        assertEquals(4600L, st.bestZeroTo50Ms)

        // Stop again -> re-arms while preserving best time
        st = TelemetryEngine.updateSprintTimer(st, 0.5, 0.0, 12000L)
        assertEquals(SprintPhase.ARMED, st.phase)
        assertEquals(4600L, st.bestZeroTo50Ms)
    }

    @Test
    fun parsesAndComparesAppUpdateVersions() {
        assertTrue(AppUpdateService.isRemoteVersionNewer("1.0.0", 1, "v1.0.1", null))
        assertTrue(AppUpdateService.isRemoteVersionNewer("1.0.0", 1, "1.2", null))
        assertTrue(AppUpdateService.isRemoteVersionNewer("1.0.0", 1, "1.0.0", 2))
        assertFalse(AppUpdateService.isRemoteVersionNewer("1.2.0", 2, "v1.1.9", null))
        assertFalse(AppUpdateService.isRemoteVersionNewer("1.2.0", 2, "v1.2.0", 2))

        val ghJson = """
            {
              "tag_name": "v1.3.0",
              "name": "Rilis Radius Peta & Trip Replay",
              "body": "- Radius jangkauan baterai\n- Peta replay trip",
              "html_url": "https://github.com/armadit-eng/dashboard-app/releases/tag/v1.3.0"
            }
        """.trimIndent()
        val parsedGh = AppUpdateService.parseUpdatePayload(ghJson, "https://example.com")
        assertNotNull(parsedGh)
        assertEquals("1.3.0", parsedGh!!.latestVersionName)
        assertEquals("Rilis Radius Peta & Trip Replay", parsedGh.releaseTitle)
        assertTrue(parsedGh.changelog.contains("Radius jangkauan"))
        assertEquals("https://github.com/armadit-eng/dashboard-app/releases/tag/v1.3.0", parsedGh.updateUrl)

        val customJson = """
            {
              "versionCode": 5,
              "versionName": "1.5.0",
              "changelog": "Perbaikan BLE Fardriver",
              "updateUrl": "https://example.com/app-release"
            }
        """.trimIndent()
        val parsedCustom = AppUpdateService.parseUpdatePayload(customJson, "https://fallback.com")
        assertNotNull(parsedCustom)
        assertEquals(5, parsedCustom!!.latestVersionCode)
        assertEquals("1.5.0", parsedCustom.latestVersionName)
        assertEquals("https://example.com/app-release", parsedCustom.updateUrl)

        assertEquals("", AppUpdateService.sanitizeUpdateUrl("javascript:alert(1)"))
        assertEquals(
            "https://api.github.com/repos/armadit-eng/dashboard-app/releases/latest",
            AppUpdateService.resolveApiFeedUrl("https://github.com/armadit-eng/dashboard-app")
        )

        // Ensure null JSON fields from GitHub API never leak as literal "null"
        val nullFieldsJson = """
            {
              "tag_name": "v1.4.0",
              "name": null,
              "body": null,
              "versionCode": null
            }
        """.trimIndent()
        val parsedNulls = AppUpdateService.parseUpdatePayload(nullFieldsJson, "https://github.com/armadit-eng/dashboard-app/releases")
        assertNotNull(parsedNulls)
        assertEquals("Versi 1.4.0", parsedNulls!!.releaseTitle)
        assertEquals("", parsedNulls.changelog)
        assertNull(parsedNulls.latestVersionCode)

        // Ensure legacy AppSettings JSON from older app versions decodes cleanly with new defaults
        val legacyJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val legacySettings = legacyJson.decodeFromString(
            AppSettings.serializer(),
            """{"riderName":"Lama","mapStyleId":"osm","unknownOldKey":123}"""
        )
        assertEquals("Lama", legacySettings.riderName)
        assertTrue(legacySettings.showRangeCircleOnMap)
        assertTrue(legacySettings.autoCheckAppUpdate)
    }
}

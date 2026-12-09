package com.dashboard.app.dashboard_app

import com.dashboard.app.dashboard_app.engine.RoutePhysics
import com.dashboard.app.dashboard_app.model.ConvoyWireCodec
import com.dashboard.app.dashboard_app.model.GeoPointX
import com.dashboard.app.dashboard_app.model.HazardWireEvent
import com.dashboard.app.dashboard_app.model.KonvoiCtrlEvent
import com.dashboard.app.dashboard_app.model.RoadHazard
import com.dashboard.app.dashboard_app.model.RoadHazardType
import com.dashboard.app.dashboard_app.model.TripRecord
import com.dashboard.app.dashboard_app.service.DecodedMqttPacket
import com.dashboard.app.dashboard_app.service.MqttEndpointParser
import com.dashboard.app.dashboard_app.service.MqttPacketCodec
import com.dashboard.app.dashboard_app.service.OverpassAndMapsResolver
import com.dashboard.app.dashboard_app.service.WebSocketFrameCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ConvoyEmqxHazardTest {

    @Test
    fun mqttPacketCodecEncodesAndDecodesCoreFrames() {
        val conn = MqttPacketCodec.encodeConnect(
            clientId = "android_test_1",
            keepAliveSec = 25,
            username = "rider",
            password = "secret"
        )
        assertEquals(0x10, conn[0].toInt() and 0xFF)
        assertTrue(String(conn, Charsets.UTF_8).contains("MQTT"))
        assertTrue(String(conn, Charsets.UTF_8).contains("android_test_1"))
        assertTrue(String(conn, Charsets.UTF_8).contains("rider"))

        val ping = MqttPacketCodec.encodePingReq()
        assertArrayEquals(byteArrayOf(0xC0.toByte(), 0x00), ping)

        val pub = MqttPacketCodec.encodePublish(
            topic = "gesits/v1/konvoi/GS12AB/m/c1",
            payload = """{"id":"c1","lat":-6.2,"lng":106.8}""".toByteArray(Charsets.UTF_8),
            retained = true
        )
        // Truncated packet must return null until full payload arrives
        assertNull(MqttPacketCodec.tryDecodeNext(pub.copyOf(pub.size - 3)))

        val decoded = MqttPacketCodec.tryDecodeNext(pub + byteArrayOf(0xD0.toByte(), 0x00))
        assertNotNull(decoded)
        val (pkt, consumed) = decoded!!
        assertEquals(pub.size, consumed)
        assertTrue(pkt is DecodedMqttPacket.Publish)
        val p = pkt as DecodedMqttPacket.Publish
        assertEquals("gesits/v1/konvoi/GS12AB/m/c1", p.topic)
        assertTrue(p.retained)
        assertEquals("""{"id":"c1","lat":-6.2,"lng":106.8}""", String(p.payload, Charsets.UTF_8))

        val pingResp = MqttPacketCodec.tryDecodeNext(byteArrayOf(0xD0.toByte(), 0x00))
        assertNotNull(pingResp)
        assertTrue(pingResp!!.first is DecodedMqttPacket.PingResp)

        val connAck = MqttPacketCodec.tryDecodeNext(byteArrayOf(0x20, 0x02, 0x00, 0x00))
        assertNotNull(connAck)
        assertEquals(0, (connAck!!.first as DecodedMqttPacket.ConnAck).returnCode)
    }

    @Test
    fun webSocketFrameCodecHandlesMaskingAndUnmaskedServerFrames() {
        val rawPayload = "gesits-mqtt-frame".toByteArray(Charsets.UTF_8)
        val mask = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val encoded = WebSocketFrameCodec.encodeClientFrame(0x02, rawPayload, mask)
        val readBack = WebSocketFrameCodec.readNextFrame(ByteArrayInputStream(encoded))
        assertNotNull(readBack)
        assertEquals(0x02, readBack!!.opcode)
        assertTrue(readBack.fin)
        assertArrayEquals(rawPayload, readBack.payload)

        // Unmasked server binary frame with extended 16-bit length (>125 bytes)
        val large = ByteArray(200) { (it and 0x7F).toByte() }
        val serverFrame = byteArrayOf(
            0x82.toByte(),
            126.toByte(),
            0x00,
            200.toByte()
        ) + large
        val decodedLarge = WebSocketFrameCodec.readNextFrame(ByteArrayInputStream(serverFrame))
        assertNotNull(decodedLarge)
        assertArrayEquals(large, decodedLarge!!.payload)
    }

    @Test
    fun mqttEndpointParserBuildsEmqxFallbackChainAndCustomPrecedence() {
        val defaultChain = MqttEndpointParser.buildBrokerChain("")
        assertEquals(2, defaultChain.size)
        assertEquals("broker.emqx.io", defaultChain[0].host)
        assertEquals(8084, defaultChain[0].port)
        assertEquals("broker.hivemq.com", defaultChain[1].host)

        val customChain = MqttEndpointParser.buildBrokerChain("ssl://mqtt.armadit.id:8883")
        assertEquals(3, customChain.size)
        assertEquals("mqtt.armadit.id", customChain[0].host)
        assertEquals(8883, customChain[0].port)
        assertTrue(customChain[0].isTls)
        assertFalse(customChain[0].isWebSocket)
        assertEquals("broker.emqx.io", customChain[1].host)
    }

    @Test
    fun convoyWireCodecTopicsGeohashAndJsonMatchWebSchema() {
        // Jakarta Monas geohash4 matches standard geohash ("qqgu")
        val gh = ConvoyWireCodec.encodeGeoHash4(-6.1754, 106.8272)
        assertEquals(4, gh.length)
        assertEquals("qqgu", gh)
        assertEquals("gesits/v1/hazards/qqgu", ConvoyWireCodec.hazardTopic(gh))

        assertEquals("GS7K2P", ConvoyWireCodec.extractCodeFromText("https://dashboard.local/?konvoi=gs7k2p"))
        assertEquals("AB12CD", ConvoyWireCodec.extractCodeFromText("ab12cd"))
        assertNull(ConvoyWireCodec.extractCodeFromText("https://maps.google.com/?q=-6.2,106.8"))

        val memberJson = ConvoyWireCodec.encodeMemberJson(
            clientId = "peer_1",
            name = "Armadit",
            lat = -6.20001,
            lng = 106.81666,
            speedKmh = 42.4,
            socPct = 78.2,
            headingDeg = -30.0,
            tsMs = 1_700_000_000_000L
        )
        assertNull(ConvoyWireCodec.decodeMemberJson(memberJson, selfId = "peer_1"))
        val decodedPeer = ConvoyWireCodec.decodeMemberJson(memberJson, selfId = "self_0")
        assertNotNull(decodedPeer)
        val peer = decodedPeer!!.second!!
        assertEquals("Armadit", peer.name)
        assertEquals(42.0, peer.speedKmh, 0.01)
        assertEquals(78.0, peer.socPct!!, 0.01)
        assertEquals(330.0, peer.headingDeg, 0.01)

        val byeJson = ConvoyWireCodec.encodeMemberJson(
            clientId = "peer_1",
            name = "Armadit",
            lat = -6.2,
            lng = 106.8,
            speedKmh = 0.0,
            socPct = null,
            headingDeg = 0.0,
            tsMs = 1_700_000_000_000L,
            leaving = true
        )
        val byeDecoded = ConvoyWireCodec.decodeMemberJson(byeJson, selfId = "self_0")
        assertNotNull(byeDecoded)
        assertNull(byeDecoded!!.second)

        val kumpulEv = ConvoyWireCodec.decodeCtrlJson(ConvoyWireCodec.encodeKumpulJson(-6.21, 106.82, "Leader", 1000L))
        assertTrue(kumpulEv is KonvoiCtrlEvent.Kumpul)
        assertEquals("Leader", (kumpulEv as KonvoiCtrlEvent.Kumpul).point.by)

        val pingEv = ConvoyWireCodec.decodeCtrlJson(ConvoyWireCodec.encodePingJson("Sweeper", 2000L))
        assertTrue(pingEv is KonvoiCtrlEvent.Ping)

        val hz = RoadHazard(
            id = "hz_1",
            typeId = RoadHazardType.BANJIR.id,
            lat = -6.215,
            lng = 106.815,
            note = "Genangan 25cm",
            tsMs = 1_000L,
            expMs = 10_000L,
            by = "Budi"
        )
        val hzJson = ConvoyWireCodec.encodeHazardJson(hz)
        val hzUpsert = ConvoyWireCodec.decodeHazardJson(hzJson, nowMs = 5_000L)
        assertTrue(hzUpsert is HazardWireEvent.Upsert)
        assertEquals(RoadHazardType.BANJIR, (hzUpsert as HazardWireEvent.Upsert).hazard.hazardType)
        // Expired hazard must be dropped
        assertNull(ConvoyWireCodec.decodeHazardJson(hzJson, nowMs = 15_000L))

        val hzRemove = ConvoyWireCodec.decodeHazardJson(ConvoyWireCodec.encodeRemoveHazardJson("hz_1"))
        assertTrue(hzRemove is HazardWireEvent.Remove)
        assertEquals("hz_1", (hzRemove as HazardWireEvent.Remove).id)
    }

    @Test
    fun overpassSpeedLimitAndMapsDeepExtractorsWorkAccurately() {
        assertEquals(40 to "osm", OverpassAndMapsResolver.parseOsmMaxspeed("40", "secondary"))
        assertEquals(48 to "osm", OverpassAndMapsResolver.parseOsmMaxspeed("30 mph", "residential"))
        assertEquals(30 to "kelas", OverpassAndMapsResolver.parseOsmMaxspeed(null, "residential"))
        assertEquals(60 to "kelas", OverpassAndMapsResolver.parseOsmMaxspeed("", "primary"))

        val sampleHtml = """
            <meta property="og:title" content="SPKLU PLN Gambir · Jakarta Pusat">
            <script>window.DATA=[[[null,null,-6.17654,106.83045]],"0x2e69f5d2e764b12d:0x3d2ad6e1e0e9d846"];</script>
        """.trimIndent()
        val fid = OverpassAndMapsResolver.findFeatureId(sampleHtml)
        assertEquals("0x2e69f5d2e764b12d:0x3d2ad6e1e0e9d846", fid)

        val pt = OverpassAndMapsResolver.extractCoordsFromText(sampleHtml, "0x3d2ad6e1e0e9d846")
        assertNotNull(pt)
        assertEquals(-6.17654, pt!!.lat, 0.0001)
        assertEquals(106.83045, pt.lng, 0.0001)

        val slug = OverpassAndMapsResolver.extractPlaceNameSlug("https://www.google.com/maps/place/Alun-Alun+Bandung/@-6.9218,107.607,17z")
        assertEquals("Alun-Alun Bandung", slug)
    }

    @Test
    fun exportTripGpxIncludesIsoTimestampsAndMetadata() {
        val trip = TripRecord(
            id = "trip_test_1",
            startTimeMs = 1_700_000_000_000L,
            endTimeMs = 1_700_000_600_000L,
            distanceKm = 5.4,
            energyWh = 190.0,
            regenWh = 15.0,
            avgSpeedKmh = 32.4,
            maxSpeedKmh = 58.0,
            maxPowerW = 2400.0,
            startArea = "Gambir",
            endArea = "Sudirman",
            pathPoints = listOf(GeoPointX(-6.1754, 106.8272), GeoPointX(-6.2088, 106.8229))
        )
        val gpx = RoutePhysics.exportTripGpx(trip)
        assertTrue(gpx.contains("<metadata>"))
        assertTrue(gpx.contains("<type>Motorcycling</type>"))
        assertTrue(gpx.contains("<time>2023-11-14T"))
        assertTrue(gpx.contains("lat=\"-6.175400\""))
    }
}

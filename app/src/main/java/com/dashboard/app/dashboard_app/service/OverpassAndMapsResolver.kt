package com.dashboard.app.dashboard_app.service

import com.dashboard.app.dashboard_app.engine.RoutePhysics
import com.dashboard.app.dashboard_app.model.GeoPointX
import com.dashboard.app.dashboard_app.model.RoadHazard
import com.dashboard.app.dashboard_app.model.RoadHazardType
import com.dashboard.app.dashboard_app.model.RoadSpeedLimitState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class ResolvedMapsLocation(
    val lat: Double,
    val lng: Double,
    val label: String = ""
)

object OverpassAndMapsResolver {
    private val OVERPASS_ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )

    private const val CHROME_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    fun findFeatureId(vararg texts: String?): String? {
        val re = Regex("""(0x[0-9a-fA-F]+:0x[0-9a-fA-F]+)""")
        for (t in texts) {
            if (t.isNullOrBlank()) continue
            re.find(t)?.let { return it.groupValues[1] }
        }
        return null
    }

    fun extractPlaceNameSlug(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val m = Regex("""/maps/place/([^/@?]+)""").find(url) ?: return ""
        return runCatching {
            URLDecoder.decode(m.groupValues[1], "UTF-8").replace('+', ' ').trim()
        }.getOrDefault("")
    }

    private fun extractOgTitlePlace(html: String?): String {
        if (html.isNullOrBlank()) return ""
        val m = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)
            ?: Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:title["']""", RegexOption.IGNORE_CASE).find(html)
            ?: return ""
        val raw = m.groupValues[1].trim()
        if (raw.equals("Google Maps", true) || raw.startsWith("Google Maps", true)) return ""
        return raw.substringBefore(" · ").trim().take(60)
    }

    private fun isPlausibleCoord(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (lat !in -85.0..85.0 || lng !in -180.0..180.0) return false
        // Skip default globe/zero fallbacks
        if (abs(lat) < 0.001 && abs(lng) < 0.001) return false
        return true
    }

    fun extractCoordsFromText(text: String?, fidB: String? = null): GeoPointX? {
        if (text.isNullOrBlank()) return null

        // If fidB exists, look for [null, null, lat, lng] or !3d!4d near fidB first
        if (!fidB.isNullOrBlank()) {
            val fidIdx = text.indexOf(fidB)
            if (fidIdx >= 0) {
                val win = text.substring(maxOf(0, fidIdx - 400), minOf(text.length, fidIdx + 800))
                val nearArr = Regex("""\[null,null,(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)\]""").find(win)
                if (nearArr != null) {
                    val lat = nearArr.groupValues[1].toDoubleOrNull()
                    val lng = nearArr.groupValues[2].toDoubleOrNull()
                    if (lat != null && lng != null && isPlausibleCoord(lat, lng)) return GeoPointX(lat, lng)
                }
            }
        }

        val patterns = listOf(
            Regex("""!3d(-?\d{1,2}\.\d+)!4d(-?\d{1,3}\.\d+)"""),
            Regex("""@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)"""),
            Regex("""center=(-?\d{1,2}\.\d+)(?:%2C|,)(-?\d{1,3}\.\d+)"""),
            Regex("""[?&](?:ll|q)=(-?\d{1,2}\.\d+)(?:%2C|,)(-?\d{1,3}\.\d+)"""),
            Regex(""""lat"\s*:\s*(-?\d{1,2}\.\d+)\s*,\s*"(?:lng|lon)"\s*:\s*(-?\d{1,3}\.\d+)"""),
            Regex("""\[null,null,(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)\]""")
        )
        for (re in patterns) {
            val m = re.find(text) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull()
            val lng = m.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && isPlausibleCoord(lat, lng)) {
                return GeoPointX(lat, lng)
            }
        }
        return null
    }

    private fun fetchUrlWithHeaders(urlStr: String, ua: String, cookie: String? = null, timeoutMs: Int = 8_500): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", ua)
                if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader().use { it.readText() }.take(220_000)
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun lookupPlaceByFid(fid: String, fidB: String?, queryHint: String): ResolvedMapsLocation? {
        // 1. /maps/preview/place endpoint (does not require API key)
        val previewUrl = "https://www.google.com/maps/preview/place?authuser=0&hl=id&gl=id&pb=" +
            URLEncoder.encode("!1m2!1s$fid!2s!12m4!2m2!1i3840!2i2160!3m1!1i10", "UTF-8")
        fetchUrlWithHeaders(previewUrl, CHROME_DESKTOP_UA, "CONSENT=YES+cb")?.let { body ->
            extractCoordsFromText(body, fidB)?.let { gp ->
                return ResolvedMapsLocation(gp.lat, gp.lng, queryHint)
            }
        }

        // 2. Fallback tbm=map search using place name slug or fid
        val q = queryHint.ifBlank { fid }
        val searchUrl = "https://www.google.com/search?tbm=map&authuser=0&hl=id&gl=id&q=" +
            URLEncoder.encode(q, "UTF-8") +
            "&pb=!4m12!1m3!1d5000!2d107!3d-6.2!2m3!1f0!2f0!3f0!3m2!1i1280!2i720!4f13.1"
        fetchUrlWithHeaders(searchUrl, CHROME_DESKTOP_UA, "CONSENT=YES+cb")?.let { body ->
            extractCoordsFromText(body, fidB)?.let { gp ->
                return ResolvedMapsLocation(gp.lat, gp.lng, queryHint)
            }
        }
        return null
    }

    suspend fun resolveMapsUrlDeep(rawUrl: String): ResolvedMapsLocation? = withContext(Dispatchers.IO) {
        val urlMatch = Regex("""https?://\S+""").find(rawUrl.trim())?.value ?: return@withContext null
        var current = urlMatch
        var lastHtml: String? = null
        try {
            repeat(6) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(current).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 8_000
                        readTimeout = 8_000
                        setRequestProperty("User-Agent", CHROME_DESKTOP_UA)
                        setRequestProperty("Cookie", "CONSENT=YES+cb")
                    }
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val loc = conn.getHeaderField("Location") ?: return@repeat
                        current = if (loc.startsWith("/")) {
                            val u = URL(current)
                            "${u.protocol}://${u.host}$loc"
                        } else loc
                    } else if (code == HttpURLConnection.HTTP_OK) {
                        lastHtml = conn.inputStream.bufferedReader().use { it.readText() }.take(220_000)
                        return@repeat
                    } else {
                        return@repeat
                    }
                } finally {
                    conn?.disconnect()
                }
            }

            val fid = findFeatureId(current, lastHtml)
            val fidB = fid?.substringAfter(":")?.takeIf { it.startsWith("0x") }
            val slugName = extractPlaceNameSlug(current).ifBlank { extractOgTitlePlace(lastHtml) }

            extractCoordsFromText(current, fidB)?.let { gp ->
                return@withContext ResolvedMapsLocation(gp.lat, gp.lng, slugName)
            }
            extractCoordsFromText(lastHtml, fidB)?.let { gp ->
                return@withContext ResolvedMapsLocation(gp.lat, gp.lng, slugName)
            }

            if (fid != null) {
                lookupPlaceByFid(fid, fidB, slugName)?.let { return@withContext it }
            }

            // Multi-UA page scrape fallback (bot UAs often receive SSR og:image center=LAT,LNG)
            val uas = listOf("facebookexternalhit/1.1", "Twitterbot/1.0", CHROME_DESKTOP_UA)
            for (ua in uas) {
                val html = fetchUrlWithHeaders(current, ua, "CONSENT=YES+cb") ?: continue
                val label = slugName.ifBlank { extractOgTitlePlace(html) }
                extractCoordsFromText(html, fidB)?.let { gp ->
                    return@withContext ResolvedMapsLocation(gp.lat, gp.lng, label)
                }
            }

            if (slugName.isNotBlank()) {
                val places = RemoteApisService.searchPlaces(slugName)
                places.firstOrNull()?.let { p ->
                    return@withContext ResolvedMapsLocation(p.lat, p.lng, p.name)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun parseOsmMaxspeed(maxspeedTag: String?, highwayTag: String?): Pair<Int, String>? {
        val raw = maxspeedTag?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            Regex("""(\d+)""").find(raw)?.let { m ->
                var n = m.groupValues[1].toIntOrNull() ?: 0
                if (raw.contains("mph", ignoreCase = true)) {
                    n = (n * 1.60934).roundToInt()
                }
                if (n in 10..130) return n to "osm"
            }
            if (raw.contains("urban", ignoreCase = true)) return 50 to "osm"
            if (raw.contains("rural", ignoreCase = true)) return 80 to "osm"
        }
        val hw = highwayTag?.lowercase(Locale.US).orEmpty()
        val classLimit = when (hw) {
            "living_street" -> 15
            "service" -> 25
            "residential", "unclassified" -> 30
            "tertiary", "tertiary_link" -> 40
            "secondary", "secondary_link", "trunk_link" -> 50
            "primary", "primary_link", "trunk" -> 60
            "motorway" -> 80
            else -> null
        } ?: return null
        return classLimit to "kelas"
    }

    private fun fetchOverpassJson(query: String, timeoutMs: Int = 8_000): JSONObject? {
        val form = "data=" + URLEncoder.encode(query, "UTF-8")
        for (ep in OVERPASS_ENDPOINTS) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(ep).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                    setRequestProperty("User-Agent", "DashboardAppEV/1.0")
                }
                conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    return JSONObject(body)
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    suspend fun fetchRoadSpeedLimit(lat: Double, lng: Double): RoadSpeedLimitState? = withContext(Dispatchers.IO) {
        val query = String.format(
            Locale.US,
            """[out:json][timeout:6];way(around:45,%.5f,%.5f)["highway"~"motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service"];out tags center 6;""",
            lat,
            lng
        )
        val json = fetchOverpassJson(query, timeoutMs = 7_500) ?: return@withContext null
        val elements = json.optJSONArray("elements") ?: return@withContext null
        val userPt = GeoPointX(lat, lng)
        var best: RoadSpeedLimitState? = null
        var bestDistKm = Double.MAX_VALUE

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tags = el.optJSONObject("tags") ?: continue
            val parsed = parseOsmMaxspeed(
                tags.optString("maxspeed", ""),
                tags.optString("highway", "")
            ) ?: continue
            val center = el.optJSONObject("center")
            val clat = center?.optDouble("lat", lat) ?: lat
            val clng = center?.optDouble("lon", lng) ?: lng
            val dKm = RoutePhysics.haversineKm(userPt, GeoPointX(clat, clng))
            if (dKm < bestDistKm) {
                bestDistKm = dKm
                best = RoadSpeedLimitState(
                    limitKmh = parsed.first,
                    source = parsed.second,
                    roadName = tags.optString("name", ""),
                    highwayClass = tags.optString("highway", "")
                )
            }
        }
        best
    }

    suspend fun fetchOsmHazards(lat: Double, lng: Double): List<RoadHazard> = withContext(Dispatchers.IO) {
        val query = String.format(
            Locale.US,
            """[out:json][timeout:8];(""" +
                """node(around:1300,%.4f,%.4f)["traffic_calming"~"bump|hump|table|rumble_strip"];""" +
                """way(around:1300,%.4f,%.4f)["ford"="yes"];""" +
                """way(around:1300,%.4f,%.4f)["flood_prone"="yes"];""" +
                """way(around:1300,%.4f,%.4f)["smoothness"~"bad|very_bad|horrible|very_horrible|impassable"];""" +
                """);out center 35;""",
            lat, lng, lat, lng, lat, lng, lat, lng
        )
        val json = fetchOverpassJson(query, timeoutMs = 8_500) ?: return@withContext emptyList()
        val elements = json.optJSONArray("elements") ?: JSONArray()
        val now = System.currentTimeMillis()
        val out = ArrayList<RoadHazard>(elements.length())
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val center = el.optJSONObject("center")
            val elLat = if (el.has("lat") && !el.isNull("lat")) el.optDouble("lat", Double.NaN)
            else center?.optDouble("lat", Double.NaN) ?: Double.NaN
            val elLng = if (el.has("lon") && !el.isNull("lon")) el.optDouble("lon", Double.NaN)
            else center?.optDouble("lon", Double.NaN) ?: Double.NaN
            if (!elLat.isFinite() || !elLng.isFinite()) continue
            val tags = el.optJSONObject("tags") ?: JSONObject()
            val (type, defaultNote) = when {
                tags.has("traffic_calming") -> RoadHazardType.POLISI_TIDUR to "Polisi tidur OSM"
                tags.optString("ford") == "yes" || tags.optString("flood_prone") == "yes" ->
                    RoadHazardType.BANJIR to "Area rawan genangan OSM"
                else -> RoadHazardType.RUSAK to "Permukaan jalan rusak OSM"
            }
            val note = tags.optString("name", "").ifBlank { defaultNote }
            out.add(
                RoadHazard(
                    id = "osm_${el.opt("id")}",
                    typeId = type.id,
                    lat = elLat,
                    lng = elLng,
                    note = note,
                    tsMs = now,
                    expMs = now + 3_600_000L,
                    by = "OSM",
                    src = "osm"
                )
            )
        }
        out
    }
}

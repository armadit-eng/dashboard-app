package com.dashboard.app.dashboard_app.service

import com.dashboard.app.dashboard_app.model.DEFAULT_APP_UPDATE_URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val latestVersionName: String,
    val latestVersionCode: Int? = null,
    val releaseTitle: String = "",
    val changelog: String = "",
    val updateUrl: String = "",
    val publishedAt: String = ""
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object AppUpdateService {
    private const val USER_AGENT = "DashboardAppEV/1.0 (com.dashboard.app.dashboard_app)"
    private val digitSegmentRegex = Regex("""\d+""")

    fun normalizeVersionParts(version: String): List<Int> {
        val cleaned = version.trim().removePrefix("v").removePrefix("V")
        val core = cleaned.substringBefore('-').substringBefore('+')
        return digitSegmentRegex.findAll(core).mapNotNull { it.value.toIntOrNull() }.toList()
    }

    fun isRemoteVersionNewer(
        currentVersionName: String,
        currentVersionCode: Int,
        remoteVersionName: String,
        remoteVersionCode: Int?
    ): Boolean {
        if (remoteVersionCode != null && remoteVersionCode > 0) {
            if (remoteVersionCode > currentVersionCode) return true
            if (remoteVersionCode < currentVersionCode) return false
        }
        val curParts = normalizeVersionParts(currentVersionName)
        val remParts = normalizeVersionParts(remoteVersionName)
        if (remParts.isEmpty()) return false
        val maxLen = maxOf(curParts.size, remParts.size)
        for (i in 0 until maxLen) {
            val cVal = curParts.getOrElse(i) { 0 }
            val rVal = remParts.getOrElse(i) { 0 }
            if (rVal > cVal) return true
            if (rVal < cVal) return false
        }
        return false
    }

    fun sanitizeUpdateUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("market://", ignoreCase = true)
        ) {
            trimmed
        } else {
            ""
        }
    }

    fun resolveApiFeedUrl(raw: String?): String {
        val clean = sanitizeUpdateUrl(raw).ifBlank { DEFAULT_APP_UPDATE_URL }
        val ghMatch = Regex("""^https?://(?:www\.)?github\.com/([^/]+)/([^/]+?)(?:\.git|/releases.*|/)?$""", RegexOption.IGNORE_CASE)
            .find(clean)
        return if (ghMatch != null) {
            val owner = ghMatch.groupValues[1]
            val repo = ghMatch.groupValues[2]
            "https://api.github.com/repos/$owner/$repo/releases/latest"
        } else {
            clean
        }
    }

    private fun JsonObject.optString(key: String): String {
        val prim = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: return ""
        return prim.content
    }

    private fun JsonObject.optPositiveInt(key: String): Int? {
        val prim = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: return null
        return prim.intOrNull?.takeIf { it > 0 }
    }

    fun parseUpdatePayload(jsonBody: String, fallbackUrl: String): AppUpdateInfo? {
        val body = jsonBody.trim()
        if (!body.startsWith("{")) return null
        return try {
            val obj = Json.parseToJsonElement(body).jsonObject
            val tagOrVersion = obj.optString("tag_name")
                .ifBlank { obj.optString("versionName") }
                .ifBlank { obj.optString("version") }
                .trim()
            val vCode = obj.optPositiveInt("versionCode") ?: obj.optPositiveInt("version_code")
            if (tagOrVersion.isBlank() && vCode == null) return null

            val displayVersion = tagOrVersion.removePrefix("v").removePrefix("V").ifBlank {
                vCode?.let { "Build $it" } ?: return null
            }
            val title = obj.optString("name")
                .ifBlank { obj.optString("title") }
                .ifBlank { "Versi $displayVersion" }
                .trim()
            val changelog = obj.optString("body")
                .ifBlank { obj.optString("changelog") }
                .ifBlank { obj.optString("notes") }
                .trim()
            val url = sanitizeUpdateUrl(
                obj.optString("html_url")
                    .ifBlank { obj.optString("updateUrl") }
                    .ifBlank { obj.optString("url") }
                    .ifBlank { fallbackUrl }
            ).ifBlank { "https://github.com/armadit-eng/dashboard-app/releases" }

            val published = obj.optString("published_at")
                .ifBlank { obj.optString("releasedAt") }
                .trim()

            AppUpdateInfo(
                latestVersionName = displayVersion,
                latestVersionCode = vCode,
                releaseTitle = title,
                changelog = changelog,
                updateUrl = url,
                publishedAt = published
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun checkForUpdate(
        feedUrl: String,
        currentVersionName: String,
        currentVersionCode: Int
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (TileCacheService.offlineOnly) {
            return@withContext UpdateCheckResult.Error("Mode offline aktif.")
        }
        val targetUrl = resolveApiFeedUrl(feedUrl)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 9_000
                readTimeout = 9_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/vnd.github+json, application/json")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return@withContext UpdateCheckResult.UpToDate
            }
            if (code != HttpURLConnection.HTTP_OK) {
                return@withContext UpdateCheckResult.Error("Server pembaruan merespons HTTP $code.")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val fallbackPage = if (targetUrl.contains("api.github.com/repos/")) {
                val repoPart = targetUrl.substringAfter("api.github.com/repos/").substringBefore("/releases")
                "https://github.com/$repoPart/releases/latest"
            } else targetUrl
            val parsed = parseUpdatePayload(text, fallbackPage)
                ?: return@withContext UpdateCheckResult.Error("Format respons pembaruan tidak dikenali.")

            if (isRemoteVersionNewer(
                    currentVersionName = currentVersionName,
                    currentVersionCode = currentVersionCode,
                    remoteVersionName = parsed.latestVersionName,
                    remoteVersionCode = parsed.latestVersionCode
                )
            ) {
                UpdateCheckResult.UpdateAvailable(parsed)
            } else {
                UpdateCheckResult.UpToDate
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Gagal memeriksa pembaruan: ${e.message ?: "kesalahan jaringan"}")
        } finally {
            conn?.disconnect()
        }
    }
}

package io.github.zopulus.ffc.ui

import io.github.zopulus.ffc.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

internal data class AppUpdateInfo(
    val versionLabel: String,
    val changelog: String,
    val downloadUrl: String,
)

internal sealed interface UpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object NoReleaseYet : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

internal object AppUpdateChecker {
    const val GITHUB_REPO_URL = "https://github.com/zopulus/fcmfix-coloros17"
    const val AFDIAN_SPONSOR_URL = "https://afdian.com/a/zopulus/plan"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/zopulus/fcmfix-coloros17/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private val TAG_CODE_REGEX = Regex("""^v?(\d{8,10})-(\d+)$""", RegexOption.IGNORE_CASE)
    private val PLAIN_VERSION_CODE_REGEX = Regex("""^v?(\d{2,6})$""", RegexOption.IGNORE_CASE)
    private val TITLE_VERSION_CODE_REGEX = Regex("""\(v(\d{2,6})\)""", RegexOption.IGNORE_CASE)
    private val ASSET_CODE_REGEX = Regex("""fcmfix-\d{8,10}-(\d+)-""", RegexOption.IGNORE_CASE)
    private val DIGITS_REGEX = Regex("""\d{8,10}""")

    suspend fun checkLatestRelease(
        currentVersionName: String = BuildConfig.VERSION_NAME,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("User-Agent", "Fcmfix-ColorOS17/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@withContext UpdateCheckResult.NoReleaseYet
                }
                if (code !in 200..299) {
                    return@withContext UpdateCheckResult.Failed("HTTP $code")
                }
                val body = readBody(conn)
                val json = JSONObject(body)
                if (json.optBoolean("draft", false)) {
                    return@withContext UpdateCheckResult.NoReleaseYet
                }
                val tagName = json.optString("tag_name", "").trim()
                if (tagName.isEmpty()) {
                    return@withContext UpdateCheckResult.NoReleaseYet
                }
                val releaseName = json.optString("name", "").trim()
                val htmlUrl = json.optString("html_url", GITHUB_REPO_URL)
                    .trim()
                    .takeIf { it.startsWith("https://") }
                    ?: GITHUB_REPO_URL

                var apkUrl: String? = null
                var assetVersionCode: Int? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        val lower = name.lowercase()
                        val dl = asset.optString("browser_download_url", "").trim()
                        if (!dl.startsWith("https://") || !lower.endsWith(".apk")) continue
                        val arm64 = "arm64-v8a" in lower
                        if (arm64 || "universal" in lower) {
                            apkUrl = dl
                            assetVersionCode = ASSET_CODE_REGEX.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()
                            if (arm64) break
                        }
                    }
                }

                if (!isRemoteNewer(currentVersionName, currentVersionCode, tagName, releaseName, assetVersionCode)) {
                    return@withContext UpdateCheckResult.UpToDate
                }

                val versionLabel = releaseName.ifBlank { tagName.removePrefix("v").removePrefix("V") }
                UpdateCheckResult.UpdateAvailable(
                    AppUpdateInfo(
                        versionLabel = versionLabel,
                        changelog = json.optString("body", "").trim(),
                        downloadUrl = apkUrl ?: htmlUrl,
                    )
                )
            } finally {
                conn.disconnect()
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            UpdateCheckResult.Failed(error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName)
        }
    }

    internal fun isRemoteNewer(
        currentVersionName: String,
        currentVersionCode: Int,
        remoteTag: String,
        remoteName: String,
        assetVersionCode: Int?,
    ): Boolean {
        val remoteCode = TAG_CODE_REGEX.matchEntire(remoteTag)?.groupValues?.getOrNull(2)?.toIntOrNull()
            ?: assetVersionCode
            ?: PLAIN_VERSION_CODE_REGEX.matchEntire(remoteTag)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: TITLE_VERSION_CODE_REGEX.find(remoteName)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (remoteCode != null && currentVersionCode > 0) {
            return remoteCode > currentVersionCode
        }
        val remoteStamp = normalizeDateBuild(remoteTag) ?: normalizeDateBuild(remoteName)
        val currentStamp = normalizeDateBuild(currentVersionName)
        if (remoteStamp != null && currentStamp != null) {
            return remoteStamp > currentStamp
        }
        return false
    }

    private fun normalizeDateBuild(raw: String): Long? {
        val digits = DIGITS_REGEX.find(raw)?.value ?: return null
        val normalized = if (digits.length == 8) "${digits}00" else digits
        return normalized.toLongOrNull()
    }

    private fun readBody(conn: HttpURLConnection): String {
        val rawStream: InputStream = conn.inputStream
        val stream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) {
            GZIPInputStream(rawStream)
        } else {
            rawStream
        }
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }
}

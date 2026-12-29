package com.pulsetv.app.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Current UI state for the explicit 1-tap GitHub Release update checker. */
sealed interface UpdateCheckUiState {
    data object Idle : UpdateCheckUiState

    data object Checking : UpdateCheckUiState

    data class UpToDate(
        val currentVersion: String,
        val currentSha: String
    ) : UpdateCheckUiState

    data class UpdateAvailable(
        val latestVersion: String,
        val latestSha: String,
        val apkName: String,
        val apkDownloadUrl: String,
        val sha256Hex: String?,
        val publishedAt: String?
    ) : UpdateCheckUiState

    data class Error(
        val message: String
    ) : UpdateCheckUiState
}

/** Abstraction for checking the latest signed APK on GitHub Releases. */
fun interface ReleaseUpdateChecker {
    suspend fun checkLatest(
        installedVersionName: String,
        installedGitSha: String
    ): UpdateCheckUiState
}

/**
 * Queries the official `jqnunley42/PulseTV` `latest` GitHub Release over HTTPS (no background polling,
 * zero extra permissions) and verifies download URLs stay strictly pinned to `https://github.com/jqnunley42/PulseTV/`.
 */
class GithubReleaseUpdateChecker(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fetchText: (String, String) -> String = ::defaultFetchHttpsText
) : ReleaseUpdateChecker {
    override suspend fun checkLatest(
        installedVersionName: String,
        installedGitSha: String
    ): UpdateCheckUiState =
        withContext(ioDispatcher) {
            try {
                val releaseJson = fetchText(LATEST_RELEASE_API_URL, "application/vnd.github+json")
                val parsed = parseReleaseMetadata(releaseJson)
                val sha256 =
                    parsed.checksumDownloadUrl?.let { sumsUrl ->
                        runCatching {
                            val sumsBody = fetchText(sumsUrl, "text/plain")
                            extractApkSha256(sumsBody, parsed.apkName)
                        }.getOrNull()
                    }
                evaluateUpdateState(
                    installedVersionName = installedVersionName,
                    installedGitSha = installedGitSha,
                    release = parsed,
                    sha256Hex = sha256
                )
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: IllegalArgumentException) {
                UpdateCheckUiState.Error(ex.message ?: "Invalid release metadata from GitHub.")
            } catch (ex: IOException) {
                UpdateCheckUiState.Error("Could not check GitHub Releases (${ex.javaClass.simpleName}).")
            }
        }

    companion object {
        const val LATEST_RELEASE_API_URL: String =
            "https://api.github.com/repos/jqnunley42/PulseTV/releases/tags/latest"
        private const val ALLOWED_DOWNLOAD_PREFIX: String =
            "https://github.com/jqnunley42/PulseTV/releases/download/"
        private const val CONNECT_TIMEOUT_MS: Int = 5_000
        private const val READ_TIMEOUT_MS: Int = 6_000
        private const val MAX_RESPONSE_BYTES: Int = 128 * 1024
        private val APK_FILENAME_REGEX =
            Regex("^PulseTV-v([0-9]+\\.[0-9]+\\.[0-9]+)-([0-9a-fA-F]{7,40})\\.apk$")
        private val SHA256_LINE_REGEX = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")

        private val json =
            Json {
                ignoreUnknownKeys = true
            }

        internal data class ParsedReleaseAsset(
            val apkName: String,
            val apkDownloadUrl: String,
            val versionName: String,
            val shortSha: String,
            val publishedAt: String?,
            val checksumDownloadUrl: String?
        )

        @Serializable
        private data class GithubReleaseDto(
            @SerialName("published_at")
            val publishedAt: String? = null,
            val assets: List<GithubAssetDto> = emptyList()
        )

        @Serializable
        private data class GithubAssetDto(
            val name: String = "",
            @SerialName("browser_download_url")
            val browserDownloadUrl: String = ""
        )

        internal fun parseReleaseMetadata(rawJson: String): ParsedReleaseAsset {
            val dto =
                try {
                    json.decodeFromString(GithubReleaseDto.serializer(), rawJson)
                } catch (ex: SerializationException) {
                    throw IllegalArgumentException("Malformed GitHub release JSON", ex)
                }
            val apkAsset =
                requireNotNull(dto.assets.firstOrNull { asset -> APK_FILENAME_REGEX.matches(asset.name) }) {
                    "No signed PulseTV APK asset found on latest release."
                }
            require(apkAsset.browserDownloadUrl.startsWith(ALLOWED_DOWNLOAD_PREFIX)) {
                "Rejected untrusted APK download origin."
            }
            val match =
                requireNotNull(APK_FILENAME_REGEX.matchEntire(apkAsset.name)) {
                    "Unrecognized APK asset version tag."
                }
            val sumsAsset =
                dto.assets.firstOrNull { asset ->
                    asset.name == "SHA256SUMS.txt" &&
                        asset.browserDownloadUrl.startsWith(ALLOWED_DOWNLOAD_PREFIX)
                }
            return ParsedReleaseAsset(
                apkName = apkAsset.name,
                apkDownloadUrl = apkAsset.browserDownloadUrl,
                versionName = match.groupValues[1],
                shortSha = match.groupValues[2].lowercase().take(7),
                publishedAt = dto.publishedAt,
                checksumDownloadUrl = sumsAsset?.browserDownloadUrl
            )
        }

        internal fun extractApkSha256(
            sumsContent: String,
            apkName: String
        ): String? =
            sumsContent
                .lineSequence()
                .map { it.trim() }
                .mapNotNull { line -> SHA256_LINE_REGEX.matchEntire(line) }
                .firstOrNull { match -> match.groupValues[2].trim() == apkName }
                ?.groupValues
                ?.get(1)
                ?.lowercase()

        internal fun evaluateUpdateState(
            installedVersionName: String,
            installedGitSha: String,
            release: ParsedReleaseAsset,
            sha256Hex: String?
        ): UpdateCheckUiState {
            val currentSemver = parseSemver(installedVersionName)
            val remoteSemver = parseSemver(release.versionName)
            val cleanLocalSha = installedGitSha.trim().lowercase()
            val semverComparison = compareSemver(remoteSemver, currentSemver)
            val isNewer =
                when {
                    semverComparison > 0 -> true
                    semverComparison < 0 -> false
                    cleanLocalSha == "local" || cleanLocalSha.isEmpty() -> false
                    else -> cleanLocalSha != release.shortSha
                }
            return if (isNewer) {
                UpdateCheckUiState.UpdateAvailable(
                    latestVersion = release.versionName,
                    latestSha = release.shortSha,
                    apkName = release.apkName,
                    apkDownloadUrl = release.apkDownloadUrl,
                    sha256Hex = sha256Hex,
                    publishedAt = release.publishedAt
                )
            } else {
                UpdateCheckUiState.UpToDate(
                    currentVersion = installedVersionName,
                    currentSha = cleanLocalSha.ifEmpty { release.shortSha }
                )
            }
        }

        private fun parseSemver(version: String): Triple<Int, Int, Int> {
            val parts = version.trim().removePrefix("v").split(".")
            val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
            return Triple(major, minor, patch)
        }

        private fun compareSemver(
            left: Triple<Int, Int, Int>,
            right: Triple<Int, Int, Int>
        ): Int =
            when {
                left.first != right.first -> left.first.compareTo(right.first)
                left.second != right.second -> left.second.compareTo(right.second)
                else -> left.third.compareTo(right.third)
            }

        private fun defaultFetchHttpsText(
            urlString: String,
            acceptHeader: String
        ): String {
            val url = URL(urlString)
            require(url.protocol.equals("https", ignoreCase = true)) { "HTTPS required" }
            val connection = (url.openConnection() as HttpsURLConnection)
            return try {
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("Accept", acceptHeader)
                connection.setRequestProperty("User-Agent", "PulseTV-Android-Updater")
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    throw IOException("HTTP $status")
                }
                readBoundedUtf8(connection.inputStream, MAX_RESPONSE_BYTES)
            } finally {
                connection.disconnect()
            }
        }

        private fun readBoundedUtf8(
            input: InputStream,
            maxBytes: Int
        ): String =
            input.use { stream ->
                val buffer = ByteArray(4096)
                var total = 0
                val chunks = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Response exceeded $maxBytes bytes")
                    }
                    chunks.write(buffer, 0, read)
                }
                chunks.toByteArray().decodeToString()
            }
    }
}

package com.pulsetv.app

import com.pulsetv.app.update.GithubReleaseUpdateChecker
import com.pulsetv.app.update.UpdateCheckUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReleaseUpdateCheckerTest {
    private val releaseJson =
        """
        {
          "published_at": "2026-12-28T18:00:00Z",
          "assets": [
            {
              "name": "PulseTV-v1.1.0-a1b2c3d.apk",
              "browser_download_url": "https://github.com/jqnunley42/PulseTV/releases/download/latest/PulseTV-v1.1.0-a1b2c3d.apk"
            },
            {
              "name": "SHA256SUMS.txt",
              "browser_download_url": "https://github.com/jqnunley42/PulseTV/releases/download/latest/SHA256SUMS.txt"
            }
          ]
        }
        """.trimIndent()

    private val expectedSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun detectsNewerSemverOrNewerCommitShaAndParsesSha256Sums() =
        runTest {
            val checker =
                GithubReleaseUpdateChecker(
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    fetchText = { url, _ ->
                        if (url.endsWith("SHA256SUMS.txt")) {
                            "$expectedSha256  PulseTV-v1.1.0-a1b2c3d.apk\n"
                        } else {
                            releaseJson
                        }
                    }
                )

            val fromOlderVersion = checker.checkLatest("1.0.0", "bbdb400")
            assertTrue(fromOlderVersion is UpdateCheckUiState.UpdateAvailable)
            val available = fromOlderVersion as UpdateCheckUiState.UpdateAvailable
            assertEquals("1.1.0", available.latestVersion)
            assertEquals("a1b2c3d", available.latestSha)
            assertEquals(expectedSha256, available.sha256Hex)

            val fromSameVersionOlderSha = checker.checkLatest("1.1.0", "9999999")
            assertTrue(fromSameVersionOlderSha is UpdateCheckUiState.UpdateAvailable)

            val alreadyCurrent = checker.checkLatest("1.1.0", "a1b2c3d")
            assertTrue(alreadyCurrent is UpdateCheckUiState.UpToDate)
        }

    @Test
    fun rejectsUntrustedApkDownloadDomain() =
        runTest {
            val maliciousJson =
                """
                {
                  "assets": [
                    {
                      "name": "PulseTV-v1.2.0-deadbee.apk",
                      "browser_download_url": "https://evil.example.com/PulseTV-v1.2.0-deadbee.apk"
                    }
                  ]
                }
                """.trimIndent()
            val checker =
                GithubReleaseUpdateChecker(
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    fetchText = { _, _ -> maliciousJson }
                )

            val state = checker.checkLatest("1.1.0", "a1b2c3d")
            assertTrue(state is UpdateCheckUiState.Error)
        }
}

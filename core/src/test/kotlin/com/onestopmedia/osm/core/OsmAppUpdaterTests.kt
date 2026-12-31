package com.onestopmedia.osm.core

import com.onestopmedia.osm.core.model.AppUpdateRelease
import com.onestopmedia.osm.core.storage.InMemoryKeyValueStorage
import com.onestopmedia.osm.core.storage.PlaybackPreferencesStore
import com.onestopmedia.osm.core.update.AppUpdateException
import com.onestopmedia.osm.core.update.AppUpdateProgress
import com.onestopmedia.osm.core.update.AppUpdateUrlPolicy
import com.onestopmedia.osm.core.update.OsmAppUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class OsmAppUpdaterTests {

    private val validSha256 = "a".repeat(64)
    private val validUrl = "https://github.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"

    private fun sampleRelease(
        version: String = "0.1.1",
        versionCode: Int = 2,
        url: String = validUrl,
        sha256: String = validSha256,
        size: Long = 200L * 1024L,
        notes: String = "应用内 OTA 更新测试",
    ) = AppUpdateRelease(
        version = version,
        versionCode = versionCode,
        url = url,
        sha256 = sha256,
        size = size,
        notes = notes,
    )

    @Test
    fun validateRelease_acceptsValidManifest() {
        OsmAppUpdater.validateRelease(sampleRelease())
    }

    @Test
    fun validateRelease_rejectsInvalidFieldsAndUntrustedUrls() {
        val invalidReleases = listOf(
            sampleRelease(version = "  "),
            sampleRelease(versionCode = 0),
            sampleRelease(versionCode = -1),
            sampleRelease(size = OsmAppUpdater.MIN_APK_BYTES - 1),
            sampleRelease(size = OsmAppUpdater.MAX_APK_BYTES + 1),
            sampleRelease(sha256 = "A".repeat(64)), // uppercase not allowed
            sampleRelease(sha256 = "a".repeat(63)), // wrong length
            sampleRelease(sha256 = "g".repeat(64)), // non-hex
            sampleRelease(url = "http://github.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://evil.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://github.com/other/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://user:pass@github.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://github.com:8443/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://github.com:443/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk"),
            sampleRelease(url = "https://github.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk?x=1"),
            sampleRelease(url = "https://github.com/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk#frag"),
            sampleRelease(url = "https://github.com/hbq0405/osm-android/releases/download/v0.1.1/../evil.apk"),
            sampleRelease(url = "https://github.com/hbq0405/osm-android/releases/download/v0.1.1/not-apk.zip"),
            sampleRelease(url = "https://objects.githubusercontent.com/hbq0405/osm-android/releases/download/v0.1.1/osm.apk"),
        )

        for (bad in invalidReleases) {
            assertThrows("Expected rejection for $bad", AppUpdateException::class.java) {
                OsmAppUpdater.validateRelease(bad)
            }
        }
    }

    @Test
    fun redirectUrlPolicy_allowsOnlyHttpsGithubAndGithubUserContent() {
        assertTrue(
            AppUpdateUrlPolicy.Production.isAllowedManifestOrRedirectUrl(
                "https://github.com/hbq0405/osm-android/releases/latest/download/update.json",
            ),
        )
        assertTrue(
            AppUpdateUrlPolicy.Production.isAllowedManifestOrRedirectUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/123?token=abc",
            ),
        )
        assertTrue(
            AppUpdateUrlPolicy.Production.isAllowedManifestOrRedirectUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/123",
            ),
        )

        val blocked = listOf(
            "http://github.com/hbq0405/osm-android/releases/latest/download/update.json",
            "http://objects.githubusercontent.com/file.apk",
            "https://evil.example.com/file.apk",
            "https://notgithubusercontent.com/file.apk",
            "https://github.com.evil.com/file.apk",
            "https://githubusercontent.com/file.apk",
            "https://user@objects.githubusercontent.com/file.apk",
            "https://objects.githubusercontent.com:8443/file.apk",
        )
        for (url in blocked) {
            assertFalse("Expected blocked redirect: $url", AppUpdateUrlPolicy.Production.isAllowedManifestOrRedirectUrl(url))
        }
    }

    @Test
    fun downloadApk_streamsThroughRedirectVerifiesSha256AndCleansOldFiles() = runTest {
        val server = MockWebServer()
        server.start()
        val cacheDir = Files.createTempDirectory("osm-updater-ok").toFile()
        try {
            val payload = ByteArray(150 * 1024) { idx -> ((idx * 31) and 0xFF).toByte() }
            val sha = sha256Hex(payload)

            val updatesDir = File(cacheDir, OsmAppUpdater.UPDATES_DIR_NAME).apply { mkdirs() }
            val staleApk = File(updatesDir, "osm-android-0.1.0.apk").apply { writeText("old-apk") }
            assertTrue(staleApk.exists())

            val downloadUrl = server.url("/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk").toString()
            val cdnUrl = server.url("/cdn/osm-android-0.1.1.apk").toString()

            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdnUrl))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload)),
            )

            val updater = OsmAppUpdater(
                userAgent = "OSM-Android/0.1.0 (Android)",
                urlPolicy = loopbackPolicy(server.port),
            )
            val release = sampleRelease(
                version = "0.1.1",
                versionCode = 2,
                url = downloadUrl,
                sha256 = sha,
                size = payload.size.toLong(),
            )

            val progressUpdates = mutableListOf<AppUpdateProgress>()
            var verifierCalled = false
            val resultFile = updater.downloadApk(
                release = release,
                cacheDir = cacheDir,
                onProgress = { progressUpdates += it },
                verifyPackage = { file, rel ->
                    verifierCalled = true
                    assertTrue(file.name.endsWith(".apk.tmp"))
                    assertEquals(rel.size, file.length())
                },
            )

            assertTrue(verifierCalled)
            assertEquals("osm-android-0.1.1.apk", resultFile.name)
            assertTrue(resultFile.isFile)
            assertEquals(payload.size.toLong(), resultFile.length())
            assertEquals(sha, OsmAppUpdater.sha256OfFile(resultFile))
            assertFalse("Stale APK should be cleaned up", staleApk.exists())
            assertFalse(File(updatesDir, "osm-android-0.1.1.apk.tmp").exists())
            assertTrue(progressUpdates.isNotEmpty())
            assertEquals(100, progressUpdates.last().percent)
            assertEquals(payload.size.toLong(), progressUpdates.last().downloadedBytes)

            // Verify zero credential/cookie leakage and unified User-Agent across both hops
            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            for (req in listOf(req1, req2)) {
                assertEquals("OSM-Android/0.1.0 (Android)", req.getHeader("User-Agent"))
                assertNull(req.getHeader("Authorization"))
                assertNull(req.getHeader("X-Emby-Token"))
                assertNull(req.getHeader("X-Emby-Authorization"))
                assertNull(req.getHeader("Cookie"))
            }
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun downloadApk_rejectsTamperedSha256AndDeletesTempFile() = runTest {
        val server = MockWebServer()
        server.start()
        val cacheDir = Files.createTempDirectory("osm-updater-tampered").toFile()
        try {
            val expected = ByteArray(120 * 1024) { 0x11 }
            val tampered = expected.copyOf().also { it[it.lastIndex] = 0x22 }
            val expectedSha = sha256Hex(expected)

            val downloadUrl = server.url("/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk").toString()
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(tampered)))

            val updater = OsmAppUpdater(
                userAgent = "OSM-Android/0.1.0 (Android)",
                urlPolicy = loopbackPolicy(server.port),
            )
            val release = sampleRelease(
                url = downloadUrl,
                sha256 = expectedSha,
                size = expected.size.toLong(),
            )

            val err = try {
                updater.downloadApk(release, cacheDir)
                fail("Expected AppUpdateException for tampered SHA-256")
                return@runTest
            } catch (e: AppUpdateException) {
                e
            }
            assertTrue(err.message.orEmpty().contains("校验失败"))

            val updatesDir = File(cacheDir, OsmAppUpdater.UPDATES_DIR_NAME)
            assertTrue(
                "No .tmp or .apk should remain after SHA-256 failure",
                updatesDir.listFiles().orEmpty().isEmpty(),
            )
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun downloadApk_rejectsOversizedOrTruncatedBodyAndDeletesTempFile() = runTest {
        val server = MockWebServer()
        server.start()
        val cacheDir = Files.createTempDirectory("osm-updater-size").toFile()
        try {
            val declaredBytes = 120 * 1024
            val truncated = ByteArray(declaredBytes - 512) { 0x33 }
            val oversized = ByteArray(declaredBytes + 512) { 0x44 }

            val downloadUrl = server.url("/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk").toString()
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(truncated)))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(oversized)))

            val updater = OsmAppUpdater(
                userAgent = "OSM-Android/0.1.0 (Android)",
                urlPolicy = loopbackPolicy(server.port),
            )
            val release = sampleRelease(
                url = downloadUrl,
                sha256 = validSha256,
                size = declaredBytes.toLong(),
            )

            repeat(2) {
                try {
                    updater.downloadApk(release, cacheDir)
                    fail("Expected AppUpdateException for size mismatch")
                } catch (e: AppUpdateException) {
                    assertTrue(e.message.orEmpty().contains("大小不符"))
                }
                val updatesDir = File(cacheDir, OsmAppUpdater.UPDATES_DIR_NAME)
                assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
            }
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun downloadApk_blocksUntrustedRedirectDuringDownload() = runTest {
        val server = MockWebServer()
        server.start()
        val cacheDir = Files.createTempDirectory("osm-updater-redirect").toFile()
        try {
            val downloadUrl = server.url("/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk").toString()
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "https://evil.example.com/fake.apk"),
            )

            val updater = OsmAppUpdater(
                userAgent = "OSM-Android/0.1.0 (Android)",
                urlPolicy = loopbackPolicy(server.port),
            )
            val release = sampleRelease(url = downloadUrl)

            try {
                updater.downloadApk(release, cacheDir)
                fail("Expected untrusted redirect to be rejected")
            } catch (e: AppUpdateException) {
                assertTrue(e.message.orEmpty().contains("不受信任"))
            }
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun downloadApk_cancellationCleansUpTempFile() = runTest {
        val server = MockWebServer()
        server.start()
        val cacheDir = Files.createTempDirectory("osm-updater-cancel").toFile()
        try {
            val payload = ByteArray(256 * 1024) { 0x55 }
            val downloadUrl = server.url("/hbq0405/osm-android/releases/download/v0.1.1/osm-android-0.1.1.apk").toString()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload))
                    .throttleBody(16 * 1024, 150, TimeUnit.MILLISECONDS),
            )

            val updater = OsmAppUpdater(
                userAgent = "OSM-Android/0.1.0 (Android)",
                urlPolicy = loopbackPolicy(server.port),
            )
            val release = sampleRelease(
                url = downloadUrl,
                sha256 = sha256Hex(payload),
                size = payload.size.toLong(),
            )

            var cancelled = false
            val job = launch {
                try {
                    updater.downloadApk(
                        release = release,
                        cacheDir = cacheDir,
                        onProgress = { progress ->
                            if (progress.downloadedBytes > 0) {
                                throw CancellationException("User cancelled")
                            }
                        },
                    )
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            job.join()

            assertTrue(cancelled)
            val updatesDir = File(cacheDir, OsmAppUpdater.UPDATES_DIR_NAME)
            assertTrue(
                "Cancelled download must remove temporary file",
                updatesDir.listFiles().orEmpty().isEmpty(),
            )
        } finally {
            server.shutdown()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun versionComparisonAndIgnoredPersistence_behaveAsExpected() {
        val store = PlaybackPreferencesStore(InMemoryKeyValueStorage())
        assertNull(store.ignoredUpdateVersionCode())

        val v2 = sampleRelease(version = "0.1.1", versionCode = 2)
        val v3 = sampleRelease(version = "0.1.2", versionCode = 3)

        // Current versionCode = 1 -> v2 is available and prompts on startup
        assertTrue(OsmAppUpdater.isUpdateAvailable(v2, currentVersionCode = 1))
        assertFalse(OsmAppUpdater.isUpdateAvailable(v2, currentVersionCode = 2))
        assertFalse(OsmAppUpdater.isUpdateAvailable(v2, currentVersionCode = 3))
        assertTrue(OsmAppUpdater.shouldPromptOnStartup(v2, currentVersionCode = 1, ignoredVersionCode = store.ignoredUpdateVersionCode()))

        // User ignores v2 -> startup prompt suppressed for v2, but still prompts for v3
        store.setIgnoredUpdateVersionCode(v2.versionCode)
        assertEquals(2, store.ignoredUpdateVersionCode())
        assertFalse(OsmAppUpdater.shouldPromptOnStartup(v2, currentVersionCode = 1, ignoredVersionCode = store.ignoredUpdateVersionCode()))
        assertTrue(OsmAppUpdater.shouldPromptOnStartup(v3, currentVersionCode = 1, ignoredVersionCode = store.ignoredUpdateVersionCode()))

        // Clearing ignored version restores prompt
        store.setIgnoredUpdateVersionCode(null)
        assertNull(store.ignoredUpdateVersionCode())
        assertTrue(OsmAppUpdater.shouldPromptOnStartup(v2, currentVersionCode = 1, ignoredVersionCode = store.ignoredUpdateVersionCode()))
    }

    private fun loopbackPolicy(port: Int): AppUpdateUrlPolicy = object : AppUpdateUrlPolicy {
        override fun isAllowedReleaseDownloadUrl(rawUrl: String): Boolean =
            rawUrl.startsWith("http://localhost:$port/hbq0405/osm-android/releases/download/") ||
                rawUrl.startsWith("http://127.0.0.1:$port/hbq0405/osm-android/releases/download/")

        override fun isAllowedManifestOrRedirectUrl(rawUrl: String): Boolean =
            rawUrl.startsWith("http://localhost:$port/") ||
                rawUrl.startsWith("http://127.0.0.1:$port/")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        OsmAppUpdater.toLowerHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}

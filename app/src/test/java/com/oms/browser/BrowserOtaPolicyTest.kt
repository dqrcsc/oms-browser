package com.oms.browser

import com.oms.browser.ota.BrowserOtaPolicy
import com.oms.browser.ota.OtaReleaseMetadata
import com.oms.browser.ota.OtaSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserOtaPolicyTest {

    @Test
    fun `parses Mac LAN ota-manifest json with relative downloadUrl and detects newer or hot-reload builds`() {
        val sampleBytes = "fake-apk-binary-payload-v040".toByteArray(Charsets.UTF_8)
        val sha = BrowserOtaPolicy.sha256Hex(sampleBytes)
        val json = """
            {
              "versionName": "0.4.0",
              "versionCode": 4,
              "downloadUrl": "/OmsBrowser-v0.4.0.apk",
              "sha256": "$sha",
              "sizeBytes": ${sampleBytes.size},
              "releaseNotes": "支持一键默认浏览器、语音直搜与自更新"
            }
        """.trimIndent()

        val meta = BrowserOtaPolicy.parseManifestJson(
            rawJson = json,
            source = OtaSource.MAC_LAN,
            manifestRequestUrl = "http://192.168.31.88:18680/ota-manifest.json"
        )
        assertEquals("0.4.0", meta.versionName)
        assertEquals(4L, meta.versionCode)
        assertEquals("http://192.168.31.88:18680/OmsBrowser-v0.4.0.apk", meta.downloadUrl)
        assertTrue(BrowserOtaPolicy.isUpdateNewer(meta, "0.3.0", 3L, null))
        assertFalse(BrowserOtaPolicy.isUpdateNewer(meta, "0.4.0", 4L, sha))
        // Different SHA-256 on same versionCode in MAC_LAN dev mode triggers hot update
        assertTrue(BrowserOtaPolicy.isUpdateNewer(meta, "0.4.0", 4L, "0".repeat(64)))
    }

    @Test
    fun `parses GitHub Releases latest JSON using asset digest or release body SHA-256 and enforces trusted redirects`() {
        val payload = "signed-release-apk-v050".toByteArray(Charsets.UTF_8)
        val sha = BrowserOtaPolicy.sha256Hex(payload)
        val releaseJson = """
            {
              "tag_name": "v0.5.0",
              "body": "新增能力说明\n\nSHA-256: `$sha`",
              "assets": [
                {
                  "name": "OmsBrowser-v0.5.0.apk",
                  "size": ${payload.size},
                  "digest": "sha256:$sha",
                  "browser_download_url": "https://github.com/dqrcsc/oms-browser/releases/download/v0.5.0/OmsBrowser-v0.5.0.apk"
                },
                {
                  "name": "ota-manifest.json",
                  "size": 256,
                  "browser_download_url": "https://github.com/dqrcsc/oms-browser/releases/download/v0.5.0/ota-manifest.json"
                }
              ]
            }
        """.trimIndent()

        val inspection = BrowserOtaPolicy.inspectGitHubLatestReleaseJson(releaseJson)
        assertNotNull(inspection.metadata)
        assertEquals("0.5.0", inspection.metadata!!.versionName)
        assertEquals(sha, inspection.metadata!!.sha256)
        assertEquals(
            "https://github.com/dqrcsc/oms-browser/releases/download/v0.5.0/ota-manifest.json",
            inspection.companionManifestUrl
        )

        val validRedirect = BrowserOtaPolicy.validateRedirectTarget(
            inspection.metadata!!,
            inspection.metadata!!.downloadUrl,
            "https://objects.githubusercontent.com/github-production-release-asset/12345"
        )
        assertTrue(validRedirect.startsWith("https://objects.githubusercontent.com/"))

        // Reject HTTP downgrade or untrusted third-party redirect
        assertThrows(IllegalArgumentException::class.java) {
            BrowserOtaPolicy.validateRedirectTarget(
                inspection.metadata!!,
                inspection.metadata!!.downloadUrl,
                "http://objects.githubusercontent.com/insecure.apk"
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            BrowserOtaPolicy.validateRedirectTarget(
                inspection.metadata!!,
                inspection.metadata!!.downloadUrl,
                "https://evil-cdn.example.com/OmsBrowser.apk"
            )
        }
    }

    @Test
    fun `streaming SHA-256 verifier and same-signature archive identity gate reject tampered or mismatched APKs`() {
        val raw = ByteArray(90_000) { ((it * 31) and 0xFF).toByte() }
        val sha = BrowserOtaPolicy.sha256Hex(raw)
        val meta = OtaReleaseMetadata(
            versionName = "0.4.0",
            versionCode = 4L,
            downloadUrl = "https://github.com/dqrcsc/oms-browser/releases/download/v0.4.0/OmsBrowser-v0.4.0.apk",
            sha256 = sha,
            sizeBytes = raw.size.toLong(),
            source = OtaSource.GITHUB_RELEASE
        )

        val out = ByteArrayOutputStream()
        val written = BrowserOtaPolicy.copyAndVerifySha256(ByteArrayInputStream(raw), out, meta)
        assertEquals(raw.size.toLong(), written)
        assertArrayEquals(raw, out.toByteArray())

        // Tamper 1 byte -> must fail SHA-256 check!
        val tampered = raw.copyOf().also { it[42] = (it[42].toInt() xor 0xFF).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            BrowserOtaPolicy.copyAndVerifySha256(ByteArrayInputStream(tampered), ByteArrayOutputStream(), meta)
        }

        // Same signer passes
        val trustedSigners = setOf("a1b2c3d4")
        BrowserOtaPolicy.validateArchiveIdentity(
            metadata = meta,
            archivePackageName = "com.oms.browser",
            installedPackageName = "com.oms.browser",
            archiveVersionName = "0.4.0",
            archiveVersionCode = 4L,
            installedVersionName = "0.3.0",
            installedVersionCode = 3L,
            archiveSignersHex = trustedSigners,
            installedSignersHex = trustedSigners
        )

        // Different signer must be rejected to preserve signature-level IPC with com.oms.client!
        assertThrows(IllegalArgumentException::class.java) {
            BrowserOtaPolicy.validateArchiveIdentity(
                metadata = meta,
                archivePackageName = "com.oms.browser",
                installedPackageName = "com.oms.browser",
                archiveVersionName = "0.4.0",
                archiveVersionCode = 4L,
                installedVersionName = "0.3.0",
                installedVersionCode = 3L,
                archiveSignersHex = setOf("deadbeef"),
                installedSignersHex = trustedSigners
            )
        }
    }
}

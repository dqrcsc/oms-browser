package com.oms.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import com.oms.browser.ota.BrowserOtaManager
import com.oms.browser.ota.BrowserOtaPolicy
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.ota.OtaReleaseMetadata
import com.oms.browser.ota.OtaSource
import com.oms.browser.ota.PendingOtaInstall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrowserOtaResumeTest {
    private lateinit var app: Application
    private lateinit var pending: PendingOtaInstall
    private lateinit var cached: File
    private val bytes = "local test archive".toByteArray()
    private val meta = OtaReleaseMetadata(
        "9.0.0", 900, "https://github.com/dqrcsc/oms-browser/releases/download/v9.0.0/test.apk",
        BrowserOtaPolicy.sha256Hex(bytes), bytes.size.toLong(), source = OtaSource.GITHUB_RELEASE
    )

    private fun signingInfo(key: String) = SigningInfo().apply {
        shadowOf(this).setSignatures(arrayOf(Signature(key.toByteArray())))
    }

    private fun archive(signer: String) {
        shadowOf(app.packageManager).setPackageArchiveInfo(cached.path, PackageInfo().apply {
            packageName = app.packageName
            versionName = meta.versionName
            longVersionCode = meta.versionCode
            signingInfo = signingInfo(signer)
        })
    }

    @Before
    fun setup() {
        app = RuntimeEnvironment.getApplication()
        pending = PendingOtaInstall(app.getSharedPreferences("oms_browser_ota_cfg", Context.MODE_PRIVATE))
        cached = File(app.cacheDir, "verified_ota/OmsBrowser_${meta.sha256.take(16)}.apk")
        cached.parentFile!!.mkdirs()
        cached.writeBytes(bytes)
        shadowOf(app.packageManager).apply {
            setCanRequestPackageInstalls(true)
            getInternalMutablePackageInfo(app.packageName).signingInfo = signingInfo("browser")
        }
        archive("browser")
    }

    private fun awaitResume(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("Installer handoff did not finish")
    }

    @Test
    fun recreatedManagerLaunchesOnceWithoutNetworkOrUiState() {
        pending.save(meta)
        val manager = BrowserRuntimeHub(app).otaManager
        assertEquals(BrowserOtaUiState.Idle, manager.uiState)
        manager.onActivityResumed()
        manager.onActivityResumed()
        awaitResume { manager.uiState !is BrowserOtaUiState.Idle }
        assertTrue(manager.uiState.toString(), manager.uiState is BrowserOtaUiState.InstallerLaunched)
        val install = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, install.action)
        assertEquals("application/vnd.android.package-archive", install.type)
        assertEquals("${app.packageName}.fileprovider", install.data?.authority)
        assertTrue(install.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(pending.exists())
        BrowserRuntimeHub(app).otaManager.onActivityResumed()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun denialDiscardsIntentEvenIfPermissionIsGrantedLater() {
        pending.save(meta)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        val job = Job()
        val manager = BrowserOtaManager(app, CoroutineScope(job + Dispatchers.Main.immediate),
            BrowserRuntimeHub(app).proxyGateway)
        manager.onActivityResumed()
        awaitResume { job.children.none() }
        assertFalse(pending.exists())
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        manager.onActivityResumed()
        awaitResume { job.children.none() }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun expiredAndFutureDatedRequestsAreDiscarded() {
        pending.save(meta, 1000)
        assertNull(pending.take(1000 + TimeUnit.MINUTES.toMillis(11)))
        assertFalse(pending.exists())
        pending.save(meta, 1000)
        assertNull(pending.take(999))
        assertFalse(pending.exists())
    }

    @Test
    fun backgroundingDuringReverificationDoesNotOpenInstaller() {
        pending.save(meta)
        val manager = BrowserRuntimeHub(app).otaManager
        manager.onActivityResumed()
        manager.onActivityPaused()
        awaitResume { manager.uiState !is BrowserOtaUiState.Idle }
        assertTrue(manager.uiState is BrowserOtaUiState.ReadyToInstall)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun assertRejected() {
        pending.save(meta)
        val manager = BrowserRuntimeHub(app).otaManager
        manager.onActivityResumed()
        awaitResume { manager.uiState !is BrowserOtaUiState.Idle }
        assertTrue(manager.uiState is BrowserOtaUiState.Error)
        assertFalse(pending.exists())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun missingCacheRequiresAnotherExplicitCheck() {
        assertTrue(cached.delete())
        assertRejected()
    }

    @Test
    fun changedCacheIsNotInstalled() {
        cached.writeBytes(bytes.reversedArray())
        assertRejected()
    }

    @Test
    fun mismatchedSignerIsNotInstalled() {
        archive("other signer")
        assertRejected()
    }
}

package com.oms.browser.tabs

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/** Main-thread only. Concurrent private tabs share a profile until the last one closes. */
internal object IncognitoWebProfile {
    private const val PREFIX = "oms_incognito_"
    private var sessionName: String? = null

    class Unavailable(cause: Throwable? = null) : IllegalStateException("Private WebView profile unavailable", cause)

    val isolationAvailable: Boolean
        get() = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    fun attach(view: WebView): CookieManager {
        if (!isolationAvailable) throw Unavailable()
        try {
            val name = sessionName ?: run {
                // A previous process may have died before close. Never reuse its profile.
                val store = ProfileStore.getInstance()
                store.allProfileNames.filter { it == "oms_incognito" || it.startsWith(PREFIX) }
                    .forEach { runCatching { store.deleteProfile(it) } }
                PREFIX + UUID.randomUUID()
            }
            WebViewCompat.setProfile(view, name)
            val profile = WebViewCompat.getProfile(view)
            check(profile.name == name)
            val cookies = profile.cookieManager
            sessionName = name
            return cookies
        } catch (e: RuntimeException) {
            throw Unavailable(e)
        }
    }

    fun currentProfile(view: WebView) =
        WebViewCompat.getProfile(view).takeIf { it.name == sessionName }

    fun endSession() {
        val name = sessionName ?: return
        sessionName = null
        val store = ProfileStore.getInstance()
        if (runCatching { store.deleteProfile(name) }.getOrDefault(false)) return
        // Some providers keep a recently destroyed profile loaded until process exit.
        runCatching {
            store.getProfile(name)?.let {
                it.cookieManager.removeAllCookies(null)
                it.webStorage.deleteAllData()
            }
        }
    }
}

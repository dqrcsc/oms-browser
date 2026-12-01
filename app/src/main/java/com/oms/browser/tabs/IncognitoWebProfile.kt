package com.oms.browser.tabs

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Gives incognito tabs their own WebView profile (cookies, storage, service workers), so a login
 * made in an incognito tab never leaks into normal tabs or [com.oms.browser.ipc.SessionDownloads],
 * and normal-tab sessions are not visible inside incognito.
 *
 * Requires a WebView that supports [WebViewFeature.MULTI_PROFILE] (WebView 110+). On older
 * WebViews tabs fall back to the shared default profile; [isolationAvailable] reports that.
 */
internal object IncognitoWebProfile {
    const val NAME = "oms_incognito"

    val isolationAvailable: Boolean
        get() = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    /**
     * Binds [webView] to the incognito profile. Must run before the WebView is otherwise used.
     * When [firstLiveIncognito] is true, leftover data (e.g. from a crash) is wiped first.
     */
    fun attach(webView: WebView, firstLiveIncognito: Boolean): Boolean {
        if (!isolationAvailable) return false
        return runCatching {
            if (firstLiveIncognito) wipe()
            ProfileStore.getInstance().getOrCreateProfile(NAME)
            WebViewCompat.setProfile(webView, NAME)
            true
        }.getOrDefault(false)
    }

    fun cookieManagerFor(webView: WebView, isIncognito: Boolean): CookieManager {
        if (!isIncognito || !isolationAvailable) return CookieManager.getInstance()
        return runCatching { WebViewCompat.getProfile(webView).cookieManager }.getOrNull()
            ?: CookieManager.getInstance()
    }

    /** Clears all incognito cookies and storage. Call when no incognito WebView is alive. */
    fun wipe() {
        if (!isolationAvailable) return
        runCatching {
            val store = ProfileStore.getInstance()
            val profile = store.getProfile(NAME) ?: return
            profile.cookieManager.removeAllCookies(null)
            profile.cookieManager.flush()
            profile.webStorage.deleteAllData()
            // Deleting fails while the profile is still loaded in this process; data is already cleared.
            runCatching { store.deleteProfile(NAME) }
        }
    }
}

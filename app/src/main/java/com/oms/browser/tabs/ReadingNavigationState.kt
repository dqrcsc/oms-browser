package com.oms.browser.tabs

import android.os.Bundle
import android.util.Base64
import android.webkit.WebView
import org.json.JSONObject

/** Store only a provider's bounded binary history payload in the app-private tab file.
 * Unknown provider formats fall back to loading the saved URL and scroll offset. */
internal object ReadingNavigationState {
    private const val MAX_BYTES = 128 * 1024
    private const val MAX_FIELDS = 8

    fun capture(view: WebView, url: String): JSONObject? = runCatching {
        val bundle = Bundle()
        val history = view.saveState(bundle) ?: return null
        if (history.currentItem?.url != url || bundle.size() !in 1..MAX_FIELDS) return null
        var bytes = 0
        JSONObject().apply {
            for (key in bundle.keySet()) {
                val value = bundle.getByteArray(key) ?: return null
                bytes += value.size
                if (bytes > MAX_BYTES) return null
                put(key, Base64.encodeToString(value, Base64.NO_WRAP))
            }
        }
    }.getOrNull()

    fun restore(view: WebView, fields: JSONObject): Boolean = runCatching {
        if (fields.length() !in 1..MAX_FIELDS) return false
        val bundle = Bundle()
        var size = 0
        for (key in fields.keys()) {
            val data = fields.getString(key)
            if (data.length > (MAX_BYTES + 2) / 3 * 4) return false
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            size += bytes.size
            if (size > MAX_BYTES) return false
            bundle.putByteArray(key, bytes)
        }
        view.restoreState(bundle) != null
    }.getOrDefault(false)
}

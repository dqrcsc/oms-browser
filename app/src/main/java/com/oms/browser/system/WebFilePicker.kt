package com.oms.browser.system

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient.FileChooserParams

internal class WebFilePicker private constructor(val types: List<String>, val multiple: Boolean) {
    fun intent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = types.singleOrNull() ?: "*/*"
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    }

    fun selected(context: Context, code: Int, data: Intent?): Array<Uri>? {
        if (code != Activity.RESULT_OK || data == null) return null
        val candidates = buildSet {
            data.data?.let(::add)
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add)
            }
        }
        if (!multiple && candidates.size > 1) return null
        val accepted = candidates.filter { uri ->
            val authority = uri.authority ?: return@filter false
            uri.scheme == "content" &&
                context.packageManager.resolveContentProvider(authority.substringAfterLast('@'), 0)?.applicationInfo?.uid != Process.myUid() &&
                context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        }
        return accepted.takeIf { it.isNotEmpty() && it.size == candidates.size }?.toTypedArray()
    }

    companion object {
        fun from(mode: Int, accept: Array<String>): WebFilePicker? {
            if (mode != FileChooserParams.MODE_OPEN && mode != FileChooserParams.MODE_OPEN_MULTIPLE) return null
            val types = accept.flatMap { it.split(',') }.mapNotNull {
                val token = it.trim().lowercase()
                when {
                    token.startsWith('.') -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(token.drop(1))
                        ?: java.net.URLConnection.guessContentTypeFromName("file$token")
                    token.matches(Regex("""[a-z0-9*.+_-]+/[a-z0-9*.+_-]+""")) -> token
                    else -> null
                }
            }.distinct()
            return WebFilePicker(if ("*/*" in types) emptyList() else types, mode == FileChooserParams.MODE_OPEN_MULTIPLE)
        }
    }
}

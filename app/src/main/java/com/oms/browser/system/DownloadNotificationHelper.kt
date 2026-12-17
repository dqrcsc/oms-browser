package com.oms.browser.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

internal class DownloadNotificationHelper(private val context: Context) {
    private val manager by lazy { context.getSystemService(NotificationManager::class.java) }
    @Volatile private var channelReady = false

    private fun canNotify(): Boolean {
        val mgr = manager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        if (!channelReady) {
            runCatching {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "文件下载",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "显示浏览器下载进度与完成提醒"
                    setShowBadge(false)
                }
                mgr.createNotificationChannel(channel)
                channelReady = true
            }
        }
        return channelReady
    }

    fun showProgress(notificationId: Int, fileName: String, received: Long, expected: Long) {
        if (!canNotify()) return
        val indeterminate = expected <= 0L
        val progress = if (indeterminate) 0 else ((received * 100L) / expected).toInt().coerceIn(0, 100)
        val subtitle = if (indeterminate) "已下载 ${formatSize(received)}" else "正在下载 $progress%"
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(fileName.ifBlank { "正在下载文件" })
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .build()
        runCatching { manager?.notify(notificationId, notification) }
    }

    fun showCompleted(notificationId: Int, file: File, mimeType: String, savedToGallery: Boolean = false) {
        if (!canNotify()) return
        val contentIntent = runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val resolvedMime = mimeType.substringBefore(';').trim().takeIf { it.isNotBlank() }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(Locale.US))
                ?: "*/*"
            val open = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            PendingIntent.getActivity(
                context,
                notificationId,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(file.name)
            .setContentText(if (savedToGallery) "已保存到相册与下载管理" else "下载完成 · ${formatSize(file.length())}")
            .setAutoCancel(true)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()
        runCatching { manager?.notify(notificationId, notification) }
    }

    fun showFailed(notificationId: Int, fileName: String) {
        if (!canNotify()) return
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(fileName.ifBlank { "下载失败" })
            .setContentText("下载失败，可在下载管理中重试")
            .setAutoCancel(true)
            .build()
        runCatching { manager?.notify(notificationId, notification) }
    }

    fun cancel(notificationId: Int) {
        runCatching { manager?.cancel(notificationId) }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    companion object {
        private const val CHANNEL_ID = "oms_browser_downloads"
    }
}

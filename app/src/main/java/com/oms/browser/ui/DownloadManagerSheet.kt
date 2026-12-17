package com.oms.browser.ui

import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserToastKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DownloadManagerSheet(
    runtime: BrowserRuntimeHub,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    val pool = runtime.tabPool
    val revision by runtime.downloadFiles.revision.collectAsState()
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    var pushingFileName by remember { mutableStateOf<String?>(null) }
    val files by produceState<List<File>?>(null, revision) {
        value = withContext(Dispatchers.IO) {
            runtime.downloadsDir.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
        }
    }
    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除下载文件？") },
            text = { Text("将从本机删除「${file.name}」，此操作无法撤销。") },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    runtime.scope.launch {
                        val deleted = withContext(Dispatchers.IO) { file.delete() }
                        runtime.downloadFiles.changed()
                        if (deleted) BrowserFeedbackController.show("已删除 ${file.name}", BrowserToastKind.INFO)
                        else BrowserFeedbackController.show("删除失败：${file.name}", BrowserToastKind.WARNING)
                    }
                }) { Text("删除") }
            }
        )
    }
    val dateFormatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = BrowserIcons.Download,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "下载管理 (${files.orEmpty().size})",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "保存在本机 · 支持分享和推送到 Mac",
                        fontSize = 11.5.sp,
                        color = palette.textSecondary
                    )
                }
            }
            BrowserCircleIconButton(
                icon = BrowserIcons.Close,
                contentDescription = "关闭",
                size = 32.dp,
                iconSize = 16.dp,
                containerColor = palette.subtleSurface,
                onClick = onDismiss
            )
        }

        pool.downloadTasks.forEach { task ->
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        val name = remember(task) { task.displayName.ifBlank { "文件" } }
                        Text(name, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val received = formatDownloadFileSize(task.receivedBytes)
                        val status = when {
                            task.failed -> "下载失败"
                            task.expected > 0 -> "下载中 $received / ${formatDownloadFileSize(task.expected)}"
                            task.receivedBytes > 0 -> "已下载 $received"
                            else -> "正在连接…"
                        }
                        Text(status, fontSize = 12.sp, color = if (task.failed) palette.warning else palette.textSecondary)
                    }
                    if (task.failed) {
                        TextButton(onClick = { pool.retryDownload(task) }) { Text("重试") }
                        BrowserCircleIconButton(
                            icon = BrowserIcons.Close,
                            contentDescription = "移除失败记录",
                            onClick = { pool.downloadTasks.remove(task) }
                        )
                    } else {
                        TextButton(onClick = { pool.cancelDownload(task) }) {
                            Text("取消", color = palette.danger)
                        }
                    }
                }
            }
        }

        if (files?.isEmpty() == true && pool.downloadTasks.isEmpty()) {
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "暂无已下载文件",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "你在网页中保存的 PDF、论文或附件会自动收纳于此，可随时直接打开、分享或一键推送到 Mac Inbox。",
                    fontSize = 12.5.sp,
                    color = palette.textSecondary,
                    lineHeight = 18.5.sp
                )
            }
        } else {
            files.orEmpty().forEach { file ->
                val isPdf = file.name.endsWith(".pdf", ignoreCase = true)
                val isPushing = pushingFileName == file.name
                val metaLine = "${formatDownloadFileSize(file.length())} · ${dateFormatter.format(Date(file.lastModified()))}"

                BrowserSurfaceCard(
                    cornerRadius = 15.dp,
                    contentPadding = PaddingValues(13.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.name,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (isPdf) "PDF · $metaLine" else metaLine,
                                fontSize = 11.5.sp,
                                color = palette.textTertiary
                            )
                        }
                        BrowserCircleIconButton(
                            icon = BrowserIcons.Trash,
                            contentDescription = "删除文件",
                            size = 30.dp,
                            iconSize = 15.dp,
                            contentColor = palette.textTertiary,
                            enabled = !isPushing,
                            onClick = { pendingDelete = file }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BrowserSecondaryButton(
                            label = "打开",
                            icon = if (isPdf) BrowserIcons.BookOpen else BrowserIcons.ExternalLink,
                            height = 33.dp,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (isPdf) {
                                    runtime.tabPool.openLocalPdfFile(file)
                                    onDismiss()
                                } else {
                                    openDownloadedFileExternally(ctx, file)
                                }
                            }
                        )
                        BrowserPrimaryButton(
                            label = if (isPushing) "推送中…" else "推 Mac Inbox",
                            icon = BrowserIcons.Desktop,
                            height = 33.dp,
                            enabled = pushingFileName == null,
                            modifier = Modifier.weight(1.35f),
                            onClick = {
                                pushingFileName = file.name
                                scope.launch {
                                    val (ok, msg) = runtime.pushDownloadedFileToMacInbox(file)
                                    pushingFileName = null
                                    BrowserFeedbackController.show(
                                        msg,
                                        if (ok) BrowserToastKind.SUCCESS else BrowserToastKind.WARNING
                                    )
                                }
                            }
                        )
                        BrowserSecondaryButton(
                            label = "分享",
                            icon = BrowserIcons.Share,
                            height = 33.dp,
                            modifier = Modifier.weight(0.95f),
                            onClick = {
                                shareDownloadedFile(ctx, file)
                            }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

private fun formatDownloadFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}

private fun inferMimeType(file: File): String {
    val ext = file.extension.lowercase(Locale.US)
    if (ext.isBlank()) return "*/*"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
}

private fun openDownloadedFileExternally(ctx: android.content.Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, inferMimeType(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }.onFailure {
        BrowserFeedbackController.show("未找到可打开此文件的应用", BrowserToastKind.WARNING)
    }
}

private fun shareDownloadedFile(ctx: android.content.Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = inferMimeType(file)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "分享下载文件"))
    }.onFailure { err ->
        BrowserFeedbackController.show("分享失败：${err.message}", BrowserToastKind.WARNING)
    }
}

package com.lzu.vvsignin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lzu.vvsignin.BuildConfig
import com.lzu.vvsignin.update.UpdateCheckResult

@Composable
fun UpdateDialog(
    update: UpdateCheckResult,
    downloadProgress: Int?,
    onDownloadAndInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = { if (!update.forceUpdate && downloadProgress == null) onDismiss() },
        title = {
            Text(
                text = "发现新版本 v${update.latestVersion}",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "当前版本：v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = update.changelog,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (downloadProgress != null) {
                    LinearProgressIndicator(
                        progress = { downloadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "正在下载安装包：$downloadProgress%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (update.apkUrl.isNotBlank()) {
                Button(
                    onClick = onDownloadAndInstall,
                    enabled = downloadProgress == null,
                ) {
                    Text(if (downloadProgress == null) "应用内一键更新" else "下载中...")
                }
            } else {
                Button(
                    onClick = { openExternalUrl(context, update.releasePageUrl) },
                ) {
                    Text("前往 GitHub 下载")
                }
            }
        },
        dismissButton = {
            if (!update.forceUpdate && downloadProgress == null) {
                TextButton(onClick = onDismiss) { Text("稍后再说") }
            } else if (update.apkUrl.isNotBlank() && downloadProgress == null) {
                OutlinedButton(onClick = { openExternalUrl(context, update.releasePageUrl) }) {
                    Text("浏览器下载")
                }
            }
        },
    )
}

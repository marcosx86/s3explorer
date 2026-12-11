package net.m21xx.s3explorer.ui.explorer.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FilePresent
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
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
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.m21xx.s3explorer.data.local.entity.S3ObjectEntity
import net.m21xx.s3explorer.domain.ShareFileUtils
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private enum class LinkExpirationPreset(val label: String, val duration: Duration) {
    ONE_HOUR("1 hour", 1.hours),
    ONE_DAY("24 hours", 24.hours),
    SEVEN_DAYS("7 days", 7.days)
}

@Composable
fun ShareObjectDialog(
    s3Object: S3ObjectEntity,
    onGenerateLink: suspend (Duration) -> String?,
    onPrepareShareFile: suspend () -> File,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var selectedPreset by remember { mutableStateOf(LinkExpirationPreset.ONE_HOUR) }
    var isGeneratingLink by remember { mutableStateOf(false) }
    var isCachingFile by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val fileName = remember(s3Object.objectKey) {
        s3Object.objectKey.substringAfterLast('/').ifEmpty { s3Object.objectKey }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
        }
    }

    val isBusy = isGeneratingLink || isCachingFile

    AlertDialog(
        onDismissRequest = {
            activeJob?.cancel()
            onDismiss()
        },
        title = {
            Text(
                text = "Share \"$fileName\"",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Mode A: Temporary Pre-Signed Link
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Share link",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "Temporary pre-signed URL — accessible only from networks that can reach this S3 endpoint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinkExpirationPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = selectedPreset == preset,
                                onClick = { if (!isBusy) selectedPreset = preset },
                                label = { Text(preset.label, maxLines = 1) },
                                enabled = !isBusy
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                errorMessage = null
                                isGeneratingLink = true
                                activeJob = coroutineScope.launch {
                                    try {
                                        val url = onGenerateLink(selectedPreset.duration)
                                        if (url.isNullOrBlank()) {
                                            errorMessage = "Could not generate pre-signed link."
                                        } else {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            clipboard.setPrimaryClip(ClipData.newPlainText("S3 Share Link", url))
                                            Toast.makeText(context, "Link copied to clipboard", Toast.LENGTH_SHORT).show()
                                            onDismiss()
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        errorMessage = e.message ?: "Failed to generate link"
                                    } finally {
                                        isGeneratingLink = false
                                    }
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy link", maxLines = 1)
                        }
                        Button(
                            onClick = {
                                errorMessage = null
                                isGeneratingLink = true
                                activeJob = coroutineScope.launch {
                                    try {
                                        val url = onGenerateLink(selectedPreset.duration)
                                        if (url.isNullOrBlank()) {
                                            errorMessage = "Could not generate pre-signed link."
                                        } else {
                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_SUBJECT, fileName)
                                                putExtra(Intent.EXTRA_TEXT, url)
                                            }
                                            context.startActivity(Intent.createChooser(sendIntent, "Share link"))
                                            onDismiss()
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        errorMessage = e.message ?: "Failed to share link"
                                    } finally {
                                        isGeneratingLink = false
                                    }
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isGeneratingLink) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share link", maxLines = 1)
                            }
                        }
                    }
                }

                HorizontalDivider()

                // Mode B: Cache and Send File to Android Intent
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.FilePresent,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Share file",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "Downloads to temporary cache and sends to any app (media or ordinary file).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (isCachingFile) {
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Preparing file for sharing...",
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(
                                onClick = {
                                    activeJob?.cancel()
                                    isCachingFile = false
                                }
                            ) {
                                Text("Cancel")
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                errorMessage = null
                                isCachingFile = true
                                activeJob = coroutineScope.launch {
                                    try {
                                        val cachedFile = onPrepareShareFile()
                                        val contentUri = FileProvider.getUriForFile(
                                            context,
                                            "net.m21xx.s3explorer.fileprovider",
                                            cachedFile
                                        )
                                        val mimeType = ShareFileUtils.resolveMimeType(cachedFile.name) { ext ->
                                            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                                        }
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = mimeType
                                            putExtra(Intent.EXTRA_STREAM, contentUri)
                                            clipData = ClipData.newRawUri(cachedFile.name, contentUri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Share ${cachedFile.name}"))
                                        onDismiss()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        errorMessage = e.message ?: "Failed to prepare file"
                                    } finally {
                                        isCachingFile = false
                                    }
                                }
                            },
                            enabled = !isGeneratingLink,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Cache & share file")
                        }
                    }
                }

                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = {
                    activeJob?.cancel()
                    onDismiss()
                }
            ) {
                Text("Close")
            }
        }
    )
}

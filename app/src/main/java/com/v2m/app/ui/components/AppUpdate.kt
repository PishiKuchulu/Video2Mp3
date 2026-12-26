package com.v2m.app.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.v2m.app.R
import com.v2m.app.update.AppUpdateChecker
import com.v2m.app.update.AppUpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Shared state machine behind Settings → "Check for update" and the
 * silent on-launch update prompt. One controller lives at the screen
 * root so both surfaces observe the same check/download, and a
 * download started from either place is visible (and cancellable) in
 * both. Ported from Anvex's AppUpdateController, restyled to V2M's
 * Material 3 theme and string resources.
 */
class AppUpdateController(private val context: Context) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val info: AppUpdateInfo) : State
        data class Downloading(val info: AppUpdateInfo, val downloaded: Long, val total: Long) : State
        data class Downloaded(val info: AppUpdateInfo, val file: File) : State
        data class Failed(val message: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    var dialogVisible by mutableStateOf(false)
        private set

    val currentVersion: String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull() ?: "?"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var downloadJob: Job? = null

    /** The controller's scope must not outlive the UI that owns it —
     * the screen disposes it via DisposableEffect. */
    fun dispose() {
        scope.cancel()
    }

    init {
        // A downloaded APK sits in cache/updates after installation
        // (the installer reads it via FileProvider, so it cannot be
        // deleted at install time). Sweep files older than a day plus
        // any leftover `.part` files on controller creation.
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, "updates")
                val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                dir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("video2mp3-update-") && f.lastModified() < cutoff) f.delete()
                    if (f.name.endsWith(".part")) f.delete()
                }
            }
        }
    }

    /**
     * [manual] = the user tapped "Check for update": every outcome is
     * shown. The silent on-launch check ([manual] = false) only ever
     * surfaces an available update; up-to-date and failures stay quiet.
     */
    fun check(manual: Boolean) {
        if (state is State.Checking || state is State.Downloading) return
        state = State.Checking
        scope.launch {
            try {
                val found = AppUpdateChecker.fetchLatestNewerThan(currentVersion)
                if (found != null) {
                    // Surface the expected hash in the dialog so it can
                    // be compared against the release page out-of-band.
                    state = State.Available(
                        found.copy(expectedSha256 = AppUpdateChecker.fetchExpectedSha256(found)),
                    )
                    dialogVisible = true
                } else {
                    state = if (manual) State.UpToDate else State.Idle
                    if (manual) dialogVisible = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) {
                    state = State.Failed(e.message ?: e::class.simpleName ?: "Update check failed")
                    dialogVisible = true
                } else {
                    state = State.Idle
                }
            }
        }
    }

    fun showDialog() {
        dialogVisible = true
    }

    fun dismissDialog() {
        dialogVisible = false
        // Transient outcomes reset so the settings row returns to its
        // default label; Available/Downloaded stay for later.
        if (state is State.UpToDate || state is State.Failed) state = State.Idle
    }

    fun download(info: AppUpdateInfo) {
        if (state is State.Downloading) return
        val dest = File(File(context.cacheDir, "updates"), "video2mp3-update-${info.version}.apk")
        state = State.Downloading(info, 0L, info.sizeBytes)
        downloadJob = scope.launch {
            try {
                AppUpdateChecker.download(info.downloadUrl, dest, info.sha256Url) { downloaded, total ->
                    state = State.Downloading(info, downloaded, total)
                }
                state = State.Downloaded(info, dest)
            } catch (e: CancellationException) {
                File(dest.parentFile, dest.name + ".part").delete()
                state = State.Available(info)
            } catch (e: Exception) {
                File(dest.parentFile, dest.name + ".part").delete()
                state = State.Failed(e.message ?: e::class.simpleName ?: "Download failed")
                dialogVisible = true
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    /** Opens the system installer; routes to the unknown-apps consent first when needed. */
    fun install(file: File) {
        // Never hand the installer an APK signed with a different key
        // than the running app.
        if (!AppUpdateChecker.verifySameSigner(context, file)) {
            state = State.Failed(context.getString(R.string.update_error_signer))
            dialogVisible = true
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val consent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(consent) }
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** Settings row: manual check entry point + live status subtitle. */
@Composable
fun AppUpdateSettingsRow(controller: AppUpdateController) {
    val state = controller.state
    val subtitle = when (state) {
        is AppUpdateController.State.Checking -> stringResource(R.string.settings_checking_update)
        is AppUpdateController.State.Available ->
            stringResource(R.string.settings_update_available, state.info.version)
        is AppUpdateController.State.Downloading ->
            stringResource(R.string.settings_update_available, state.info.version)
        is AppUpdateController.State.Downloaded ->
            stringResource(R.string.settings_update_available, state.info.version)
        else -> stringResource(R.string.settings_check_update_desc, controller.currentVersion)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.clickable {
            when (controller.state) {
                is AppUpdateController.State.Available,
                is AppUpdateController.State.Downloading,
                is AppUpdateController.State.Downloaded -> controller.showDialog()
                is AppUpdateController.State.Checking -> Unit
                else -> controller.check(manual = true)
            }
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_check_update),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state is AppUpdateController.State.Checking) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/**
 * The update dialog shared by the launch prompt and Settings. Renders
 * only while [AppUpdateController.dialogVisible]; a download in
 * progress cannot be dismissed by tapping outside (Cancel is the way
 * out), matching Anvex.
 */
@Composable
fun AppUpdateDialog(controller: AppUpdateController) {
    if (!controller.dialogVisible) return
    val state = controller.state
    val onDismiss = { controller.dismissDialog() }

    when (state) {
        is AppUpdateController.State.UpToDate -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.update_up_to_date_title)) },
                text = {
                    Text(stringResource(R.string.update_up_to_date_desc, controller.currentVersion))
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_close)) }
                },
            )
        }

        is AppUpdateController.State.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.update_failed_title)) },
                text = { Text(state.message) },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_close)) }
                },
                confirmButton = {
                    Button(onClick = { controller.check(manual = true) }) {
                        Text(stringResource(R.string.update_retry))
                    }
                },
            )
        }

        is AppUpdateController.State.Available,
        is AppUpdateController.State.Downloading,
        is AppUpdateController.State.Downloaded -> {
            val info = when (state) {
                is AppUpdateController.State.Available -> state.info
                is AppUpdateController.State.Downloading -> state.info
                is AppUpdateController.State.Downloaded -> state.info
                else -> return
            }
            val downloading = state is AppUpdateController.State.Downloading
            AlertDialog(
                onDismissRequest = { if (!downloading) onDismiss() },
                title = { Text(stringResource(R.string.update_available_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.update_available_desc))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text(
                                    text = stringResource(R.string.update_current_version),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "v${controller.currentVersion}",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = stringResource(R.string.update_new_version),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "v${info.version}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(
                            text = "${info.apkName} · ${formatBytes(info.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // Expected hash, for out-of-band comparison
                        // against the GitHub release page.
                        info.expectedSha256?.let { sha ->
                            Text(
                                text = "${stringResource(R.string.update_sha256_label)}: $sha",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state is AppUpdateController.State.Downloading) {
                            val total = if (state.total > 0) state.total else info.sizeBytes
                            val fraction = if (total > 0) {
                                (state.downloaded.toFloat() / total).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = stringResource(
                                        R.string.update_downloading,
                                        (fraction * 100).toInt(),
                                    ) + " · ${formatBytes(state.downloaded)} / ${formatBytes(total)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (state is AppUpdateController.State.Downloaded) {
                            Text(
                                text = stringResource(R.string.update_downloaded),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
                dismissButton = {
                    if (!downloading) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.update_later))
                        }
                    }
                },
                confirmButton = {
                    when (state) {
                        is AppUpdateController.State.Available ->
                            Button(onClick = { controller.download(state.info) }) {
                                Text(stringResource(R.string.update_download))
                            }
                        is AppUpdateController.State.Downloading ->
                            Button(onClick = { controller.cancelDownload() }) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        is AppUpdateController.State.Downloaded ->
                            Button(onClick = {
                                controller.install(state.file)
                                // Keep the dialog if install() refused
                                // (signer mismatch sets Failed + visible).
                                if (controller.state is AppUpdateController.State.Downloaded) {
                                    onDismiss()
                                }
                            }) {
                                Text(stringResource(R.string.update_install))
                            }
                        else -> Unit
                    }
                },
            )
        }

        else -> Unit
    }
}

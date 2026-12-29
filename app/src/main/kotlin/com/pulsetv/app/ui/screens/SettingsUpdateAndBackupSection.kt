package com.pulsetv.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pulsetv.app.BuildConfig
import com.pulsetv.app.coordinator.ExtraControlAction
import com.pulsetv.app.update.UpdateCheckUiState
import com.pulsetv.core.data.PortableBackupCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

private const val DEFAULT_BACKUP_FILENAME: String = "pulsetv-pairing-backup.pulsetv"
private const val SHORT_HASH_PREVIEW: Int = 16

/**
 * 1-tap GitHub Release update checker card in Settings (uses HTTPS + `Intent.ACTION_VIEW`
 * so Android Package Installer upgrades in-place without adding `REQUEST_INSTALL_PACKAGES`).
 */
@Composable
internal fun AppUpdatesSection(
    updateState: UpdateCheckUiState,
    onCheckForUpdates: () -> Unit
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "App Updates", style = MaterialTheme.typography.titleSmall)
        val buildInfo =
            "Installed: v${BuildConfig.VERSION_NAME} " +
                "(build ${BuildConfig.VERSION_CODE} • ${BuildConfig.GIT_SHA})"
        Text(
            text = buildInfo,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        UpdateStatusContent(
            updateState = updateState,
            onDownloadUpdate = { url -> openReleaseDownloadUrl(context, url) }
        )
        FilledTonalButton(
            onClick = onCheckForUpdates,
            enabled = updateState !is UpdateCheckUiState.Checking,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
        ) {
            val label =
                if (updateState is UpdateCheckUiState.Checking) {
                    "Checking GitHub Releases…"
                } else {
                    "Check for Update"
                }
            Text(label)
        }
    }
}

@Composable
private fun UpdateStatusContent(
    updateState: UpdateCheckUiState,
    onDownloadUpdate: (String) -> Unit
) {
    when (updateState) {
        UpdateCheckUiState.Idle, UpdateCheckUiState.Checking -> Unit
        is UpdateCheckUiState.UpToDate -> {
            Text(
                text = "PulseTV is up to date (v${updateState.currentVersion} • ${updateState.currentSha}).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        is UpdateCheckUiState.Error -> {
            Text(
                text = updateState.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        is UpdateCheckUiState.UpdateAvailable -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "New release ready: v${updateState.latestVersion} (${updateState.latestSha})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    updateState.sha256Hex?.let { digest ->
                        Text(
                            text = "SHA-256: ${digest.take(SHORT_HASH_PREVIEW)}…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Text(
                        text =
                            "Signed with the persistent release key — installs directly over PulseTV " +
                                "without unpairing your TVs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Button(
                        onClick = { onDownloadUpdate(updateState.apkDownloadUrl) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    ) {
                        Text("Download & Install APK")
                    }
                }
            }
        }
    }
}

/**
 * Passphrase-encrypted `.pulsetv` Pairing & Settings Backup/Restore section using Android's
 * zero-permission Storage Access Framework (`CreateDocument` / `OpenDocument`).
 */
@Composable
internal fun PairingBackupSection(onExtraAction: (ExtraControlAction) -> Unit) {
    var pendingExportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var statusNote by remember { mutableStateOf<String?>(null) }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            pendingExportUri = uri
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pendingImportUri = uri
        }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Encrypted Pairing Backup (.pulsetv)", style = MaterialTheme.typography.titleSmall)
        Text(
            text =
                "Save your TV pairing certificate, pinned TV profiles, shortcuts, and settings into an " +
                    "AES-256 encrypted file so clean installs or new phones never require re-pairing on the TV.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { exportLauncher.launch(DEFAULT_BACKUP_FILENAME) },
                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
            ) {
                Text("Export Backup")
            }
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
            ) {
                Text("Import Backup")
            }
        }
        statusNote?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    PairingBackupDialogs(
        pendingExportUri = pendingExportUri,
        pendingImportUri = pendingImportUri,
        onClearExport = { pendingExportUri = null },
        onClearImport = { pendingImportUri = null },
        onStatusNote = { statusNote = it },
        onExtraAction = onExtraAction
    )
}

@Composable
private fun PairingBackupDialogs(
    pendingExportUri: Uri?,
    pendingImportUri: Uri?,
    onClearExport: () -> Unit,
    onClearImport: () -> Unit,
    onStatusNote: (String) -> Unit,
    onExtraAction: (ExtraControlAction) -> Unit
) {
    val context = LocalContext.current
    val ioScope = rememberCoroutineScope()

    pendingExportUri?.let { targetUri ->
        BackupPassphraseDialog(
            isExport = true,
            onDismiss = onClearExport,
            onConfirm = { passChars ->
                onClearExport()
                onExtraAction(
                    ExtraControlAction.ExportPairingBackup(passChars) { result ->
                        result.onSuccess { bytes ->
                            ioScope.launch {
                                onStatusNote(writeArchiveToUri(context, targetUri, bytes))
                            }
                        }
                    }
                )
            }
        )
    }

    pendingImportUri?.let { sourceUri ->
        BackupPassphraseDialog(
            isExport = false,
            onDismiss = onClearImport,
            onConfirm = { passChars ->
                onClearImport()
                ioScope.launch {
                    readBoundedArchiveFromUri(context, sourceUri).fold(
                        onSuccess = { archiveBytes ->
                            onExtraAction(
                                ExtraControlAction.ImportPairingBackup(archiveBytes, passChars) { res ->
                                    onStatusNote(
                                        res.fold(
                                            onSuccess = { count -> "Restored $count paired TV profile(s)." },
                                            onFailure = { err -> err.message ?: "Restore failed." }
                                        )
                                    )
                                }
                            )
                        },
                        onFailure = { err ->
                            passChars.fill('\u0000')
                            onStatusNote(err.message ?: "Could not read backup file.")
                        }
                    )
                }
            }
        )
    }
}

@Composable
private fun BackupPassphraseDialog(
    isExport: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit
) {
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    val clearAndDismiss = {
        passphrase = ""
        confirmPassphrase = ""
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = clearAndDismiss,
        title = { Text(if (isExport) "Encrypt Pairing Backup" else "Decrypt Pairing Backup") },
        text = {
            BackupPassphraseFields(
                isExport = isExport,
                passphrase = passphrase,
                confirmPassphrase = confirmPassphrase,
                errorText = errorText,
                onPassphraseChange = {
                    passphrase = it
                    errorText = null
                },
                onConfirmChange = {
                    confirmPassphrase = it
                    errorText = null
                }
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val validationError = validateBackupPassphrase(isExport, passphrase, confirmPassphrase)
                    if (validationError != null) {
                        errorText = validationError
                    } else {
                        val chars = passphrase.toCharArray()
                        passphrase = ""
                        confirmPassphrase = ""
                        onConfirm(chars)
                    }
                }
            ) {
                Text(if (isExport) "Encrypt & Save" else "Decrypt & Restore")
            }
        },
        dismissButton = {
            TextButton(onClick = clearAndDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun BackupPassphraseFields(
    isExport: Boolean,
    passphrase: String,
    confirmPassphrase: String,
    errorText: String?,
    onPassphraseChange: (String) -> Unit,
    onConfirmChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text =
                if (isExport) {
                    "Choose a passphrase (8+ characters) to encrypt your TV pairing keys with AES-256-GCM."
                } else {
                    "Enter the passphrase used when exporting this .pulsetv backup."
                },
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = onPassphraseChange,
            label = { Text("Passphrase") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (isExport) {
            OutlinedTextField(
                value = confirmPassphrase,
                onValueChange = onConfirmChange,
                label = { Text("Confirm passphrase") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        errorText?.let { err ->
            Text(
                text = err,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun validateBackupPassphrase(
    isExport: Boolean,
    passphrase: String,
    confirmPassphrase: String
): String? =
    when {
        passphrase.length < PortableBackupCodec.MIN_PASSPHRASE_LENGTH || passphrase.isBlank() ->
            "Use at least ${PortableBackupCodec.MIN_PASSPHRASE_LENGTH} non-blank characters."
        isExport && passphrase != confirmPassphrase ->
            "Passphrases do not match."
        else -> null
    }

private fun openReleaseDownloadUrl(
    context: Context,
    url: String
) {
    runCatching {
        val intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        context.startActivity(intent)
    }
}

private suspend fun writeArchiveToUri(
    context: Context,
    uri: Uri,
    bytes: ByteArray
): String =
    withContext(Dispatchers.IO) {
        try {
            val out =
                context.contentResolver.openOutputStream(uri)
                    ?: return@withContext "Could not open selected destination."
            out.use { it.write(bytes) }
            "Encrypted pairing backup saved."
        } catch (ex: IOException) {
            "Failed to write backup (${ex.javaClass.simpleName})."
        } catch (ex: SecurityException) {
            "Storage access denied (${ex.javaClass.simpleName})."
        }
    }

private suspend fun readBoundedArchiveFromUri(
    context: Context,
    uri: Uri
): Result<ByteArray> =
    withContext(Dispatchers.IO) {
        try {
            val input =
                context.contentResolver.openInputStream(uri)
                    ?: return@withContext Result.failure(IOException("Could not open selected backup file."))
            input.use { stream ->
                val buffer = ByteArray(4096)
                val out = ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > PortableBackupCodec.MAX_BACKUP_BYTES) {
                        return@withContext Result.failure(
                            IllegalArgumentException("Selected file is too large to be a PulseTV backup.")
                        )
                    }
                    out.write(buffer, 0, read)
                }
                Result.success(out.toByteArray())
            }
        } catch (ex: IOException) {
            Result.failure(IOException("Could not read selected file.", ex))
        } catch (ex: SecurityException) {
            Result.failure(IOException("File access denied.", ex))
        }
    }

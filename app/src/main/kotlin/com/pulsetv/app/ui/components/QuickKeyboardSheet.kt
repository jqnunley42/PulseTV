package com.pulsetv.app.ui.components

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.SubdirectoryArrowLeft
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.KEYCODE_SPACE
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

/**
 * Bottom sheet for sending text, clipboard contents, Enter, Backspace, and Space to the TV.
 *
 * Text and clipboard contents are forwarded directly to the session and are NEVER logged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickKeyboardSheet(
    onDismiss: () -> Unit,
    onSendText: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        QuickKeyboardContent(
            onSendText = onSendText,
            onSendKey = onSendKey
        )
    }
}

@Composable
private fun QuickKeyboardContent(
    onSendText: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    val context = LocalContext.current
    var textInput by rememberSaveable { mutableStateOf("") }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = "TV Keyboard", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = textInput,
            onValueChange = { textInput = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Text to send to TV") },
            maxLines = 3
        )
        SendAndPasteRow(
            canSend = textInput.isNotEmpty(),
            onSend = {
                onSendText(textInput)
                textInput = ""
            },
            onPasteAndSend = {
                readClipboardText(context)?.let(onSendText)
            }
        )
        SpecialKeysRow(onSendKey = onSendKey)
    }
}

@Composable
private fun SendAndPasteRow(
    canSend: Boolean,
    onSend: () -> Unit,
    onPasteAndSend: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onSend,
            enabled = canSend,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Send,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp)
            )
            Text("Send")
        }
        FilledTonalButton(
            onClick = onPasteAndSend,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ContentPaste,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp)
            )
            Text("Paste & Send")
        }
    }
}

@Composable
private fun SpecialKeysRow(onSendKey: (Int, KeyDirection) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = { onSendKey(KEYCODE_SPACE, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(imageVector = Icons.Rounded.SpaceBar, contentDescription = "Space")
        }
        FilledTonalButton(
            onClick = { onSendKey(TvKeyCodes.DEL, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(imageVector = Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Backspace")
        }
        FilledTonalButton(
            onClick = { onSendKey(TvKeyCodes.ENTER, KeyDirection.SHORT) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(imageVector = Icons.Rounded.SubdirectoryArrowLeft, contentDescription = "Enter")
        }
    }
}

internal fun readClipboardText(context: Context): String? {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 } ?: return null
    return clip
        .getItemAt(0)
        ?.coerceToText(context)
        ?.toString()
        ?.takeIf { it.isNotEmpty() }
}

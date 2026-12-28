package com.pulsetv.app.ui.components

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.SubdirectoryArrowLeft
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.KEYCODE_SPACE
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.TvKeyCodes

/**
 * Bottom sheet for sending text, clipboard contents, live keystrokes, Enter, Backspace, and Space.
 *
 * Auto-focuses the input field on open so Gboard appears immediately. Text and clipboard contents
 * are forwarded directly to the session and are NEVER logged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickKeyboardSheet(
    onDismiss: () -> Unit,
    onSendText: (String) -> Unit,
    onSendTextAndEnter: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        QuickKeyboardContent(
            onSendText = onSendText,
            onSendTextAndEnter = onSendTextAndEnter,
            onSendKey = onSendKey
        )
    }
}

@Composable
private fun QuickKeyboardContent(
    onSendText: (String) -> Unit,
    onSendTextAndEnter: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    var textInput by rememberSaveable { mutableStateOf("") }
    var liveTypeMode by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "TV Keyboard", style = MaterialTheme.typography.titleLarge)
            FilterChip(
                selected = liveTypeMode,
                onClick = {
                    liveTypeMode = !liveTypeMode
                    textInput = ""
                },
                label = { Text(if (liveTypeMode) "Live Type ON" else "Live Type") }
            )
        }
        OutlinedTextField(
            value = textInput,
            onValueChange = { next ->
                if (liveTypeMode) {
                    handleLiveTypeChange(
                        previous = textInput,
                        next = next,
                        onSendText = onSendText,
                        onSendKey = onSendKey
                    )
                }
                textInput = next
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            label = { Text(if (liveTypeMode) "Streams each character live to TV" else "Type text for TV") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions =
                KeyboardActions(
                    onSend = {
                        if (liveTypeMode) {
                            onSendKey(TvKeyCodes.ENTER, KeyDirection.SHORT)
                            textInput = ""
                        } else if (textInput.isNotEmpty()) {
                            onSendTextAndEnter(textInput)
                            textInput = ""
                        }
                    }
                )
        )
        SendAndPasteRow(
            canSend = textInput.isNotEmpty() && !liveTypeMode,
            onSend = {
                onSendText(textInput)
                textInput = ""
            },
            onSendAndSearch = {
                onSendTextAndEnter(textInput)
                textInput = ""
            },
            onPasteAndSend = {
                readClipboardText(context)?.let(onSendText)
            }
        )
        SpecialKeysRow(onSendKey = onSendKey)
    }
}

private fun handleLiveTypeChange(
    previous: String,
    next: String,
    onSendText: (String) -> Unit,
    onSendKey: (Int, KeyDirection) -> Unit
) {
    when {
        next.length > previous.length && next.startsWith(previous) -> {
            val delta = next.substring(previous.length)
            if (delta.isNotEmpty()) onSendText(delta)
        }
        next.length < previous.length && previous.startsWith(next) -> {
            repeat((previous.length - next.length).coerceAtMost(8)) {
                onSendKey(TvKeyCodes.DEL, KeyDirection.SHORT)
            }
        }
        next.isNotEmpty() -> onSendText(next)
    }
}

@Composable
private fun SendAndPasteRow(
    canSend: Boolean,
    onSend: () -> Unit,
    onSendAndSearch: () -> Unit,
    onPasteAndSend: () -> Unit
) {
    val compactPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = onSendAndSearch,
            enabled = canSend,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1.1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Send ↵", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
        }
        FilledTonalButton(
            onClick = onSend,
            enabled = canSend,
            contentPadding = compactPadding,
            modifier = Modifier.weight(0.9f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
            Text("Send", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
        }
        OutlinedButton(
            onClick = onPasteAndSend,
            contentPadding = compactPadding,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
            Text("Paste", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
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

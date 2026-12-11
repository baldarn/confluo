package it.farnararo.confluo.ui.contacts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop

private const val AUTO_SAVE_DEBOUNCE_MS = 500L

@OptIn(FlowPreview::class)
@Composable
fun AutoSavedTextField(
    fieldKey: String,
    savedValue: String,
    label: String,
    singleLine: Boolean,
    minLines: Int = 1,
    onSave: (String) -> Unit,
) {
    var text by remember(fieldKey) { mutableStateOf(savedValue) }
    val latestText by rememberUpdatedState(text)
    val latestSavedValue by rememberUpdatedState(savedValue)
    val latestOnSave by rememberUpdatedState(onSave)

    LaunchedEffect(fieldKey) {
        snapshotFlow { text }
            .drop(1)
            .debounce(AUTO_SAVE_DEBOUNCE_MS)
            .collect { latestOnSave(it) }
    }
    DisposableEffect(fieldKey) {
        onDispose {
            if (latestText != latestSavedValue) latestOnSave(latestText)
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(label) },
        singleLine = singleLine,
        minLines = minLines,
        modifier = Modifier.fillMaxWidth(),
    )
}

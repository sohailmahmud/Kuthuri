package app.kuthuri.android

import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction

@Composable
fun NameDialog(@StringRes title: Int, initial: String, onDone: () -> Unit, onSubmit: (String) -> Unit) {
    // Selects the name without its extension, which is what people usually want to change.
    val stem = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
    val field = rememberTextFieldState(initial, TextRange(0, stem))
    val focus = remember { FocusRequester() }
    val submit = {
        if (field.text.isNotBlank()) {
            onSubmit(field.text.toString())
            onDone()
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                state = field,
                modifier = Modifier.focusRequester(focus),
                label = { Text(stringResource(R.string.name)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { submit() },
            )
        },
        confirmButton = { TextButton(submit, enabled = field.text.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ConfirmDialog(
    @StringRes title: Int,
    @StringRes explanation: Int,
    @StringRes action: Int,
    onDone: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(explanation)) },
        confirmButton = {
            TextButton({
                onConfirm()
                onDone()
            }) { Text(stringResource(action)) }
        },
        dismissButton = { TextButton(onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

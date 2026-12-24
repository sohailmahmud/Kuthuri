package app.kuthuri.android

import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.flow.drop

/** Text entry as a line of a group. */
@Composable
fun TextLine(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    type: KeyboardType = KeyboardType.Text,
    lines: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    onDone: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface)
    val options = KeyboardOptions(keyboardType = type, imeAction = if (lines == TextFieldLineLimits.SingleLine) ImeAction.Done else ImeAction.Default)
    if (type == KeyboardType.Password) {
        BasicSecureTextField(
            state, modifier.field(label), textStyle = style, cursorBrush = SolidColor(colors.primary), keyboardOptions = options, onKeyboardAction = { onDone() },
            decorator = { FieldBox(label, state.text.isEmpty(), it) },
        )
    } else {
        BasicTextField(
            state, modifier.field(label), textStyle = style, cursorBrush = SolidColor(colors.primary), keyboardOptions = options, onKeyboardAction = { onDone() },
            lineLimits = lines, decorator = { FieldBox(label, state.text.isEmpty(), it) },
        )
    }
}

/** For a text that is kept elsewhere. */
@Composable
fun TextLine(value: String, label: String, isSingle: Boolean = true, onChange: (String) -> Unit) {
    val state = rememberTextFieldState(value)
    val change by rememberUpdatedState(onChange)
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.drop(1).collect { change(it) } }
    TextLine(state, label, lines = if (isSingle) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine())
}

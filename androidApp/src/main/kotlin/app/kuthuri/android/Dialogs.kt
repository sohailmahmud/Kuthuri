package app.kuthuri.android

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/** A question in the middle of the screen, answered with one of two buttons. */
@Composable
fun Alert(
    title: String,
    action: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    isDangerous: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) = Dialog(onDismiss) {
    RaisedTheme {
        val colors = MaterialTheme.colorScheme
        Column(Modifier.widthIn(max = 340.dp).clip(RoundedCornerShape(34.dp)).background(colors.surface).padding(18.dp), Arrangement.spacedBy(14.dp)) {
            Text(title, Modifier.padding(horizontal = 6.dp).semantics { heading() }, colors.onSurface, style = MaterialTheme.typography.titleMedium)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp), content = content)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AlertButton(stringResource(R.string.cancel), colors.surfaceContainerHigh, colors.onSurface, Modifier.weight(1f), onClick = onDismiss)
                AlertButton(
                    action, if (isDangerous) colors.surfaceContainerHigh else colors.primary, if (isDangerous) colors.error else colors.onPrimary,
                    Modifier.weight(1f), enabled, onAction,
                )
            }
        }
    }
}

@Composable
private fun AlertButton(text: String, back: Color, front: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(back).clickable(enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 6.dp),
    Alignment.Center,
) { Text(text, color = front, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }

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
    Alert(stringResource(title), stringResource(R.string.ok), submit, onDone, enabled = field.text.isNotBlank()) {
        val label = stringResource(R.string.name)
        val colors = MaterialTheme.colorScheme
        BasicTextField(
            field, Modifier.clip(CircleShape).background(colors.surfaceContainerHigh).field(label).focusRequester(focus),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), onKeyboardAction = { submit() },
            decorator = { FieldBox(label, field.text.isEmpty(), it) },
        )
    }
}

@Composable
fun ConfirmDialog(
    @StringRes title: Int,
    @StringRes explanation: Int,
    @StringRes action: Int,
    onDone: () -> Unit,
    isDangerous: Boolean = false,
    onConfirm: () -> Unit,
) = Alert(
    stringResource(title), stringResource(action),
    {
        onConfirm()
        onDone()
    },
    onDone, isDangerous = isDangerous,
) { Text(stringResource(explanation), Modifier.padding(horizontal = 6.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }

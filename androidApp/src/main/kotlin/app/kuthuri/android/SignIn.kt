package app.kuthuri.android

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.AuthState
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

class SignInViewModel(private val auth: AuthGateway) : ViewModel() {
    val state: StateFlow<AuthState> = auth.state
    val busy: StateFlow<Boolean> field = MutableStateFlow(false)
    val error: StateFlow<StepError?> field = MutableStateFlow<StepError?>(null)

    /** An error belongs to the [step] that caused it and must not show on the next one. */
    data class StepError(val step: AuthState, val message: String)

    fun submit(step: suspend AuthGateway.() -> Unit) {
        if (busy.value) return
        busy.value = true
        error.value = null
        val current = state.value
        viewModelScope.launch {
            try {
                auth.step()
            } catch (e: AuthException) {
                error.value = StepError(current, e.message.orEmpty())
            } finally {
                busy.value = false
            }
        }
    }
}

@Composable
fun SignInScreen(modifier: Modifier = Modifier, viewModel: SignInViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val stepError by viewModel.error.collectAsStateWithLifecycle()
    val error = stepError?.takeIf { it.step == state }?.message
    var about by rememberSaveable { mutableStateOf(false) }
    if (about) return AboutScreen { about = false }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.sign_in_title), style = MaterialTheme.typography.headlineMedium)
        when (val current = state) {
            is AuthState.WaitPhoneNumber -> {
                if (current.sessionWasRevoked) {
                    Text(stringResource(R.string.session_ended), color = MaterialTheme.colorScheme.error)
                }
                Text(stringResource(R.string.sign_in_disclosure))
                Entry(stringResource(R.string.phone_number), KeyboardType.Phone, busy, error) {
                    viewModel.submit { submitPhoneNumber(it) }
                }
                TextButton({ viewModel.submit { requestQrSignIn() } }, enabled = !busy) {
                    Text(stringResource(R.string.use_qr))
                }
            }
            is AuthState.WaitCode -> {
                Text(stringResource(R.string.code_sent, current.phoneNumber))
                Entry(stringResource(R.string.code), KeyboardType.Number, busy, error) {
                    viewModel.submit { submitCode(it) }
                }
            }
            is AuthState.WaitPassword -> {
                Text(stringResource(R.string.password_needed))
                if (current.hint.isNotEmpty()) Text(stringResource(R.string.password_hint, current.hint))
                Entry(stringResource(R.string.password), KeyboardType.Password, busy, error) {
                    viewModel.submit { submitPassword(it) }
                }
            }
            AuthState.WaitEmailAddress -> {
                Text(stringResource(R.string.email_needed))
                Entry(stringResource(R.string.email), KeyboardType.Email, busy, error) {
                    viewModel.submit { submitEmailAddress(it) }
                }
            }
            is AuthState.WaitEmailCode -> {
                Text(stringResource(R.string.email_code_sent, current.emailPattern))
                Entry(stringResource(R.string.code), KeyboardType.Number, busy, error) {
                    viewModel.submit { submitEmailCode(it) }
                }
            }
            is AuthState.WaitQrScan -> {
                Text(stringResource(R.string.qr_instructions))
                QrCode(current.link)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            is AuthState.Failed -> Text(error ?: current.message, color = MaterialTheme.colorScheme.error)
            AuthState.Initializing, AuthState.Ready, AuthState.SigningOut -> Unit
        }
        if (state !is AuthState.WaitPhoneNumber) {
            // Signing out is the only way back that TDLib accepts from every step, including the QR code.
            TextButton({ viewModel.submit { signOut() } }, enabled = !busy) { Text(stringResource(R.string.start_over)) }
        }
        TextButton({ about = true }) { Text(stringResource(R.string.about)) }
    }
}

@Composable
private fun Entry(label: String, type: KeyboardType, busy: Boolean, error: String?, onSubmit: (String) -> Unit) {
    // Not saveable: codes and passwords must not end up in saved instance state.
    val field = remember(label) { TextFieldState() }
    val text = field.text.toString()
    // Spaces are only meaningful in passwords.
    val entered = if (type == KeyboardType.Password) text else text.filterNot { it.isWhitespace() }
    val submit = { if (entered.isNotEmpty() && !busy) onSubmit(entered) }
    val modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
    val supporting: @Composable (() -> Unit)? = error?.let { { Text(it) } }
    val options = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done)
    if (type == KeyboardType.Password) {
        OutlinedSecureTextField(
            state = field,
            modifier = modifier,
            label = { Text(label) },
            supportingText = supporting,
            isError = error != null,
            keyboardOptions = options,
            onKeyboardAction = { submit() },
        )
    } else {
        OutlinedTextField(
            state = field,
            modifier = modifier,
            label = { Text(label) },
            supportingText = supporting,
            isError = error != null,
            keyboardOptions = options,
            onKeyboardAction = { submit() },
            lineLimits = TextFieldLineLimits.SingleLine,
        )
    }
    Button(submit, enabled = entered.isNotEmpty() && !busy) { Text(stringResource(R.string.next)) }
}

@Composable
private fun QrCode(link: String) {
    val image = remember(link) {
        val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(
        image,
        contentDescription = stringResource(R.string.qr_description),
        filterQuality = FilterQuality.None,
        modifier = Modifier.size(260.dp).background(Color.White),
    )
}

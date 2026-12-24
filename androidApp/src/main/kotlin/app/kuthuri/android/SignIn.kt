package app.kuthuri.android

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.AuthState
import app.kuthuri.shared.SignInModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.koin.androidx.compose.koinViewModel

@Composable
fun SignInScreen(viewModel: SignInModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val stepError by viewModel.error.collectAsStateWithLifecycle()
    val error = stepError?.takeIf { it.step == state }?.message
    var about by rememberSaveable { mutableStateOf(false) }
    // Past the first page, which explains what the app does.
    var hasBegun by rememberSaveable { mutableStateOf(false) }
    if (about) return AboutPage { about = false }
    val current = state
    if (current is AuthState.WaitPhoneNumber && !hasBegun && !current.sessionWasRevoked) {
        return Welcome(busy, { hasBegun = true }, { about = true }) {
            hasBegun = true
            viewModel.submit { requestQrSignIn() }
        }
    }
    Screen("", showsTitle = false) { room ->
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(room), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
                LargeTitle(stringResource(title(current)))
                Step(current, busy, viewModel)
                if (error != null) Note(error, Modifier.padding(horizontal = 16.dp), isProblem = true)
                Group {
                    if (current is AuthState.WaitPhoneNumber) {
                        ActionLine(stringResource(R.string.use_qr), enabled = !busy) { viewModel.submit { requestQrSignIn() } }
                    } else {
                        // Signing out is the only way back that TDLib accepts from every step, including the QR code.
                        ActionLine(stringResource(R.string.start_over), enabled = !busy) { viewModel.submit { signOut() } }
                    }
                    ActionLine(stringResource(R.string.about)) { about = true }
                }
            }
        }
    }
}

private fun title(state: AuthState) = when (state) {
    is AuthState.WaitPhoneNumber -> R.string.your_number
    is AuthState.WaitCode, is AuthState.WaitEmailCode -> R.string.enter_code
    is AuthState.WaitPassword -> R.string.your_password
    AuthState.WaitEmailAddress -> R.string.your_email
    is AuthState.WaitQrScan -> R.string.scan_title
    is AuthState.Failed, AuthState.Initializing, AuthState.Ready, AuthState.SigningOut -> R.string.sign_in_title
}

@Composable
private fun Welcome(busy: Boolean, onBegin: () -> Unit, onAbout: () -> Unit, onQrCode: () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    LightClock()
    Doorway(Deep, Door, Cream)
    val height = maxHeight
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height).padding(top = height * 0.3f),
        Arrangement.Bottom, Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Deep.copy(alpha = 0f), 0.16f to Deep)).navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, top = 80.dp, bottom = 12.dp),
            Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.welcome), Modifier.semantics { heading() }, Color.White, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                stringResource(R.string.sign_in_disclosure), Modifier.widthIn(max = 520.dp), Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
            BigButton(stringResource(R.string.continue_with_telegram), kind = ButtonKind.ON_DOOR, onClick = onBegin)
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Link(stringResource(R.string.use_qr), color = Cream, enabled = !busy, onClick = onQrCode)
                Link(stringResource(R.string.about), color = Cream, onClick = onAbout)
            }
        }
    }
}

@Composable
private fun Step(state: AuthState, busy: Boolean, viewModel: SignInModel) {
    when (state) {
        is AuthState.WaitPhoneNumber -> {
            if (state.sessionWasRevoked) Note(stringResource(R.string.session_ended), Modifier.padding(horizontal = 16.dp), isProblem = true)
            Entry(R.string.phone_number, stringResource(R.string.phone_note), KeyboardType.Phone, busy) { viewModel.submit { submitPhoneNumber(it) } }
        }
        is AuthState.WaitCode ->
            Entry(R.string.code, stringResource(R.string.code_sent, state.phoneNumber), KeyboardType.Number, busy) { viewModel.submit { submitCode(it) } }
        is AuthState.WaitPassword -> {
            val hint = if (state.hint.isEmpty()) "" else " " + stringResource(R.string.password_hint, state.hint)
            Entry(R.string.password, stringResource(R.string.password_needed) + hint, KeyboardType.Password, busy) { viewModel.submit { submitPassword(it) } }
        }
        AuthState.WaitEmailAddress ->
            Entry(R.string.email, stringResource(R.string.email_needed), KeyboardType.Email, busy) { viewModel.submit { submitEmailAddress(it) } }
        is AuthState.WaitEmailCode ->
            Entry(R.string.code, stringResource(R.string.email_code_sent, state.emailPattern), KeyboardType.Number, busy) { viewModel.submit { submitEmailCode(it) } }
        is AuthState.WaitQrScan -> {
            Group(note = stringResource(R.string.qr_instructions)) {
                Box(Modifier.background(Color.White).padding(20.dp), Alignment.Center) { QrCode(state.link) }
            }
        }
        is AuthState.Failed -> Note(state.message, Modifier.padding(horizontal = 16.dp), isProblem = true)
        AuthState.Initializing, AuthState.Ready, AuthState.SigningOut -> Unit
    }
}

@Composable
private fun Entry(label: Int, note: String, type: KeyboardType, busy: Boolean, onSubmit: (String) -> Unit) {
    // Not saveable: codes and passwords must not end up in saved instance state.
    val field = remember(label) { TextFieldState() }
    val text = field.text.toString()
    // Spaces are only meaningful in passwords.
    val entered = if (type == KeyboardType.Password) text else text.filterNot { it.isWhitespace() }
    val submit = { if (entered.isNotEmpty() && !busy) onSubmit(entered) }
    Group(note = note) { TextLine(field, stringResource(label), type = type, onDone = submit) }
    BigButton(stringResource(R.string.next), enabled = entered.isNotEmpty() && !busy, onClick = submit)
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

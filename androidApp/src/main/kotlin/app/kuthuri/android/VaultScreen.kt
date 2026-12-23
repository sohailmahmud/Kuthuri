package app.kuthuri.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.shared.Notice
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultStatus
import org.koin.compose.viewmodel.koinViewModel

private const val MIN_PASSWORD = 10

@Composable
fun VaultScreen(onClose: () -> Unit, viewModel: VaultViewModel = koinViewModel()) {
    KeepOffScreenshots()
    val context = LocalContext.current
    val status by viewModel.status.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val recoveryKey by viewModel.recoveryKey.collectAsStateWithLifecycle()
    val needsPassword by viewModel.needsNewPassword.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it.text(context)) } }
    // "Wrong password" would be confusing on an open vault.
    LaunchedEffect(status) { snackbar.currentSnackbarData?.dismiss() }

    when (val current = status) {
        null -> Frame(stringResource(R.string.vault), onClose, snackbar) {}
        VaultStatus.NotSetUp -> VaultPage(onClose, snackbar) {
            Text(stringResource(R.string.vault_explanation))
            NewPassword(R.string.create_vault, isBusy, viewModel::create)
        }
        is VaultStatus.Locked -> VaultPage(onClose, snackbar) { Unlock(current.vaultId, isBusy, viewModel) }
        is VaultStatus.Unlocked -> if (needsPassword) {
            VaultPage(onClose, snackbar) {
                Text(stringResource(R.string.choose_new_password))
                NewPassword(R.string.change_password, isBusy, viewModel::changePassword)
            }
        } else {
            Contents(current.vaultId, isBusy, onClose, snackbar, viewModel)
        }
    }
    recoveryKey?.let { RecoveryKeyDialog(it, viewModel::recoveryKeyKept) }
}

/** Also hides the vault in the list of recent apps. */
@Composable
private fun KeepOffScreenshots() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
private fun VaultPage(onClose: () -> Unit, snackbar: SnackbarHostState, content: @Composable () -> Unit) =
    Page(stringResource(R.string.vault), onClose, snackbar) { content() }

@Composable
private fun PasswordField(state: TextFieldState, @StringRes label: Int, isError: Boolean = false) =
    OutlinedSecureTextField(state, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, isError = isError)

@Composable
private fun NewPassword(@StringRes action: Int, isBusy: Boolean, onChosen: (String) -> Unit) {
    // Deliberately not saved: passwords must not reach Android's saved state.
    val password = remember { TextFieldState() }
    val repeated = remember { TextFieldState() }
    val matches = password.text.toString() == repeated.text.toString()
    PasswordField(password, R.string.vault_password)
    PasswordField(repeated, R.string.repeat_password, isError = repeated.text.isNotEmpty() && !matches)
    Text(stringResource(R.string.password_advice, MIN_PASSWORD), style = MaterialTheme.typography.bodySmall)
    Button({ onChosen(password.text.toString()) }, enabled = !isBusy && matches && password.text.length >= MIN_PASSWORD) {
        Text(stringResource(action))
    }
    if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun Unlock(vaultId: String, isBusy: Boolean, viewModel: VaultViewModel) {
    val context = LocalContext.current
    var recovering by rememberSaveable { mutableStateOf(false) }
    val password = remember { TextFieldState() }
    val key = rememberTextFieldState()
    if (recovering) {
        Text(stringResource(R.string.recovery_explanation))
        OutlinedTextField(key, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.recovery_key)) })
    } else {
        Text(stringResource(R.string.vault_is_locked))
        PasswordField(password, R.string.vault_password)
    }
    Button({
        if (recovering) viewModel.recover(key.text.toString()) else viewModel.unlock(password.text.toString())
    }, enabled = !isBusy && (if (recovering) key else password).text.isNotEmpty()) {
        Text(stringResource(R.string.unlock_vault))
    }
    if (!recovering && viewModel.usesBiometrics(vaultId)) {
        TextButton({ viewModel.unlockWithBiometrics(context, vaultId) }, enabled = !isBusy) {
            Text(stringResource(R.string.use_biometrics))
        }
    }
    TextButton({ recovering = !recovering }) {
        Text(stringResource(if (recovering) R.string.use_password else R.string.use_recovery_key))
    }
    if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun RecoveryKeyDialog(key: String, onKept: () -> Unit) {
    var isKept by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        // Leaving by accident would lose the key.
        onDismissRequest = {},
        title = { Text(stringResource(R.string.recovery_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.keep_recovery_key))
                // Four groups to a line, so that none is broken in the middle.
                Text(key.chunked(20).joinToString("\n"), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                Row(
                    Modifier.toggleable(isKept, role = Role.Checkbox) { isKept = it },
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Checkbox(isKept, onCheckedChange = null)
                    Text(stringResource(R.string.recovery_key_kept))
                }
            }
        },
        confirmButton = { TextButton(onKept, enabled = isKept) { Text(stringResource(R.string.ok)) } },
    )
}

@Composable
private fun Contents(
    vaultId: String,
    isBusy: Boolean,
    onClose: () -> Unit,
    snackbar: SnackbarHostState,
    viewModel: VaultViewModel,
) {
    val context = LocalContext.current
    val contents by viewModel.contents.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf<VaultItem?>(null) }
    var changingPassword by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) viewModel.add(it)
    }
    if (changingPassword) {
        return Page(stringResource(R.string.change_password), { changingPassword = false }, snackbar) {
            NewPassword(R.string.change_password, isBusy) {
                viewModel.changePassword(it)
                changingPassword = false
            }
        }
    }
    Frame(
        stringResource(R.string.vault), onClose, snackbar,
        actions = {
            Menu(
                buildList {
                    add(R.string.lock_vault to viewModel::lock)
                    add(R.string.change_password to { changingPassword = true })
                    add(R.string.new_recovery_key to viewModel::replaceRecoveryKey)
                    if (viewModel.canUseBiometrics) {
                        val isOn = viewModel.usesBiometrics(vaultId)
                        add((if (isOn) R.string.biometrics_disable else R.string.biometrics_enable) to
                            { viewModel.setBiometrics(context, vaultId, !isOn) })
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.add)) },
                icon = { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add)) },
                onClick = { pick.launch(arrayOf("*/*")) },
            )
        },
    ) {
        if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val current = contents ?: return@Frame
        if (current.unreadable > 0) {
            Text(
                pluralStringResource(R.plurals.vault_unreadable, current.unreadable, current.unreadable),
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error,
            )
        }
        if (current.items.isEmpty()) return@Frame EmptyMessage(R.string.empty_vault)
        LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
            items(current.items, key = { it.entry.id.value }) { item ->
                ListItem(
                    modifier = Modifier.clickable { shown = item },
                    leadingContent = { VaultPreview(item, viewModel) },
                    supportingContent = {
                        if (item.entry.isAvailable) Text(formatSize(item.sizeBytes))
                        else Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.error)
                    },
                ) { Text(item.info.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
            }
        }
    }
    shown?.let { ItemSheet(it, isBusy, viewModel) { shown = null } }
}

@Composable
private fun VaultPreview(item: VaultItem, viewModel: VaultViewModel) {
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, item.entry.version.id) {
        value = viewModel.preview(item)?.asImageBitmap()
    }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))) {
        image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: PlaceholderIcon(if (item.category == FileCategory.VIDEO) R.drawable.ic_play else R.drawable.ic_file)
    }
}

private val VaultItem.category get() = FileCategory.of(info.mimeType)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemSheet(item: VaultItem, isBusy: Boolean, viewModel: VaultViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    var deleting by rememberSaveable { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(item.info.mimeType)) {
        if (it != null) viewModel.save(item, it)
    }
    ModalBottomSheet(onDone) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text(item.info.name, style = MaterialTheme.typography.titleLarge)
            if (item.category == FileCategory.IMAGE && item.entry.isAvailable) {
                val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, item) {
                    value = viewModel.image(item)?.asImageBitmap()
                }
                image?.let {
                    Image(it, item.info.name, Modifier.fillMaxWidth().heightIn(max = 480.dp), contentScale = ContentScale.Fit)
                } ?: if (isBusy) CircularProgressIndicator() else Unit
            }
            Text(formatSize(item.sizeBytes))
            FlowRow {
                if (item.entry.isAvailable) {
                    TextButton({ save.launch(item.info.name) }, enabled = !isBusy) { Text(stringResource(R.string.save_as)) }
                    TextButton({
                        viewModel.openInOtherApp(item) { uri ->
                            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.info.mimeType)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try {
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                viewModel.report(Notice.NO_APP)
                            }
                        }
                    }, enabled = !isBusy) { Text(stringResource(R.string.open_elsewhere)) }
                }
                TextButton({ deleting = true }) { Text(stringResource(R.string.delete_forever)) }
            }
            Text(stringResource(R.string.leaving_vault), style = MaterialTheme.typography.bodySmall)
            if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (deleting) {
        ConfirmDialog(
            R.string.delete_forever_question, R.string.delete_vault_file_explanation, R.string.delete_forever,
            { deleting = false },
            {
                viewModel.delete(item)
                onDone()
            },
        )
    }
}

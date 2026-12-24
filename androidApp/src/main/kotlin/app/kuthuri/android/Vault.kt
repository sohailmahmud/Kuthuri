package app.kuthuri.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.FileCategory
import app.kuthuri.shared.Notice
import app.kuthuri.vault.VaultItem
import app.kuthuri.vault.VaultStatus

private const val MIN_PASSWORD = 10

/** A tab of its own. Its messages are shown by the screen around it. */
@Composable
fun VaultPage(status: VaultStatus?, viewModel: VaultViewModel, onOpen: (VaultItem) -> Unit) {
    KeepOffScreenshots()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val recoveryKey by viewModel.recoveryKey.collectAsStateWithLifecycle()
    val needsPassword by viewModel.needsNewPassword.collectAsStateWithLifecycle()
    val key = recoveryKey
    when {
        key != null -> RecoveryKey(key, viewModel::recoveryKeyKept)
        status == null -> Unit
        status is VaultStatus.NotSetUp -> Form(R.string.vault) {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Symbol(R.drawable.i_lock, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Group { Line(stringResource(R.string.vault_explanation)) }
            NewPassword(R.string.create_vault, isBusy, viewModel::create)
        }
        status is VaultStatus.Locked -> Locked(status.vaultId, isBusy, viewModel)
        status is VaultStatus.Unlocked && needsPassword -> Form(R.string.change_password) {
            Group { Line(stringResource(R.string.choose_new_password)) }
            NewPassword(R.string.change_password, isBusy, viewModel::changePassword)
        }
        status is VaultStatus.Unlocked -> Contents(status.vaultId, isBusy, viewModel, onOpen)
    }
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

/** A page without a way back, because it is the first of its tab. */
@Composable
private fun Form(title: Int, content: @Composable ColumnScope.() -> Unit) = Screen(stringResource(title), showsTitle = false) { room ->
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(room), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 640.dp), Arrangement.spacedBy(20.dp)) {
            LargeTitle(stringResource(title))
            content()
        }
    }
}

@Composable
private fun NewPassword(@StringRes action: Int, isBusy: Boolean, onChosen: (String) -> Unit) {
    // Deliberately not saved: passwords must not reach Android's saved state.
    val password = remember { TextFieldState() }
    val repeated = remember { TextFieldState() }
    val matches = password.text.toString() == repeated.text.toString()
    Group(note = stringResource(R.string.password_advice, MIN_PASSWORD)) {
        TextLine(password, stringResource(R.string.vault_password), type = KeyboardType.Password)
        TextLine(repeated, stringResource(R.string.repeat_password), type = KeyboardType.Password)
    }
    if (repeated.text.isNotEmpty() && !matches) Note(stringResource(R.string.passwords_differ), Modifier.padding(horizontal = 16.dp), isProblem = true)
    BigButton(stringResource(action), enabled = !isBusy && matches && password.text.length >= MIN_PASSWORD) { onChosen(password.text.toString()) }
    if (isBusy) Busy()
}

@Composable
private fun Busy() = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }

@Composable
private fun Locked(vaultId: String, isBusy: Boolean, viewModel: VaultViewModel) {
    val context = LocalContext.current
    var recovering by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val password = remember { TextFieldState() }
    val key = remember { TextFieldState() }
    val usesBiometrics = viewModel.usesBiometrics(vaultId)
    val open = { if (recovering) viewModel.recover(key.text.toString()) else viewModel.unlock(password.text.toString()) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Doorway(Color(0xFF0F2B27), Color(0xFF16403A), Color(0xFF0B1F1C))
        val height = maxHeight
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).heightIn(min = height).systemBarsPadding().padding(start = 24.dp, top = 62.dp, end = 24.dp, bottom = 98.dp),
            Arrangement.SpaceBetween, Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.vault), Modifier.fillMaxWidth().semantics { heading() }, Color.White, style = MaterialTheme.typography.headlineLarge)
            Box(Modifier.padding(vertical = 24.dp).size(84.dp).background(Cream, CircleShape), Alignment.Center) {
                if (isBusy) CircularProgressIndicator(Modifier.size(34.dp), Deep) else Symbol(R.drawable.i_lock, Modifier.size(38.dp), tint = Deep)
            }
            Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Text(
                    stringResource(if (recovering) R.string.recovery_explanation else R.string.vault_is_locked), color = Color.White.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                )
                if (usesBiometrics && !typing && !recovering) {
                    BigButton(stringResource(R.string.use_biometrics), kind = ButtonKind.ON_DOOR, enabled = !isBusy) { viewModel.unlockWithBiometrics(context, vaultId) }
                    Link(stringResource(R.string.use_password), color = Cream) { typing = true }
                } else {
                    Box(Modifier.background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(26.dp))) {
                        if (recovering) TextLine(key, stringResource(R.string.recovery_key), lines = TextFieldLineLimits.MultiLine())
                        else TextLine(password, stringResource(R.string.vault_password), type = KeyboardType.Password, onDone = { if (!isBusy) open() })
                    }
                    BigButton(
                        stringResource(R.string.unlock_vault), kind = ButtonKind.ON_DOOR, enabled = !isBusy && (if (recovering) key else password).text.isNotEmpty(),
                        onClick = open,
                    )
                    Link(stringResource(if (recovering) R.string.use_password else R.string.use_recovery_key), color = Cream) {
                        recovering = !recovering
                        typing = true
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryKey(key: String, onKept: () -> Unit) = Form(R.string.recovery_key) {
    var isKept by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Symbol(R.drawable.i_key, Modifier.size(46.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.write_down), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.keep_recovery_key), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
    Group {
        // Four groups to a line, so that none is broken in the middle.
        Text(
            key.chunked(20).joinToString("\n"), Modifier.fillMaxWidth().padding(20.dp), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, autoSize = TextAutoSize.StepBased(9.sp, 19.sp), maxLines = key.chunked(20).size, lineHeight = 1.7.em,
        )
    }
    Group { Toggle(stringResource(R.string.recovery_key_kept), isKept) { isKept = it } }
    BigButton(stringResource(R.string.next), enabled = isKept, onClick = onKept)
}

@Composable
private fun Contents(vaultId: String, isBusy: Boolean, viewModel: VaultViewModel, onOpen: (VaultItem) -> Unit) {
    val context = LocalContext.current
    val contents by viewModel.contents.collectAsStateWithLifecycle()
    var changingPassword by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberLazyGridState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) viewModel.add(it)
    }
    if (changingPassword) {
        return Page(stringResource(R.string.change_password), { changingPassword = false }) {
            NewPassword(R.string.change_password, isBusy) {
                viewModel.changePassword(it)
                changingPassword = false
            }
        }
    }
    val current = contents
    Screen(stringResource(R.string.vault), scroll.hasLeftTop(), trailing = {
        if (isBusy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
        Pill {
            PillMenu(
                R.drawable.i_plus, R.string.add,
                listOf(
                    Entry(R.string.add_pictures, R.drawable.i_photo) { pick.launch(MEDIA) },
                    Entry(R.string.add_files, R.drawable.i_doc) { pick.launch(arrayOf("*/*")) },
                ),
            )
            PillButton(R.drawable.i_lock, R.string.lock_vault, onClick = viewModel::lock)
        }
        Pill {
            PillMenu(
                groups = arrayOf(
                    buildList {
                        if (viewModel.canUseBiometrics) {
                            val isOn = viewModel.usesBiometrics(vaultId)
                            add(Entry(if (isOn) R.string.biometrics_disable else R.string.biometrics_enable, R.drawable.i_face) { viewModel.setBiometrics(context, vaultId, !isOn) })
                        }
                        add(Entry(R.string.change_password, R.drawable.i_key) { changingPassword = true })
                        add(Entry(R.string.new_recovery_key, R.drawable.i_doc, action = viewModel::replaceRecoveryKey))
                    },
                ),
            )
        }
    }) { room ->
        if (current == null) return@Screen
        if (current.items.isEmpty() && current.unreadable == 0) return@Screen EmptyPage(stringResource(R.string.empty_vault), stringResource(R.string.empty_vault_text), Modifier.padding(room))
        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), scroll, room,
            verticalArrangement = Arrangement.spacedBy(18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            whole("title") {
                Column {
                    LargeTitle(stringResource(R.string.vault))
                    if (current.unreadable > 0) Note(pluralStringResource(R.plurals.vault_unreadable, current.unreadable, current.unreadable), isProblem = true)
                }
            }
            items(current.items, key = { it.entry.id.value }) { item ->
                Column(Modifier.clip(RoundedCornerShape(18.dp)).clickable { onOpen(item) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface)) { VaultPreview(item, viewModel) }
                    Text(
                        item.info.name, Modifier.padding(top = 7.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (item.entry.isAvailable) Note(formatSize(item.sizeBytes)) else Note(stringResource(R.string.unavailable), isProblem = true)
                }
            }
            whole("note") { Footnote(stringResource(R.string.vault_note)) }
        }
    }
}

@Composable
private fun VaultPreview(item: VaultItem, viewModel: VaultViewModel) {
    val image by produceState<ImageBitmap?>(null, item.entry.version.id) {
        value = viewModel.preview(item)?.asImageBitmap()
    }
    image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: PlaceholderIcon(item.category.icon, 44)
}

private val VaultItem.category get() = FileCategory.of(info.mimeType)

/** One file of the open vault, inside a sheet. */
@Composable
fun VaultItemPage(item: VaultItem, viewModel: VaultViewModel) {
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val close = rememberSheetClose()
    var deleting by rememberSaveable { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(item.info.mimeType)) {
        if (it != null) viewModel.save(item, it)
    }
    val open = {
        viewModel.openInOtherApp(item) { uri ->
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.info.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.report(Notice.NO_APP)
            }
        }
    }
    Page(item.info.name, onBack = null) {
        if (item.category == FileCategory.IMAGE && item.entry.isAvailable) {
            val image by produceState<ImageBitmap?>(null, item) { value = viewModel.image(item)?.asImageBitmap() }
            image?.let {
                Image(it, item.info.name, Modifier.fillMaxWidth().heightIn(max = 480.dp).clip(RoundedCornerShape(26.dp)), contentScale = ContentScale.Fit)
            }
        }
        if (isBusy) Busy()
        Group { Line(stringResource(R.string.detail_size), value = formatSize(item.sizeBytes)) }
        if (item.entry.isAvailable) {
            Group(note = stringResource(R.string.leaving_vault), inset = 60) {
                ActionLine(stringResource(R.string.save_as), R.drawable.i_down, enabled = !isBusy) { save.launch(item.info.name) }
                ActionLine(stringResource(R.string.open_elsewhere), R.drawable.i_share, enabled = !isBusy, onClick = open)
            }
        }
        Group { ActionLine(stringResource(R.string.delete_forever), isDangerous = true) { deleting = true } }
    }
    if (deleting) {
        ConfirmDialog(
            R.string.delete_forever_question, R.string.delete_vault_file_explanation, R.string.delete_forever, { deleting = false }, isDangerous = true,
        ) {
            viewModel.delete(item)
            close()
        }
    }
}

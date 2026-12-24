package app.kuthuri.android

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

enum class ThemeMode(val label: Int) {
    SYSTEM(R.string.theme_system),
    LIGHT(R.string.theme_light),
    DARK(R.string.theme_dark),
}

data class Look(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val startWithPhotos: Boolean = false,
)

/** How the app looks on this device. */
class Appearance(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    val look: StateFlow<Look> field = MutableStateFlow(
        Look(
            ThemeMode.entries.find { it.name == preferences.getString("mode", null) } ?: ThemeMode.SYSTEM,
            preferences.getBoolean("startWithPhotos", false),
        ),
    )

    fun set(new: Look) {
        look.value = new
        preferences.edit {
            putString("mode", new.mode.name)
            putBoolean("startWithPhotos", new.startWithPhotos)
        }
    }
}

private enum class SettingsPage { BACKUP, IMPORT, STORAGE, DEVICES, APPEARANCE, ABOUT }

/** Everything about the account and the app, in one sheet. */
@Composable
fun SettingsPages(viewModel: ExplorerViewModel) {
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val back = { page = null }
    when (page) {
        SettingsPage.BACKUP -> BackupPage(back)
        SettingsPage.IMPORT -> ImportPage(back)
        SettingsPage.STORAGE -> StoragePage(back, viewModel::checkStorage)
        SettingsPage.DEVICES -> DevicesPage(back, viewModel)
        SettingsPage.APPEARANCE -> AppearancePage(back)
        SettingsPage.ABOUT -> AboutPage(back)
        null -> Overview(viewModel) { page = it }
    }
}

@Composable
private fun Overview(viewModel: ExplorerViewModel, backups: BackupViewModel = koinViewModel(), appearance: Appearance = koinInject(), onOpen: (SettingsPage) -> Unit) =
    Page(stringResource(R.string.settings), onBack = null) {
        val overview by viewModel.overview.collectAsStateWithLifecycle()
        val profiles by backups.profiles.collectAsStateWithLifecycle()
        val look by appearance.look.collectAsStateWithLifecycle()
        var signingOut by rememberSaveable { mutableStateOf(false) }
        Group {
            Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                AppMark(52.dp)
                Column {
                    Text(stringResource(R.string.your_account), style = MaterialTheme.typography.titleMedium)
                    Note(overview?.lastSyncedAt?.let { stringResource(R.string.last_synced, relative(it)) } ?: stringResource(R.string.never_synced))
                }
            }
        }
        Group(inset = 60) {
            val isOn = profiles?.any { !it.status.profile.isImport && it.status.profile.isEnabled }
            Line(
                stringResource(R.string.backup), icon = R.drawable.i_cloud, square = Brand, opens = true,
                value = isOn?.let { stringResource(if (it) R.string.on else R.string.off) }, onClick = { onOpen(SettingsPage.BACKUP) },
            )
            Line(stringResource(R.string.import_files), icon = R.drawable.i_down, square = Blue, opens = true, onClick = { onOpen(SettingsPage.IMPORT) })
            Line(stringResource(R.string.storage), icon = R.drawable.i_pie, square = Orange, opens = true, onClick = { onOpen(SettingsPage.STORAGE) })
            Line(
                stringResource(R.string.devices), icon = R.drawable.i_phone, square = Gray, opens = true, value = overview?.devices?.size?.takeIf { it > 0 }?.toString(),
                onClick = { onOpen(SettingsPage.DEVICES) },
            )
        }
        Group(inset = 60) {
            Line(
                stringResource(R.string.appearance), icon = R.drawable.i_sun, square = Plum, opens = true, value = stringResource(look.mode.label),
                onClick = { onOpen(SettingsPage.APPEARANCE) },
            )
            Line(stringResource(R.string.about_and_privacy), icon = R.drawable.i_info, square = Gray, opens = true, onClick = { onOpen(SettingsPage.ABOUT) })
        }
        Group(note = stringResource(R.string.sign_out_note)) { ActionLine(stringResource(R.string.sign_out), isDangerous = true) { signingOut = true } }
        if (signingOut) {
            ConfirmDialog(R.string.sign_out_question, R.string.sign_out_explanation, R.string.sign_out, { signingOut = false }, isDangerous = true) {
                viewModel.navigator.reset()
                viewModel.signOut()
            }
        }
    }

/** The app's icon. */
@Composable
fun AppMark(size: Dp) = Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(Door), Alignment.Center) {
    // The mark leaves room around itself for the launcher to crop.
    Icon(painterResource(R.drawable.ic_mark), contentDescription = null, Modifier.requiredSize(size * 1.7f), Color.Unspecified)
}

@Composable
private fun AppearancePage(onBack: () -> Unit, appearance: Appearance = koinInject()) = Page(stringResource(R.string.appearance), onBack) {
    val look by appearance.look.collectAsStateWithLifecycle()
    Group {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(16.dp), Arrangement.spacedBy(14.dp)) {
            for (mode in ThemeMode.entries) Theme(mode, look.mode == mode, Modifier.weight(1f)) { appearance.set(look.copy(mode = mode)) }
        }
    }
    Group(title = stringResource(R.string.start_with), note = stringResource(R.string.appearance_note)) {
        for ((photos, label) in listOf(false to R.string.files, true to R.string.photos)) {
            Choice(stringResource(label), look.startWithPhotos == photos) { appearance.set(look.copy(startWithPhotos = photos)) }
        }
    }
}

@Composable
private fun Theme(mode: ThemeMode, isChosen: Boolean, modifier: Modifier, onChoose: () -> Unit) = Column(
    modifier.selectable(isChosen, role = Role.RadioButton, onClick = onChoose), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
) {
    val shape = RoundedCornerShape(16.dp)
    val edge = if (isChosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Row(Modifier.fillMaxWidth().height(110.dp).clip(shape).border(if (isChosen) 3.dp else 1.dp, edge, shape)) {
        if (mode != ThemeMode.DARK) Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFF2F2F7)))
        if (mode != ThemeMode.LIGHT) Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF1C1C1E)))
    }
    Text(stringResource(mode.label), style = MaterialTheme.typography.bodyMedium)
}

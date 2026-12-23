package app.kuthuri.android

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.koinInject

enum class ThemeMode(val label: Int) {
    SYSTEM(R.string.theme_system),
    LIGHT(R.string.theme_light),
    DARK(R.string.theme_dark),
}

data class Look(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    /** Colours taken from the wallpaper, on Android 12 and later. */
    val wallpaperColors: Boolean = true,
    val startWithPhotos: Boolean = false,
)

/** How the app looks on this device. */
class Appearance(context: Context) {
    private val preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    val look: StateFlow<Look> field = MutableStateFlow(
        Look(
            ThemeMode.entries.find { it.name == preferences.getString("mode", null) } ?: ThemeMode.SYSTEM,
            preferences.getBoolean("wallpaperColors", true),
            preferences.getBoolean("startWithPhotos", false),
        ),
    )

    fun set(new: Look) {
        look.value = new
        preferences.edit {
            putString("mode", new.mode.name)
            putBoolean("wallpaperColors", new.wallpaperColors)
            putBoolean("startWithPhotos", new.startWithPhotos)
        }
    }
}

@Composable
fun AppearanceScreen(onClose: () -> Unit, appearance: Appearance = koinInject()) =
    Page(stringResource(R.string.appearance), onClose) {
        val look by appearance.look.collectAsStateWithLifecycle()
        Choices(R.string.theme, ThemeMode.entries.map { it to it.label }, look.mode) { appearance.set(look.copy(mode = it)) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Row(
                Modifier.fillMaxWidth().toggleable(look.wallpaperColors, role = Role.Switch) {
                    appearance.set(look.copy(wallpaperColors = it))
                }.padding(vertical = 8.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.wallpaper_colors), Modifier.weight(1f))
                Switch(look.wallpaperColors, onCheckedChange = null)
            }
        }
        Choices(R.string.start_with, listOf(false to R.string.files, true to R.string.photos), look.startWithPhotos) {
            appearance.set(look.copy(startWithPhotos = it))
        }
    }

@Composable
private fun <T> Choices(title: Int, options: List<Pair<T, Int>>, chosen: T, onChoose: (T) -> Unit) {
    Column(Modifier.selectableGroup()) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        for ((value, label) in options) {
            Row(
                Modifier.fillMaxWidth().selectable(value == chosen, role = Role.RadioButton) { onChoose(value) }
                    .padding(vertical = 12.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                RadioButton(value == chosen, onClick = null)
                Text(stringResource(label))
            }
        }
    }
}

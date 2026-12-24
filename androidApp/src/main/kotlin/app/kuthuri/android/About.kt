package app.kuthuri.android

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.kuthuri.domain.TransferStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private enum class AboutPart { PRIVACY, LICENSES, REPORT }

/** Reachable without signing in, because problems and questions can come before that. */
@Composable
fun AboutPage(onClose: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<AboutPart?>(null) }
    when (page) {
        AboutPart.PRIVACY -> return Document(R.string.privacy_policy, "privacy-policy.md") { page = null }
        AboutPart.LICENSES -> return Document(R.string.licenses, "licenses.md") { page = null }
        AboutPart.REPORT -> return ReportScreen { page = null }
        null -> Unit
    }
    Page(stringResource(R.string.about), onClose) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
            AppMark(96.dp)
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.headlineSmall)
            Note(stringResource(R.string.independent))
        }
        Group(title = stringResource(R.string.where_files_are)) {
            Line(stringResource(R.string.sign_in_disclosure))
            Line(stringResource(R.string.no_promise))
        }
        Group(inset = 60) {
            Line(stringResource(R.string.privacy_policy), icon = R.drawable.i_doc, opens = true, onClick = { page = AboutPart.PRIVACY })
            Line(stringResource(R.string.licenses), icon = R.drawable.i_list, opens = true, onClick = { page = AboutPart.LICENSES })
            Line(stringResource(R.string.report_problem), icon = R.drawable.i_info, opens = true, onClick = { page = AboutPart.REPORT })
        }
    }
}

/** One of the texts in docs/legal, which are built into the app. Only headings are marked up. */
@Composable
private fun Document(title: Int, name: String, onClose: () -> Unit) = Page(stringResource(title), onClose, gap = 14.dp) {
    val context = LocalContext.current
    val text by produceState("") {
        value = withContext(Dispatchers.IO) { context.assets.open(name).use { it.reader().readText() } }
    }
    for (paragraph in text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("# ") }) {
        if (paragraph.startsWith("## ")) {
            Text(paragraph.drop(3), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        } else {
            // Lines are wrapped in the file; only list entries begin new ones.
            Text(paragraph.replace(Regex("\n(?!- )\\s*"), " "))
        }
    }
}

@Composable
private fun ReportScreen(onClose: () -> Unit) = Page(stringResource(R.string.report_problem), onClose) {
    val context = LocalContext.current
    val coordinator = koinInject<StorageCoordinator>()
    val transfers = koinInject<TransferStore>()
    val crashes = koinInject<CrashLog>()
    val report by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) {
            val status = coordinator.status.value
            val jobs = status.account?.let { transfers.observeJobs(it.id).first() }.orEmpty()
            diagnosticReport(context, status, jobs, crashes.read())
        }
    }
    Text(stringResource(R.string.report_explanation))
    BigButton(stringResource(R.string.share_report), enabled = report != null) { report?.let(context::shareText) }
    SelectionContainer {
        Text(report.orEmpty(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

private fun Context.shareText(text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(intent, null))
}

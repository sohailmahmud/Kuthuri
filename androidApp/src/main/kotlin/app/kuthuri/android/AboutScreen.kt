package app.kuthuri.android

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import app.kuthuri.domain.TransferStore
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private enum class AboutPage { PRIVACY, LICENSES, REPORT }

/** Reachable without signing in, because problems and questions can come before that. */
@Composable
fun AboutScreen(onClose: () -> Unit) {
    var page by rememberSaveable { mutableStateOf<AboutPage?>(null) }
    when (page) {
        AboutPage.PRIVACY -> return Document(R.string.privacy_policy, "privacy-policy.md") { page = null }
        AboutPage.LICENSES -> return Document(R.string.licenses, "licenses.md") { page = null }
        AboutPage.REPORT -> return ReportScreen { page = null }
        null -> Unit
    }
    Page(stringResource(R.string.about), onClose) {
        Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.sign_in_disclosure))
        Text(stringResource(R.string.no_promise))
        TextButton({ page = AboutPage.PRIVACY }) { Text(stringResource(R.string.privacy_policy)) }
        TextButton({ page = AboutPage.LICENSES }) { Text(stringResource(R.string.licenses)) }
        TextButton({ page = AboutPage.REPORT }) { Text(stringResource(R.string.report_problem)) }
    }
}

/** One of the texts in docs/legal, which are built into the app. Only headings are marked up. */
@Composable
private fun Document(title: Int, name: String, onClose: () -> Unit) = Page(stringResource(title), onClose) {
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
    Button({ report?.let(context::shareText) }, enabled = report != null) { Text(stringResource(R.string.share_report)) }
    SelectionContainer {
        Text(report.orEmpty(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}

private fun Context.shareText(text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(intent, null))
}

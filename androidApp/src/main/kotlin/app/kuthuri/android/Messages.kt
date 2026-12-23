package app.kuthuri.android

import android.content.Context
import app.kuthuri.shared.Message
import app.kuthuri.shared.Notice

fun Message.text(context: Context): String = when (this) {
    is Message.Text -> text
    is Message.Simple -> context.getString(notice.text)
    is Message.NotAdded -> context.getString(R.string.add_failed, name, reason ?: context.getString(R.string.unreadable_file))
    is Message.Checked -> context.getString(R.string.check_result, entries, newlyMissing)
}

private val Notice.text: Int
    get() = when (this) {
        Notice.COPYING -> R.string.copy_started
        Notice.DOWNLOAD_STARTED -> R.string.download_started
        Notice.PREPARING_SHARE -> R.string.preparing_share
        Notice.NOTHING_TO_SHARE -> R.string.nothing_to_share
        Notice.VERSION_CHOSEN -> R.string.version_chosen
        Notice.SYNCED -> R.string.synced
        Notice.INVALID_NAME -> R.string.invalid_name
        Notice.NAME_TAKEN -> R.string.name_taken
        Notice.FOLDER_INTO_ITSELF -> R.string.folder_into_itself
        Notice.NOT_FOUND -> R.string.not_found
        Notice.SAVED -> R.string.saved
        Notice.SAVE_FAILED -> R.string.save_failed
        Notice.UNREADABLE_FILE -> R.string.unreadable_file
        Notice.NO_APP -> R.string.no_app
        Notice.WRONG_PASSWORD -> R.string.wrong_password
        Notice.WRONG_RECOVERY_KEY -> R.string.wrong_recovery_key
        Notice.PASSWORD_CHANGED -> R.string.password_changed
        Notice.VAULT_ADDED -> R.string.vault_added
        Notice.VAULT_EXISTS -> R.string.vault_exists
        Notice.VAULT_DAMAGED -> R.string.vault_damaged
        Notice.VAULT_LOCKED_MEANWHILE -> R.string.vault_locked_meanwhile
        Notice.BIOMETRICS_ON -> R.string.biometrics_on
        Notice.BIOMETRICS_RESET -> R.string.biometrics_reset
    }

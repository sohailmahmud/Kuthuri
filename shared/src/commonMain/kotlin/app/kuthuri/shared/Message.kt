package app.kuthuri.shared

/** Something to tell the user once. Each app has its own words for it. */
sealed interface Message {
    /** Already in words, usually from Telegram. */
    data class Text(val text: String) : Message

    data class Simple(val notice: Notice) : Message

    /** [reason] is null if the file could not be read. */
    data class NotAdded(val name: String, val reason: String?) : Message

    data class Checked(val entries: Int, val newlyMissing: Int) : Message
}

enum class Notice {
    COPYING, DOWNLOAD_STARTED, PREPARING_SHARE, NOTHING_TO_SHARE, VERSION_CHOSEN, SYNCED,
    INVALID_NAME, NAME_TAKEN, FOLDER_INTO_ITSELF, NOT_FOUND,
    SAVED, SAVE_FAILED, UNREADABLE_FILE, NO_APP,
    WRONG_PASSWORD, WRONG_RECOVERY_KEY, PASSWORD_CHANGED, VAULT_ADDED, VAULT_EXISTS, VAULT_DAMAGED, VAULT_LOCKED_MEANWHILE,
    BIOMETRICS_ON, BIOMETRICS_RESET,
}

package com.artur282.fin.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.artur282.fin.ui.accounts.AccountListFilter

/**
 * Screens shown over the tab content. MainShell keeps a back stack of them so
 * the bottom bar hides while a detail is open and system back pops one level.
 */
sealed interface DetailTarget {
    val id: String

    /** An account opened from Home or the accounts list. */
    data class Account(override val id: String) : DetailTarget

    /** A move opened from Moves. */
    data class Move(override val id: String) : DetailTarget

    /** The accounts list opened from Home (all, active or archived). */
    data class AccountList(val filter: String = AccountListFilter.ALL) : DetailTarget {
        override val id: String
            get() = "accounts"
    }

    /** A server-backed feature screen opened from the More hub (issue #81). */
    data class Feature(override val id: String) : DetailTarget
}

/** Encodes one target as a saveable string so the stack survives process death. */
private fun DetailTarget.encode(): String = when (this) {
    is DetailTarget.Account -> "account|$id"
    is DetailTarget.Move -> "move|$id"
    is DetailTarget.AccountList -> "accounts|$filter"
    is DetailTarget.Feature -> "feature|$id"
}

private fun decodeDetailTarget(value: String): DetailTarget? {
    val separator = value.indexOf('|')
    if (separator < 0) return null
    val kind = value.substring(0, separator)
    val argument = value.substring(separator + 1)
    if (argument.isEmpty()) return null
    return when (kind) {
        "account" -> DetailTarget.Account(argument)
        "move" -> DetailTarget.Move(argument)
        "accounts" -> DetailTarget.AccountList(argument)
        "feature" -> DetailTarget.Feature(argument)
        else -> null
    }
}

/** Survives configuration changes and process death next to the selected tab. */
val DetailTargetStackSaver: Saver<List<DetailTarget>, Any> = listSaver(
    save = { stack -> stack.map { it.encode() } },
    restore = { saved -> saved.mapNotNull(::decodeDetailTarget) },
)

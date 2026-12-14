package com.artur282.fin.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.artur282.fin.ui.accounts.AccountListFilter

/**
 * The detail screen currently shown over the tab content. MainShell keeps it so
 * the bottom bar can hide and system back can close the detail without a
 * navigation library.
 */
sealed interface DetailTarget {
    val id: String

    /** An account opened from Home. */
    data class Account(override val id: String) : DetailTarget

    /** A move opened from Moves. */
    data class Move(override val id: String) : DetailTarget

    /** The accounts list opened from Home (all, active or archived). */
    data class AccountList(val filter: String = AccountListFilter.ALL) : DetailTarget {
        override val id: String
            get() = "accounts"
    }
}

/** Survives configuration changes and process death next to the selected tab. */
val DetailTargetSaver: Saver<DetailTarget?, Any> = listSaver(
    save = { target ->
        when (target) {
            null -> emptyList<String>()
            is DetailTarget.Account -> listOf("account", target.id)
            is DetailTarget.Move -> listOf("move", target.id)
            is DetailTarget.AccountList -> listOf("accounts", target.filter)
        }
    },
    restore = { saved ->
        when (saved.firstOrNull()) {
            "account" -> saved.getOrNull(1)?.let { DetailTarget.Account(it) }
            "move" -> saved.getOrNull(1)?.let { DetailTarget.Move(it) }
            "accounts" -> DetailTarget.AccountList(
                saved.getOrNull(1) ?: AccountListFilter.ALL,
            )
            else -> null
        }
    },
)

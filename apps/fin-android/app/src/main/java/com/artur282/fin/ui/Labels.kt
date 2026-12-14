package com.artur282.fin.ui

/**
 * Copy shared by Home and Reports. The count is the API's
 * `excluded_transactions`: transactions in another currency, which v1 never
 * converts. The old "transfers excluded" wording was wrong.
 */
fun excludedTransactionsLabel(count: Int): String =
    "$count transactions in other currencies excluded"

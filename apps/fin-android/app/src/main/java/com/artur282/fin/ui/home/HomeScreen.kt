package com.artur282.fin.ui.home

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artur282.fin.domain.Money
import com.artur282.fin.ui.accounts.AccountListFilter
import com.artur282.fin.ui.accounts.AccountNoticeCard
import com.artur282.fin.ui.accounts.AccountsViewModel
import com.artur282.fin.ui.components.SenalButton
import com.artur282.fin.ui.components.SenalButtonVariant
import com.artur282.fin.ui.components.SenalCard
import com.artur282.fin.ui.components.SenalDivider
import com.artur282.fin.ui.components.SenalEmptyState
import com.artur282.fin.ui.components.SenalErrorCard
import com.artur282.fin.ui.components.SenalKeyValueRow
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalLoading
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionTitle
import com.artur282.fin.ui.excludedTransactionsLabel
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal
import java.util.Locale

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    accountsViewModel: AccountsViewModel,
    onAccountClick: (String) -> Unit,
    onOpenAccounts: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val accountsState by accountsViewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.load() }
    // Local mode updates Room immediately; reload balances after an account write.
    LaunchedEffect(accountsState.revision) {
        if (accountsState.revision > 0) viewModel.load()
    }

    val totals = remember(state.balances) {
        state.balances
            .groupBy { it.currency.uppercase(Locale.ROOT) }
            .mapValues { entry -> entry.value.sumOf { it.balanceMinor } }
            .toSortedMap()
    }

    Column(
        modifier = modifier
            .senalContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        SenalPageHeader(
            title = "Home",
            subtitle = state.report?.let { "Monthly overview · ${it.month} · ${it.currency}" }
                ?: "Monthly overview",
            onRefresh = viewModel::load,
            refreshing = state.loading,
        )
        Spacer(Modifier.height(16.dp))

        state.error?.let { message ->
            SenalErrorCard(
                message = message,
                requestId = state.requestId,
                onRetry = viewModel::load,
            )
            Spacer(Modifier.height(16.dp))
        }

        accountsState.error?.let { message ->
            AccountNoticeCard(message, error = true) { accountsViewModel.clearNotice() }
            Spacer(Modifier.height(16.dp))
        }
        accountsState.notice?.let { message ->
            AccountNoticeCard(message) { accountsViewModel.clearNotice() }
            Spacer(Modifier.height(16.dp))
        }

        if (state.loading && state.balances.isEmpty() && state.report == null) {
            SenalCard { SenalLoading("Reading balances and report") }
            Spacer(Modifier.height(16.dp))
        }

        SenalCard {
            SenalLabel("Total balance")
            Spacer(Modifier.height(8.dp))
            if (totals.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading accounts" else "No accounts yet")
            } else {
                totals.entries.forEachIndexed { index, entry ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SenalLabel(entry.key)
                        SenalMoney(
                            text = Money.format(entry.value, entry.key),
                            color = if (entry.value < 0) Signal else Ink,
                            style = SenalNumberLarge,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SenalSectionTitle("This month")
                SenalLabel(state.report?.month ?: "—")
            }
            Spacer(Modifier.height(8.dp))
            val report = state.report
            if (report == null) {
                SenalEmptyState(if (state.loading) "Loading report" else "No report yet")
            } else {
                SenalKeyValueRow(
                    label = "Income",
                    value = "+${Money.format(report.incomeMinor, report.currency)}",
                    valueColor = Positive,
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Expenses",
                    value = "-${Money.format(report.expensesMinor, report.currency)}",
                    valueColor = Signal,
                )
                SenalDivider()
                SenalKeyValueRow(
                    label = "Net",
                    value = Money.signed(report.netMinor, report.currency),
                    valueColor = if (report.netMinor >= 0) Positive else Signal,
                    valueStyle = SenalNumber,
                )
                if (report.excludedTransactions > 0) {
                    Spacer(Modifier.height(4.dp))
                    SenalEmptyState(excludedTransactionsLabel(report.excludedTransactions))
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        SenalCard {
            SenalSectionTitle("Accounts")
            Spacer(Modifier.height(8.dp))
            if (state.balances.isEmpty()) {
                SenalEmptyState(if (state.loading) "Loading accounts" else "No accounts yet")
            } else {
                state.balances.forEachIndexed { index, balance ->
                    if (index > 0) SenalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAccountClick(balance.accountId) }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = balance.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = Ink,
                            )
                            Spacer(Modifier.height(2.dp))
                            SenalLabel(balance.currency, color = Muted)
                        }
                        SenalMoney(
                            text = Money.format(balance.balanceMinor, balance.currency),
                            color = if (balance.balanceMinor < 0) Signal else Ink,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SenalButton(
                text = "New account",
                onClick = accountsViewModel::openCreate,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                SenalButton(
                    text = "All accounts",
                    onClick = { onOpenAccounts(AccountListFilter.ALL) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                SenalButton(
                    text = "Archived",
                    onClick = { onOpenAccounts(AccountListFilter.ARCHIVED) },
                    variant = SenalButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

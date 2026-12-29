package com.artur282.fin.ui.home

import com.artur282.fin.ui.components.senalContentWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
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
import com.artur282.fin.ui.components.SenalLabel
import com.artur282.fin.ui.components.SenalMonogram
import com.artur282.fin.ui.components.SenalMoney
import com.artur282.fin.ui.components.SenalPageHeader
import com.artur282.fin.ui.components.SenalSectionHeader
import com.artur282.fin.ui.components.SenalSkeleton
import com.artur282.fin.ui.components.SenalSplitBar
import com.artur282.fin.ui.components.senalSplitFraction
import com.artur282.fin.ui.excludedTransactionsLabel
import com.artur282.fin.ui.i18n.Text
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.theme.Gray
import com.artur282.fin.ui.theme.Ink
import com.artur282.fin.ui.theme.Muted
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.theme.Positive
import com.artur282.fin.ui.theme.SenalNumber
import com.artur282.fin.ui.theme.SenalNumberLarge
import com.artur282.fin.ui.theme.Signal
import com.artur282.fin.ui.theme.SignalOnDark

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

    val totals = remember(state.balances) { balanceTotals(state.balances) }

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

        // A failed load with no data shows the error card only; empty-state
        // cards below it would read as "no accounts / no report".
        val failedWithoutData = homeFailedWithoutData(state.error, state.balances, state.report)

        if (!failedWithoutData) {
            if (state.loading && state.balances.isEmpty() && state.report == null) {
                SenalCard { SenalSkeleton("Reading balances and report") }
                Spacer(Modifier.height(16.dp))
            }

            SenalCard(background = Ink, contentColor = Paper) {
                SenalSectionHeader(
                    title = "Total balance",
                    color = Paper,
                    ruleColor = Paper,
                )
                Spacer(Modifier.height(10.dp))
                if (totals.isEmpty()) {
                    if (state.loading) {
                        SenalSkeleton("Loading accounts")
                    } else {
                        Text(
                            text = "No accounts yet",
                            style = MaterialTheme.typography.labelSmall,
                            color = Gray,
                        )
                    }
                } else {
                    totals.entries.forEachIndexed { index, entry ->
                        if (index > 0) Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SenalLabel(entry.key, color = Gray)
                            SenalMoney(
                                text = Money.format(entry.value, entry.key),
                                color = if (entry.value < 0) SignalOnDark else Paper,
                                style = SenalNumberLarge,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            SenalCard {
                SenalSectionHeader(
                    title = "This month",
                    trailing = state.report?.month ?: "—",
                )
                Spacer(Modifier.height(8.dp))
                val report = state.report
                if (report == null) {
                    if (state.loading) {
                        SenalSkeleton("Loading report")
                    } else {
                        SenalEmptyState("No report yet")
                    }
                } else {
                    if (report.incomeMinor > 0 || report.expensesMinor > 0) {
                        Spacer(Modifier.height(4.dp))
                        SenalSplitBar(
                            fraction = senalSplitFraction(report.incomeMinor, report.expensesMinor),
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Column(Modifier.fillMaxWidth()) {
                        monthStats(report).forEachIndexed { index, stat ->
                            if (index > 0) SenalDivider()
                            MonthStatRow(stat = stat)
                        }
                    }
                    if (report.excludedTransactions > 0) {
                        Spacer(Modifier.height(4.dp))
                        SenalEmptyState(excludedTransactionsLabel(report.excludedTransactions))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            SenalCard {
                SenalSectionHeader(title = "Accounts")
                Spacer(Modifier.height(8.dp))
                if (state.balances.isEmpty()) {
                    if (state.loading) {
                        SenalSkeleton("Loading accounts")
                    } else {
                        SenalEmptyState("No accounts yet")
                    }
                } else {
                    state.balances.forEachIndexed { index, balance ->
                        if (index > 0) SenalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .semantics(mergeDescendants = true) {}
                                .clickable(role = Role.Button) { onAccountClick(balance.accountId) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SenalMonogram(text = accountMonogram(translateUiText(balance.name)))
                            Spacer(Modifier.width(12.dp))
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
                                modifier = Modifier.padding(start = 8.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.titleLarge,
                                color = Muted,
                                modifier = Modifier.clearAndSetSemantics {},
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SenalButton(
                        text = "All accounts",
                        onClick = { onOpenAccounts(AccountListFilter.ALL) },
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                    SenalButton(
                        text = "Archived",
                        onClick = { onOpenAccounts(AccountListFilter.ARCHIVED) },
                        variant = SenalButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** Label on the left, full money value on the right: never truncates. */
@Composable
private fun MonthStatRow(stat: MonthStat) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SenalLabel(stat.label)
        SenalMoney(
            text = stat.value,
            color = when (stat.tone) {
                MonthStatTone.Positive -> Positive
                MonthStatTone.Signal -> Signal
            },
            style = SenalNumber,
        )
    }
}

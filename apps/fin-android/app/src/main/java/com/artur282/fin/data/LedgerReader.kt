package com.artur282.fin.data

import com.artur282.fin.data.api.AccountBalanceDto
import com.artur282.fin.data.api.MonthlyReportDto

/**
 * The read surface Home and Reports use: the API in server mode, Room in local
 * mode (S9). Both sides return the same DTOs, so the screens do not branch.
 */
interface LedgerReader {
    suspend fun accountBalances(): List<AccountBalanceDto>

    suspend fun monthlyReport(month: String? = null, currency: String? = null): MonthlyReportDto
}

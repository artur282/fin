package com.artur282.fin.ui.moves

import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto

/**
 * Linked two-account transfer writes. The app wires the server implementation
 * (POST /v1/transfers, DELETE /v1/transfers/{id}) or the local Room one, so the
 * Moves UI stays agnostic of the active profile.
 */
interface TransferActions {
    suspend fun create(request: TransferCreateRequest): TransferDto
    suspend fun delete(transferId: String)
}

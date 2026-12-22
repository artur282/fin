package com.artur282.fin.data.api

/** Planning, framework ingestion and overview endpoints (issue #82). */
interface PlanningApi {
    suspend fun allocation(month: String?, currency: String?): AllocationDto
    suspend fun runway(currency: String?): RunwayDto
    suspend fun planningProjection(to: String?, scenario: String?): ProjectionDto
    suspend fun plannedEvents(): List<PlannedEventDto>
    suspend fun parseFramework(filename: String, content: String): FrameworkDocumentDto
    suspend fun latestFramework(): FrameworkDocumentDto?
    suspend fun applyFramework(documentId: String, request: FrameworkApplyRequestDto): FrameworkApplyResultDto

    suspend fun accounts(): List<AccountDto> = emptyList()
    suspend fun planningSettings(): PlanningSettingsDto? = null
    suspend fun updatePlanningSettings(request: PlanningSettingsUpdateDto): PlanningSettingsDto? = null
    suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto): PlannedEventDto? = null
    suspend fun deletePlannedEvent(id: String) {}
    suspend fun settlePlannedEvent(id: String) {}
    suspend fun postPlannedEvent(id: String) {}
    suspend fun reminders(): List<ReminderDto> = emptyList()
    suspend fun createReminder(request: ReminderCreateRequestDto): ReminderDto? = null
    suspend fun completeReminder(id: String) {}
    suspend fun deleteReminder(id: String) {}
    suspend fun investments(): InvestmentListDto? = null
    suspend fun createInvestment(request: InvestmentCreateRequestDto): InvestmentDto? = null
    suspend fun deleteInvestment(id: String) {}
    suspend fun planVsReal(from: String, to: String, currency: String?): PlanVsRealDto? = null
}

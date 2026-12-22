package com.artur282.fin.data.api

/** Planning, framework ingestion and overview endpoints (issue #82). */
interface PlanningApi {
    suspend fun allocation(month: String?, currency: String?): AllocationDto
    suspend fun runway(currency: String?): RunwayDto
    suspend fun planningProjection(to: String?, scenario: String?): ProjectionDto
    suspend fun plannedEvents(): List<PlannedEventDto>
    suspend fun parseFramework(filename: String, content: String): FrameworkDocumentDto
    suspend fun latestFramework(): FrameworkDocumentDto?
    suspend fun applyFramework(documentId: String): FrameworkApplyResultDto
}

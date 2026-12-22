package com.artur282.fin.ui.features

import com.artur282.fin.data.api.AllocationBucketDto
import com.artur282.fin.data.api.AllocationDto
import com.artur282.fin.data.api.FrameworkApplyRequestDto
import com.artur282.fin.data.api.FrameworkApplyResultDto
import com.artur282.fin.data.api.FrameworkDraftDto
import com.artur282.fin.data.api.FrameworkDocumentDto
import com.artur282.fin.data.api.PlannedEventDto
import com.artur282.fin.data.api.PlanningApi
import com.artur282.fin.data.api.ProjectionDto
import com.artur282.fin.data.api.RunwayDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakePlanningApi : PlanningApi {
    var parsedFilename: String? = null
    var appliedId: String? = null
    var appliedRequest: FrameworkApplyRequestDto? = null

    override suspend fun allocation(month: String?, currency: String?): AllocationDto =
        AllocationDto(
            month = "2026-12",
            currency = currency ?: "EUR",
            incomeMinor = 500_000,
            needs = AllocationBucketDto("needs", 50, 250_000, 88_000, 162_000),
            wants = AllocationBucketDto("wants", 30, 150_000, 5_000, 145_000),
            savings = AllocationBucketDto("savings", 20, 100_000, 0, 100_000),
            goalsRequiredMonthlyMinor = 65_000,
            pocketMinor = 297_000,
        )

    override suspend fun runway(currency: String?): RunwayDto =
        RunwayDto(
            currency = currency ?: "EUR",
            totalAssetsMinor = 1_500_000,
            monthlyEssentialMinor = 88_000,
            monthsCovered = 17.05,
            target3MonthsMinor = 264_000,
            target6MonthsMinor = 528_000,
        )

    override suspend fun planningProjection(to: String?, scenario: String?): ProjectionDto =
        ProjectionDto(to = to ?: "2027-01-31", scenario = scenario ?: "base", currencies = emptyList())

    override suspend fun plannedEvents(): List<PlannedEventDto> = listOf(
        PlannedEventDto(
            id = "evt-1",
            name = "Por cobrar",
            date = "2026-12-31",
            direction = "income",
            amountMinor = 11_500,
            currency = "USD",
        ),
    )

    override suspend fun parseFramework(filename: String, content: String): FrameworkDocumentDto {
        parsedFilename = filename
        return FrameworkDocumentDto(
            id = "doc-1",
            filename = filename,
            status = "parsed",
            draft = FrameworkDraftDto(),
            warnings = listOf("review"),
        )
    }

    override suspend fun latestFramework(): FrameworkDocumentDto? = null

    override suspend fun applyFramework(
        documentId: String,
        request: FrameworkApplyRequestDto,
    ): FrameworkApplyResultDto {
        appliedId = documentId
        appliedRequest = request
        return FrameworkApplyResultDto(
            documentId = documentId,
            status = "applied",
            createdAccounts = 1,
            createdCategories = 2,
            createdMilestones = 3,
            createdPlannedEvents = 4,
            createdInvestments = 1,
            createdReminders = 2,
        )
    }
}

class PlanFrameworkViewModelsTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun planLoadsAllocationRunwayEventsAndProjection() = runTest(dispatcher) {
        val vm = PlanViewModel(FakePlanningApi(), { "EUR" }, {})

        advanceUntilIdle()

        val state = vm.state.value
        assertNotNull(state.allocation)
        assertNotNull(state.runway)
        assertEquals(1, state.events.size)
        assertEquals(state.projectionTo, state.projection?.to)
        assertEquals(17.05, state.runway?.monthsCovered ?: 0.0, 0.001)
    }

    @Test
    fun frameworkParsesAndAppliesTheDraft() = runTest(dispatcher) {
        val api = FakePlanningApi()
        val vm = FrameworkViewModel(api, {})
        advanceUntilIdle()

        vm.parse()
        advanceUntilIdle()
        assertEquals("Choose a .md or .txt file first", vm.state.value.error)

        vm.onFilenameChange("marco.md")
        vm.onContentChange("# Marco financiero")
        vm.toggleApply("reminders")
        vm.parse()
        advanceUntilIdle()

        assertEquals("marco.md", api.parsedFilename)
        assertEquals("doc-1", vm.state.value.document?.id)
        assertEquals(listOf("review"), vm.state.value.document?.warnings)

        vm.apply()
        advanceUntilIdle()

        assertEquals("doc-1", api.appliedId)
        assertEquals(false, api.appliedRequest?.applyReminders)
        assertEquals(true, api.appliedRequest?.applyAccounts)
        assertEquals("applied", vm.state.value.document?.status)
        assertEquals(4, vm.state.value.applyResult?.createdPlannedEvents)
        assertTrue(vm.state.value.notice?.contains("applied") == true)
    }
}

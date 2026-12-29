package com.artur282.fin.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SenalChartsTest {

    private fun assertNear(expected: Float, actual: Float, delta: Float = 0.001f) {
        assertEquals(expected.toDouble(), actual.toDouble(), delta.toDouble())
    }

    @Test
    fun emptyValuesReturnNoBars() {
        val geometry = senalSignedBarGeometry(emptyList(), width = 300f, height = 120f)
        assertTrue(geometry.bars.isEmpty())
        assertNear(120f, geometry.baselineY)
        assertNear(300f, geometry.width)
        assertNear(120f, geometry.height)
    }

    @Test
    fun nonPositiveChartSizeDoesNotCrash() {
        val zeroWidth = senalSignedBarGeometry(
            listOf(SenalBarSpec("A", 10)),
            width = 0f,
            height = 100f,
        )
        assertTrue(zeroWidth.bars.isEmpty())

        val negativeSize = senalSignedBarGeometry(
            listOf(SenalBarSpec("A", 10)),
            width = -10f,
            height = -20f,
        )
        assertTrue(negativeSize.bars.isEmpty())
        assertNear(0f, negativeSize.baselineY)
    }

    @Test
    fun allZeroValuesProduceZeroHeightBars() {
        val geometry = senalSignedBarGeometry(
            listOf(
                SenalBarSpec("Income", 0),
                SenalBarSpec("Expenses", 0),
                SenalBarSpec("Net", 0),
            ),
            width = 300f,
            height = 100f,
            gap = 10f,
        )
        assertEquals(3, geometry.bars.size)
        geometry.bars.forEach { bar ->
            assertNear(0f, bar.height)
            assertNear(100f, bar.top)
            assertFalse(bar.negative)
        }
        assertNear(100f, geometry.baselineY)
    }

    @Test
    fun positiveOnlyValuesScaleFromBottomBaseline() {
        val geometry = senalSignedBarGeometry(
            listOf(SenalBarSpec("A", 200), SenalBarSpec("B", 100)),
            width = 300f,
            height = 100f,
            gap = 20f,
        )
        assertNear(100f, geometry.baselineY)

        val first = geometry.bars[0]
        assertNear(10f, first.left)
        assertNear(130f, first.width)
        assertNear(0f, first.top)
        assertNear(100f, first.height)
        assertFalse(first.negative)

        val second = geometry.bars[1]
        assertNear(160f, second.left)
        assertNear(130f, second.width)
        assertNear(50f, second.top)
        assertNear(50f, second.height)
        assertFalse(second.negative)
    }

    @Test
    fun negativeValuesExtendBelowTopBaseline() {
        val geometry = senalSignedBarGeometry(
            listOf(SenalBarSpec("Loss", -150)),
            width = 120f,
            height = 100f,
            gap = 20f,
        )
        assertNear(0f, geometry.baselineY)
        val bar = geometry.bars.single()
        assertTrue(bar.negative)
        assertNear(0f, bar.top)
        assertNear(100f, bar.height)
        assertNear(100f, bar.width)
    }

    @Test
    fun mixedValuesShareOneLinearScaleAroundZero() {
        val geometry = senalSignedBarGeometry(
            listOf(
                SenalBarSpec("Gain", 200),
                SenalBarSpec("Loss", -100),
                SenalBarSpec("Flat", 0),
            ),
            width = 300f,
            height = 150f,
            gap = 0f,
        )
        // Span is 300 over 150 units, so the zero baseline sits at y = 100.
        assertNear(100f, geometry.baselineY)

        val gain = geometry.bars[0]
        assertNear(0f, gain.top)
        assertNear(100f, gain.height)
        assertFalse(gain.negative)

        val loss = geometry.bars[1]
        assertNear(100f, loss.top)
        assertNear(50f, loss.height)
        assertTrue(loss.negative)

        val flat = geometry.bars[2]
        assertNear(100f, flat.top)
        assertNear(0f, flat.height)
        assertFalse(flat.negative)

        // Equal scale: the 200 bar is twice the height of the 100 bar.
        assertNear(2f, gain.height / loss.height)
    }

    @Test
    fun balancedMixedValuesCenterTheBaseline() {
        val geometry = senalSignedBarGeometry(
            listOf(SenalBarSpec("Up", 100), SenalBarSpec("Down", -100)),
            width = 220f,
            height = 140f,
            gap = 20f,
        )
        assertNear(70f, geometry.baselineY)
        assertNear(70f, geometry.bars[0].height)
        assertNear(70f, geometry.bars[1].height)
        assertTrue(geometry.bars[1].negative)
    }

    @Test
    fun barsKeepUniformWidthsAndGapsWithinBounds() {
        val values = List(12) { index ->
            SenalBarSpec("M$index", if (index % 2 == 0) 100L else -50L)
        }
        val width = 300f
        val height = 140f
        val geometry = senalSignedBarGeometry(values, width, height, gap = 8f)

        assertEquals(12, geometry.bars.size)
        geometry.bars.forEachIndexed { index, bar ->
            assertNear(17f, bar.width)
            assertNear(index * 25f + 4f, bar.left)
            assertTrue(bar.left >= 0f)
            assertTrue(bar.top >= 0f)
            assertTrue(bar.left + bar.width <= width + 0.001f)
            assertTrue(bar.top + bar.height <= height + 0.001f)
        }
        for (index in 1 until geometry.bars.size) {
            val previous = geometry.bars[index - 1]
            val current = geometry.bars[index]
            assertNear(8f, current.left - (previous.left + previous.width))
        }
    }

    @Test
    fun extremeLongValuesStayFinite() {
        val geometry = senalSignedBarGeometry(
            listOf(
                SenalBarSpec("Max", Long.MAX_VALUE),
                SenalBarSpec("Min", Long.MIN_VALUE),
            ),
            width = 200f,
            height = 100f,
            gap = 10f,
        )
        assertEquals(2, geometry.bars.size)
        assertNear(50f, geometry.baselineY)
        geometry.bars.forEach { bar ->
            assertTrue(bar.height.isFinite() && bar.top.isFinite())
            assertTrue(bar.top >= 0f)
            assertTrue(bar.top + bar.height <= 100f + 0.001f)
            assertTrue(bar.width > 0f)
        }
        assertTrue(geometry.bars[1].negative)
    }

    @Test
    fun meterFractionClampsAndHandlesZeroMaximum() {
        assertNear(0f, senalMeterFraction(0, 100))
        assertNear(0.5f, senalMeterFraction(50, 100))
        assertNear(1f, senalMeterFraction(100, 100))
        assertNear(1f, senalMeterFraction(500, 100))
        assertNear(0f, senalMeterFraction(50, 0))
        assertNear(0.25f, senalMeterFraction(-25, 100))
    }

    @Test
    fun splitFractionWeighsPositiveShare() {
        assertNear(0.5f, senalSplitFraction(100, 100))
        assertNear(0.8f, senalSplitFraction(800, 200))
        assertNear(0f, senalSplitFraction(0, 500))
        assertNear(1f, senalSplitFraction(500, 0))
        assertNear(0f, senalSplitFraction(0, 0))
        assertNear(0.2f, senalSplitFraction(100, -400))
    }

    @Test
    fun chartSummaryListsSignedFormattedValues() {
        val summary = senalChartSummary(
            listOf(
                SenalBarSpec("Income", 120_000),
                SenalBarSpec("Expenses", -45_000),
            ),
            "EUR",
        )
        assertEquals("Income +€1,200.00, Expenses -€450.00", summary)
    }
}

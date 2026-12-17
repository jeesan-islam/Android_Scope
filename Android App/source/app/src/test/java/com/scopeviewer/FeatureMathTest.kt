package com.scopeviewer

import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureMathTest {
    @Test
    fun statsAndPercentiles() {
        val histogram = IntArray(256)
        histogram[10] = 2
        histogram[20] = 1
        histogram[200] = 1
        assertEquals(ChannelStats(10, 200, 60f, 10), statsOf(histogram))
        assertEquals(20, percentile(histogram, 0.75f))
    }

    @Test
    fun colourAveragesComeBackWithinTwoLevels() {
        val bins = binOnCpu(intArrayOf(0xFFC86432.toInt()), 1, LumaPreset.REC709)
        val cell = 256 * 0 + 117 // Y of (200,100,50)
        val red = ScopeBins.averageColour(bins.data[bins.waveColourOffset(0) + cell], 1)
        assertEquals(200f, red, 2f)
    }

    @Test
    fun falseColourAndHeatEndpoints() {
        assertEquals(0xFF00003C.toInt(), falseColour(0))
        assertEquals(0xFFFFFFFF.toInt(), falseColour(255))
        assertEquals(0xFF00B300.toInt(), heatColour(0f))
    }

    @Test
    fun p3OutlinesBracketTheP3Targets() {
        fun radius(p: Pair<Float, Float>) = kotlin.math.hypot(p.first, p.second)
        val p3Red = radius(cbCr(255f, 0f, 0f))
        assert(radius(outlineInP3(REC709_TO_P3)[0]) < p3Red)
        assert(radius(outlineInP3(REC2020_TO_P3)[0]) > p3Red)
        // White stays white in every gamut.
        val (cb, cr) = cbCr(255f, 255f, 255f)
        assertEquals(0f, cb, 1e-4f)
        assertEquals(0f, cr, 1e-4f)
    }

    @Test
    fun gainDoublesTheVectorPosition() {
        assertEquals(-0.5f to -0.25f, vectorPosition(-0.25f, 0.5f, 1f))
        assertEquals(-1f to -0.5f, vectorPosition(-0.25f, 0.5f, 2f))
    }

    @Test
    fun colourSpacePicksMatchingWeights() {
        val p3 = Settings().withColourSpace(ColourSpaceMode.DISPLAY_P3)
        assertEquals(LumaPreset.P3, p3.preset)
        assertEquals(LumaPreset.REC709, p3.withColourSpace(ColourSpaceMode.SRGB).preset)
        for (preset in LumaPreset.entries) assertEquals(10000, preset.r + preset.g + preset.b)
    }

    @Test
    fun brightnessIsSavedAndLimited() {
        val saved = Settings(gridBrightness = 0.5f, traceBrightness = 2.5f)
        val read = Settings.fromJson(saved.toJson())
        assertEquals(0.5f, read.gridBrightness, 1e-6f)
        assertEquals(2.5f, read.traceBrightness, 1e-6f)
        assertEquals(1f, Settings.fromJson(org.json.JSONObject()).traceBrightness, 0f)
        assertEquals(3f, brightness(50f), 0f)
        assertEquals(0.25f, brightness(0f), 0f)
    }

    @Test
    fun orientationRoundTrips() {
        for (quarter in 0..3) for (h in listOf(false, true)) for (v in listOf(false, true)) {
            val o = Orientation(quarter, h, v)
            val (x, y) = o.toDisplay(0.2f, 0.7f)
            val (u, w) = o.toImage(x, y)
            assertEquals(0.2f, u, 1e-5f)
            assertEquals(0.7f, w, 1e-5f)
        }
        // A quarter turn clockwise moves the top-left corner to the top-right.
        assertEquals(1f to 0f, Orientation(1).toDisplay(0f, 0f))
    }
}

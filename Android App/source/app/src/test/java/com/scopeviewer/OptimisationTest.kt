package com.scopeviewer

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimisationTest {
    @Test
    fun histogramsSummedFromColumnsMatchDirectCounting() {
        for (width in intArrayOf(1, 300, 3000)) {
            val random = Random(width)
            val bins = binOnCpu(IntArray(width * 7) { random.nextInt() }, width, LumaPreset.REC709)
            val direct = bins.data.copyOfRange(0, ScopeBins.HIST_SIZE)
            bins.data.fill(0, 0, ScopeBins.HIST_SIZE)
            fillHistograms(bins)
            assertArrayEquals(direct, bins.data.copyOfRange(0, ScopeBins.HIST_SIZE))
        }
    }

    @Test
    fun onlyTheAffectedScopeIsRebuilt() {
        val bins = binOnCpu(intArrayOf(0), 1, LumaPreset.REC709)
        val other = binOnCpu(intArrayOf(0), 1, LumaPreset.REC709)
        val key = FrameKey(bins, WaveMode.LUMA, true)
        val everything = FrameChanges(waveform = true, vectorscope = true, others = true)
        assertEquals(everything, frameChanges(null, key))
        assertEquals(everything, frameChanges(key, key.copy(bins = other)))
        assertEquals(FrameChanges(true, false, false), frameChanges(key, key.copy(waveMode = WaveMode.COLOUR)))
        assertEquals(FrameChanges(false, true, false), frameChanges(key, key.copy(colourTrace = false)))
    }

    @Test
    fun peaksFallWithinTheFixedTimeAtAnyRefreshRate() {
        for (hz in intArrayOf(60, 90, 120)) {
            var previous = 1000f
            var frame = 0
            while (frame * 1000L / hz < PEAK_FALL_MS) {
                val level = peakLevel(1000f, 10f, frame * 1000L / hz)
                assertTrue(level <= previous && level >= 10f)
                previous = level
                frame++
            }
            assertEquals(10f, peakLevel(1000f, 10f, frame * 1000L / hz), 0f)
        }
        // A level that rose is shown at once.
        assertEquals(50f, peakLevel(10f, 50f, 0), 0f)
    }
}
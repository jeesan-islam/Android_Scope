package com.scopeviewer

import org.junit.Assert.assertEquals
import org.junit.Test

class ScopeMathTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val red = 0xFFFF0000.toInt()

    @Test
    fun whiteAndBlackLandAtTheEnds() {
        for (preset in LumaPreset.entries) {
            val bins = binOnCpu(intArrayOf(black, white), 2, preset)
            assertEquals(1, bins.data[768])
            assertEquals(1, bins.data[768 + 255])
            assertEquals(1, bins.data[bins.waveOffset + 256 + 255])
        }
    }

    @Test
    fun redFollowsThePresetWeights() {
        val bins = binOnCpu(intArrayOf(red), 1, LumaPreset.REC709)
        assertEquals(1, bins.data[255])
        assertEquals(1, bins.data[768 + 54])
        assertEquals(1, bins.data[bins.paradeOffset(0) + 255])
        assertEquals(1, bins.data[bins.paradeOffset(1)])
    }

    @Test
    fun wideImagesShareColumns() {
        val bins = binOnCpu(IntArray(4096) { white }, 4096, LumaPreset.REC709)
        assertEquals(MAX_COLUMNS, bins.columns)
        assertEquals(4, bins.data[bins.waveOffset + 255])
    }
}

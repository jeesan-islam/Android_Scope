package com.scopeviewer

import android.graphics.Bitmap
import android.graphics.ColorSpace
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs on a device or emulator: the shader must match the CPU reference. */
class GpuBinsTest {
    /** A Display P3 bitmap must reach the shader with its stored values, not converted ones. */
    @Test
    fun p3ValuesPassThroughUpload() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
        val bytes = ByteArray(64 * 64 * 4) { byteArrayOf(200.toByte(), 100, 50, -1)[it % 4] }
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        val raw = IntArray(64 * 64)
        readRaw(bitmap, raw)
        assertEquals(0xFFC86432.toInt(), raw[0])
        val engine = ScopeEngine()
        engine.upload(bitmap)
        val gpu = engine.compute(LumaPreset.P3)
        assertEquals(64 * 64, gpu.data[200])
        assertEquals(64 * 64, gpu.data[256 + 100])
        assertEquals(64 * 64, gpu.data[512 + 50])
        engine.release()
    }

    @Test
    fun gpuMatchesCpu() {
        val width = 1501
        val height = 1103
        val random = Random(7)
        val pixels = IntArray(width * height) { random.nextInt() or 0xFF000000.toInt() }
        val engine = ScopeEngine()
        engine.upload(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
        for (preset in LumaPreset.entries) {
            val cpu = binOnCpu(pixels, width, preset)
            val gpu = engine.compute(preset)
            val vec = cpu.vecOffset
            assertArrayEquals(cpu.data.copyOfRange(0, vec), gpu.data.copyOfRange(0, vec))
            // Float rounding may move a few pixels to a neighbouring vectorscope cell.
            var moved = 0
            for (i in vec until vec + VEC_SIZE * VEC_SIZE) moved += kotlin.math.abs(cpu.data[i] - gpu.data[i])
            assertEquals(width * height, gpu.data.copyOfRange(vec, vec + VEC_SIZE * VEC_SIZE).sum())
            val wave = cpu.waveColourOffset(0) until cpu.waveColourOffset(3)
            assertArrayEquals(cpu.data.sliceArray(wave), gpu.data.sliceArray(wave))
            assertTrue("vectorscope differs by $moved", moved < width * height / 500)
        }
        engine.release()
    }
}

package com.scopeviewer

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Density bitmaps (empty cells transparent), built off the main thread. */
class Frames(
    val waveform: Bitmap,
    val parade: Bitmap,
    val vectorscope: Bitmap,
    val rgbWaveform: Bitmap,
    /** Per column, mean R, G and B (0..255). */
    val columnAverage: Array<FloatArray>,
)

private fun peak(data: IntArray, from: Int, length: Int): Int {
    var max = 1
    for (i in from until from + length) if (data[i] > max) max = data[i]
    return max
}

private fun rgb(r: Float, g: Float, b: Float) = Color.rgb(
    r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255),
)

private fun bitmap(pixels: IntArray, width: Int, height: Int) =
    Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

/** Builds the bitmaps in parallel, keeping those of [previous] that [changes] does not touch. */
suspend fun buildFrames(key: FrameKey, previous: Frames?, changes: FrameChanges): Frames = coroutineScope {
    val bins = key.bins
    val old = previous.takeUnless { changes.others }
    val wave = if (old == null || changes.waveform) async { waveform(bins, key.waveMode) } else null
    val vector = if (old == null || changes.vectorscope) async { vectorscope(bins, key.colourTrace) } else null
    val parade = if (old == null) async { parade(bins) } else null
    val rgbWave = if (old == null) async { rgbWaveform(bins) } else null
    val average = if (old == null) async { columnAverage(bins) } else null
    Frames(
        waveform = wave?.await() ?: old!!.waveform,
        parade = parade?.await() ?: old!!.parade,
        vectorscope = vector?.await() ?: old!!.vectorscope,
        rgbWaveform = rgbWave?.await() ?: old!!.rgbWaveform,
        columnAverage = average?.await() ?: old!!.columnAverage,
    )
}

/** Has the render thread upload the bitmaps before the first frame that shows them. */
fun Frames.prepareToDraw() {
    waveform.prepareToDraw()
    parade.prepareToDraw()
    vectorscope.prepareToDraw()
    rgbWaveform.prepareToDraw()
}
private fun waveform(bins: ScopeBins, mode: WaveMode): Bitmap {
    val d = bins.data
    val columns = bins.columns
    val pixels = IntArray(columns * 256)
    val max = peak(d, bins.waveOffset, columns * 256)
    for (cell in 0 until columns * 256) {
        val count = d[bins.waveOffset + cell]
        if (count == 0) continue
        val value = cell and 255
        val density = min(1f, count * 3f / max)
        pixels[(255 - value) * columns + (cell shr 8)] = when (mode) {
            WaveMode.LUMA -> density.pow(0.7f).let { rgb(150 * it + 8, 255 * it + 10, 185 * it + 14) }
            WaveMode.FALSE_COLOUR -> density.pow(0.65f).let {
                val c = falseColour(value)
                rgb(Color.red(c) * it + 7, Color.green(c) * it + 8, Color.blue(c) * it + 11)
            }
            WaveMode.COLOUR -> density.pow(0.55f).let { a ->
                fun channel(k: Int): Float {
                    val average = ScopeBins.averageColour(d[bins.waveColourOffset(k) + cell], count)
                    return min(255f, average * (0.65f + 0.35f * a) + 30 * a) * a + 8
                }
                rgb(channel(0), channel(1), channel(2))
            }
        }
    }
    return bitmap(pixels, columns, 256)
}

private fun parade(bins: ScopeBins): Bitmap {
    val columns = bins.columns
    val colours = arrayOf(intArrayOf(255, 80, 80), intArrayOf(80, 255, 130), intArrayOf(90, 150, 255))
    val pixels = IntArray(columns * 3 * 256)
    for (channel in 0 until 3) {
        val offset = bins.paradeOffset(channel)
        val max = peak(bins.data, offset, columns * 256)
        val colour = colours[channel]
        for (cell in 0 until columns * 256) {
            val count = bins.data[offset + cell]
            if (count == 0) continue
            val a = min(1f, count * 3f / max).pow(0.7f)
            pixels[(255 - (cell and 255)) * columns * 3 + channel * columns + (cell shr 8)] =
                rgb(colour[0] * a + 8, colour[1] * a + 10, colour[2] * a + 14)
        }
    }
    return bitmap(pixels, columns * 3, 256)
}

private fun rgbWaveform(bins: ScopeBins): Bitmap {
    val columns = bins.columns
    val pixels = IntArray(columns * 256)
    val max = IntArray(3) { peak(bins.data, bins.paradeOffset(it), columns * 256) }
    for (cell in 0 until columns * 256) {
        val level = FloatArray(3) { min(1f, bins.data[bins.paradeOffset(it) + cell] * 3f / max[it]) }
        if (level[0] == 0f && level[1] == 0f && level[2] == 0f) continue
        pixels[(255 - (cell and 255)) * columns + (cell shr 8)] =
            rgb(255 * level[0] + 7, 255 * level[1] + 8, 255 * level[2] + 11)
    }
    return bitmap(pixels, columns, 256)
}

/**
 * Drawn much smaller than 512 px on a phone, so the trace is boosted: logarithmic density with a
 * high floor, full-brightness hues, and every point thickened to 3x3.
 */
private fun vectorscope(bins: ScopeBins, colourTrace: Boolean): Bitmap {
    val d = bins.data
    val cells = VEC_SIZE * VEC_SIZE
    val level = FloatArray(cells)
    val colours = IntArray(cells)
    val top = ln(peak(d, bins.vecOffset, cells) + 1f)
    for (v in 0 until cells) {
        val count = d[bins.vecOffset + v]
        if (count == 0) continue
        val a = 0.55f + 0.45f * ln(count + 1f) / top
        val index = (VEC_SIZE - 1 - v / VEC_SIZE) * VEC_SIZE + v % VEC_SIZE
        level[index] = a
        colours[index] = if (colourTrace) {
            val c = FloatArray(3) { ScopeBins.averageColour(d[bins.vecColourOffset(it) + v], count) }
            // Keep the hue but lift it to full brightness; a little white keeps deep blues readable.
            val gain = 255f / maxOf(c[0], c[1], c[2], 1f)
            rgb(c[0] * gain * 0.85f + 38, c[1] * gain * 0.85f + 38, c[2] * gain * 0.85f + 38)
        } else {
            rgb(170f, 255f, 230f)
        }
    }
    val pixels = IntArray(cells) // transparent where empty
    for (y in 0 until VEC_SIZE) for (x in 0 until VEC_SIZE) {
        var best = 0f
        var colour = 0
        for (ny in maxOf(0, y - 1)..min(VEC_SIZE - 1, y + 1)) {
            for (nx in maxOf(0, x - 1)..min(VEC_SIZE - 1, x + 1)) {
                val i = ny * VEC_SIZE + nx
                val strength = if (nx == x && ny == y) level[i] else level[i] * 0.8f
                if (strength > best) {
                    best = strength
                    colour = colours[i]
                }
            }
        }
        if (best > 0f) pixels[y * VEC_SIZE + x] = colour and 0x00FFFFFF or ((best * 255).toInt() shl 24)
    }
    return bitmap(pixels, VEC_SIZE, VEC_SIZE)
}
private fun columnAverage(bins: ScopeBins): Array<FloatArray> = Array(3) { channel ->
    val offset = bins.paradeOffset(channel)
    FloatArray(bins.columns) { col ->
        var total = 0L
        var sum = 0L
        for (value in 0 until 256) {
            val count = bins.data[offset + col * 256 + value]
            total += count
            sum += count.toLong() * value
        }
        if (total == 0L) 0f else sum.toFloat() / total
    }
}

/**
 * |A - B| heat maps. B is resampled to A's columns and scaled to A's pixel count,
 * so images of different sizes can be compared.
 */
suspend fun buildDiffFrames(a: ScopeBins, b: ScopeBins, threshold: Int): Frames = coroutineScope {
    val scale = a.pixelCount.toFloat() / b.pixelCount.coerceAtLeast(1)
    val columns = a.columns
    fun columnDiff(offsetA: Int, offsetB: Int): FloatArray {
        val columnScale = b.columns.toFloat() / columns
        return FloatArray(columns * 256) { cell ->
            val colB = (cell shr 8) * b.columns / columns
            val other = b.data[offsetB + colB * 256 + (cell and 255)]
            abs(a.data[offsetA + cell] - other * scale * columnScale)
        }
    }
    fun heat(diff: FloatArray, pixels: IntArray, index: (Int) -> Int) {
        var max = 1f
        for (v in diff) if (v > max) max = v
        for (i in diff.indices) if (diff[i] > threshold) pixels[index(i)] = heatColour(diff[i] / max)
    }
    fun columnBitmap(diff: FloatArray): Bitmap {
        val pixels = IntArray(columns * 256)
        heat(diff, pixels) { (255 - (it and 255)) * columns + (it shr 8) }
        return bitmap(pixels, columns, 256)
    }

    val channels = (0 until 3).map { async { columnDiff(a.paradeOffset(it), b.paradeOffset(it)) } }
    val vector = async {
        val cells = VEC_SIZE * VEC_SIZE
        val vec = FloatArray(cells) { abs(a.data[a.vecOffset + it] - b.data[b.vecOffset + it] * scale) }
        val pixels = IntArray(cells)
        heat(vec, pixels) { (VEC_SIZE - 1 - it / VEC_SIZE) * VEC_SIZE + it % VEC_SIZE }
        bitmap(pixels, VEC_SIZE, VEC_SIZE)
    }
    val wave = async { columnBitmap(columnDiff(a.waveOffset, b.waveOffset)) }
    val (red, green, blue) = channels.awaitAll()
    val parade = IntArray(columns * 3 * 256)
    listOf(red, green, blue).forEachIndexed { channel, diff ->
        heat(diff, parade) { (255 - (it and 255)) * columns * 3 + channel * columns + (it shr 8) }
    }
    val combined = FloatArray(columns * 256) { maxOf(red[it], green[it], blue[it]) }
    Frames(
        waveform = wave.await(),
        parade = bitmap(parade, columns * 3, 256),
        vectorscope = vector.await(),
        rgbWaveform = columnBitmap(combined),
        columnAverage = columnAverage(a),
    )
}

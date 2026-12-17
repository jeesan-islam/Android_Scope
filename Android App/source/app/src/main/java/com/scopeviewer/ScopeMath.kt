package com.scopeviewer

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Integer luma weights (x10000), so CPU and GPU binning agree exactly. */
enum class LumaPreset(val label: String, val r: Int, val g: Int, val b: Int) {
    REC709("Rec.709", 2126, 7152, 722),
    REC601("Rec.601", 2990, 5870, 1140),
    REC2020("Rec.2020", 2627, 6780, 593),
    P3("P3 weights", 2290, 6917, 793),
    ;

    fun luma(argb: Int): Float =
        (r * (argb shr 16 and 255) + g * (argb shr 8 and 255) + b * (argb and 255)) / 10000f
}

const val VEC_SIZE = 512
const val MAX_COLUMNS = 1024
private const val VEC_CELLS = VEC_SIZE * VEC_SIZE

/**
 * One flat array, same layout as the GPU buffer:
 * hist R,G,B,Y (256 each) | waveform cols*256 | parade R,G,B (cols*256 each) | vectorscope 512*512 |
 * waveform colour sums R,G,B (cols*256 each) | vectorscope colour sums R,G,B (512*512 each).
 * Colour sums hold value/4 so that a single cell cannot overflow 32 bits.
 */
class ScopeBins(val columns: Int, val data: IntArray) {
    private val plane get() = columns * 256
    val waveOffset get() = HIST_SIZE
    fun paradeOffset(channel: Int) = HIST_SIZE + plane * (1 + channel)
    val vecOffset get() = HIST_SIZE + plane * 4
    fun waveColourOffset(channel: Int) = vecOffset + VEC_CELLS + plane * channel
    fun vecColourOffset(channel: Int) = waveColourOffset(3) + VEC_CELLS * channel

    val pixelCount: Int get() = (0 until 256).sumOf { data[it] }

    fun histogram(channel: Int): IntArray = data.copyOfRange(channel * 256, channel * 256 + 256)

    companion object {
        const val HIST_SIZE = 1024
        fun size(columns: Int) = HIST_SIZE + columns * 256 * 7 + VEC_CELLS * 4

        fun averageColour(sum: Int, count: Int): Float = ((sum.toLong() and 0xFFFFFFFFL).toFloat() / count) * 4f + 1.5f
    }
}

/** CPU reference of the compute shader. [pixels] are ARGB ints, row-major. */
fun binOnCpu(pixels: IntArray, width: Int, preset: LumaPreset): ScopeBins {
    val columns = minOf(width, MAX_COLUMNS)
    val bins = ScopeBins(columns, IntArray(ScopeBins.size(columns)))
    val d = bins.data
    for (i in pixels.indices) {
        val p = pixels[i]
        val r = p shr 16 and 255
        val g = p shr 8 and 255
        val b = p and 255
        val y = (preset.r * r + preset.g * g + preset.b * b) / 10000
        val cell = (i % width) * columns / width * 256 + y
        d[r]++
        d[256 + g]++
        d[512 + b]++
        d[768 + y]++
        d[bins.waveOffset + cell]++
        d[bins.paradeOffset(0) + cell - y + r]++
        d[bins.paradeOffset(1) + cell - y + g]++
        d[bins.paradeOffset(2) + cell - y + b]++
        val cb = (-0.168736f * r - 0.331264f * g + 0.5f * b) / 128f
        val cr = (0.5f * r - 0.418688f * g - 0.081312f * b) / 128f
        val gx = ((cr + 1f) * 0.5f * (VEC_SIZE - 1)).toInt().coerceIn(0, VEC_SIZE - 1)
        val gy = ((cb + 1f) * 0.5f * (VEC_SIZE - 1)).toInt().coerceIn(0, VEC_SIZE - 1)
        val v = gy * VEC_SIZE + gx
        d[bins.vecOffset + v]++
        d[bins.waveColourOffset(0) + cell] += r shr 2
        d[bins.waveColourOffset(1) + cell] += g shr 2
        d[bins.waveColourOffset(2) + cell] += b shr 2
        d[bins.vecColourOffset(0) + v] += r shr 2
        d[bins.vecColourOffset(1) + v] += g shr 2
        d[bins.vecColourOffset(2) + v] += b shr 2
    }
    return bins
}

/** The GPU only counts per column; the four global histograms are their sums. */
fun fillHistograms(bins: ScopeBins) {
    val d = bins.data
    val sources = intArrayOf(bins.paradeOffset(0), bins.paradeOffset(1), bins.paradeOffset(2), bins.waveOffset)
    sources.forEachIndexed { channel, offset ->
        val base = channel * 256
        d.fill(0, base, base + 256)
        for (cell in 0 until bins.columns * 256) d[base + (cell and 255)] += d[offset + cell]
    }
}

const val PEAK_FALL_MS = 1500L

/** A held peak easing from [from] down to the current level [to]. */
fun peakLevel(from: Float, to: Float, elapsedMs: Long): Float {
    if (from <= to || elapsedMs >= PEAK_FALL_MS) return to
    val left = 1f - elapsedMs.toFloat() / PEAK_FALL_MS
    return to + (from - to) * left * left
}

/** What a set of density bitmaps was built from. */
data class FrameKey(val bins: ScopeBins, val waveMode: WaveMode, val colourTrace: Boolean)

/** Which bitmaps must be rebuilt to get from [old] to [new]. */
data class FrameChanges(val waveform: Boolean, val vectorscope: Boolean, val others: Boolean)

fun frameChanges(old: FrameKey?, new: FrameKey): FrameChanges {
    val all = old == null || old.bins !== new.bins
    return FrameChanges(
        waveform = all || old?.waveMode != new.waveMode,
        vectorscope = all || old?.colourTrace != new.colourTrace,
        others = all,
    )
}

data class ChannelStats(val min: Int, val max: Int, val mean: Float, val median: Int)

fun statsOf(histogram: IntArray): ChannelStats {
    var total = 0L
    var sum = 0L
    var min = -1
    var max = 0
    histogram.forEachIndexed { value, count ->
        if (count > 0) {
            if (min < 0) min = value
            max = value
            total += count
            sum += value.toLong() * count
        }
    }
    if (total == 0L) return ChannelStats(0, 0, 0f, 0)
    return ChannelStats(min, max, sum.toFloat() / total, percentile(histogram, 0.5f))
}

/** First value at which the running count reaches [fraction] of the total. */
fun percentile(histogram: IntArray, fraction: Float): Int {
    val target = histogram.sumOf { it.toLong() } * fraction.toDouble()
    var running = 0L
    for (i in histogram.indices) {
        running += histogram[i]
        if (running >= target) return i
    }
    return histogram.lastIndex
}

/** Broadcast-style false colour, returned as opaque ARGB. */
fun falseColour(luma: Int): Int {
    val t = luma / 255f
    fun rgb(r: Float, g: Float, b: Float) =
        (0xFF shl 24) or (r.roundToInt() shl 16) or (g.roundToInt() shl 8) or b.roundToInt()
    return when {
        t < 0.15f -> (t / 0.15f).let { rgb(0f, it * 100, 60 + it * 195) }
        t < 0.30f -> ((t - 0.15f) / 0.15f).let { rgb(0f, 100 + it * 155, 255 - it * 200) }
        t < 0.50f -> ((t - 0.30f) / 0.20f).let { rgb(it * 255, 255f, 55 - it * 55) }
        t < 0.70f -> ((t - 0.50f) / 0.20f).let { rgb(255f, 255 - it * 165, 0f) }
        t < 0.90f -> ((t - 0.70f) / 0.20f).let { rgb(255f, it * 90, it * 80) }
        else -> ((t - 0.90f) / 0.10f).coerceAtMost(1f).let { rgb(255f, 90 + it * 165, 80 + it * 175) }
    }
}

/** Difference heat map: [t] 0 is green, 1 is red. */
fun heatColour(t: Float): Int {
    val k = t.coerceIn(0f, 1f)
    val h = 2f * (1 - k)
    val lightness = 0.35f + 0.45f * k
    val c = 1 - abs(2 * lightness - 1)
    val x = c * (1 - abs(h % 2 - 1))
    val m = lightness - c / 2
    val r = if (h < 1) c else x
    val g = if (h < 1) x else c
    fun byte(v: Float) = ((v + m) * 255).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(0f)
}

/** Position on the displayed vectorscope, in units of its radius (x right, y down). Red is top-left. */
fun vectorPosition(cb: Float, cr: Float, gain: Float): Pair<Float, Float> = -cr * gain to cb * gain

fun cbCr(r: Float, g: Float, b: Float): Pair<Float, Float> =
    (-0.168736f * r - 0.331264f * g + 0.5f * b) / 128f to (0.5f * r - 0.418688f * g - 0.081312f * b) / 128f

/** Linear-light matrices into Display P3. */
val REC709_TO_P3 = floatArrayOf(
    0.822462f, 0.177538f, 0f,
    0.033194f, 0.966806f, 0f,
    0.017083f, 0.072397f, 0.910520f,
)
val REC2020_TO_P3 = floatArrayOf(
    1.343578f, -0.282179f, -0.061399f,
    -0.065297f, 1.075788f, -0.010490f,
    0.002822f, -0.019598f, 1.016777f,
)

/**
 * Cb/Cr of another gamut's primaries and secondaries (order R, Y, G, C, B, M) as P3 encoded values.
 * Colours outside P3 keep their sign through the transfer curve, so they plot further out.
 */
fun outlineInP3(toP3: FloatArray): List<Pair<Float, Float>> {
    fun encode(v: Float): Float {
        val a = abs(v)
        val e = if (a <= 0.0031308f) a * 12.92f else 1.055f * a.pow(1 / 2.4f) - 0.055f
        return (if (v < 0) -e else e) * 255f
    }
    val corners = listOf(
        intArrayOf(1, 0, 0), intArrayOf(1, 1, 0), intArrayOf(0, 1, 0),
        intArrayOf(0, 1, 1), intArrayOf(0, 0, 1), intArrayOf(1, 0, 1),
    )
    return corners.map { c ->
        val rgb = FloatArray(3) { row -> encode((0 until 3).sumOf { (toP3[row * 3 + it] * c[it]).toDouble() }.toFloat()) }
        cbCr(rgb[0], rgb[1], rgb[2])
    }
}

/** Preview-only rotation (quarter turns, clockwise) and flips. */
data class Orientation(val quarter: Int = 0, val flipH: Boolean = false, val flipV: Boolean = false) {
    val swapped get() = quarter % 2 == 1

    /** Normalised image coordinates to normalised display coordinates. */
    fun toDisplay(u: Float, v: Float): Pair<Float, Float> {
        val x = if (flipH) 1 - u else u
        val y = if (flipV) 1 - v else v
        return when (quarter % 4) {
            1 -> 1 - y to x
            2 -> 1 - x to 1 - y
            3 -> y to 1 - x
            else -> x to y
        }
    }

    fun toImage(u: Float, v: Float): Pair<Float, Float> {
        val (x, y) = when (quarter % 4) {
            1 -> v to 1 - u
            2 -> 1 - u to 1 - v
            3 -> 1 - v to u
            else -> u to v
        }
        return (if (flipH) 1 - x else x) to (if (flipV) 1 - y else y)
    }
}

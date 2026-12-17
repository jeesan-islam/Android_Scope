package com.scopeviewer

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** The selected pixel as it is placed on the scopes. */
data class Marker(
    val column: Float, // 0..1 across the image
    val r: Int,
    val g: Int,
    val b: Int,
    val luma: Float,
    val full: Boolean, // qualifier: mark every scope
)

/** Everything a scope needs to draw itself, on screen or into a PNG. */
data class Scene(
    val settings: Settings,
    val bins: ScopeBins,
    val frames: Frames,
    val binsB: ScopeBins? = null,
    val framesB: Frames? = null,
    val diff: Frames? = null,
    val compareMode: CompareMode = CompareMode.OVERLAY,
    val bAlpha: Float = 0.4f,
    val diffThreshold: Int = 0,
    val ghost: Array<IntArray>? = null,
    val peaks: FloatArray? = null, // 4 x 256 raw counts
    val marker: Marker? = null,
)

/** Reused paints and paths for one scope view (or one export); not shared between threads. */
class ScopeCache {
    private val paints = ArrayList<Paint>()
    private var used = 0
    private var averageSource: Array<FloatArray>? = null
    private var averageWidth = 0f
    private var averageHeight = 0f
    private var averagePaths: List<Path> = emptyList()

    fun begin() {
        used = 0
    }

    private fun paint(): Paint {
        if (used == paints.size) paints.add(Paint())
        return paints[used++].apply {
            reset()
            flags = Paint.ANTI_ALIAS_FLAG
        }
    }

    fun stroke(colour: Int, width: Float) = paint().apply {
        color = colour
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    fun fill(colour: Int) = paint().apply { color = colour }

    fun bitmapPaint() = paint().apply { flags = Paint.FILTER_BITMAP_FLAG }

    fun layer(opacity: Float, mode: BlendMode) = paint().apply {
        alpha = (opacity * 255).toInt()
        blendMode = mode
    }

    fun text(colour: Int, size: Float, align: Paint.Align = Paint.Align.CENTER) = paint().apply {
        color = colour
        textSize = size
        textAlign = align
        isFakeBoldText = true
    }

    fun dashed(colour: Int, width: Float, on: Float, off: Float) =
        stroke(colour, width).apply { pathEffect = DashPathEffect(floatArrayOf(on, off), 0f) }

    fun averages(columns: Array<FloatArray>, w: Float, h: Float): List<Path> {
        if (averageSource !== columns || averageWidth != w || averageHeight != h) {
            averageSource = columns
            averageWidth = w
            averageHeight = h
            averagePaths = columns.map { average ->
                Path().apply {
                    average.forEachIndexed { i, value ->
                        val x = (i + 0.5f) / average.size * w
                        val y = h - value / 255f * h
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
            }
        }
        return averagePaths
    }
}
private fun argb(a: Int, r: Int, g: Int, b: Int) = android.graphics.Color.argb(a, r, g, b)

private val CHANNEL = intArrayOf(0xFFFF7878.toInt(), 0xFF96FFB4.toInt(), 0xFF96B9FF.toInt(), 0xFFFFEB96.toInt())


/**
 * Runs [draw] with its output dimmed (gain < 1) or boosted (gain > 1), as the PC version does:
 * boosting adds further copies of the same drawing on top. At 1 it draws straight onto the canvas.
 */
private inline fun ScopeCache.withGain(canvas: Canvas, gain: Float, draw: () -> Unit) {
    if (gain == 1f) {
        draw()
        return
    }
    if (gain < 1f) {
        canvas.saveLayer(null, layer(gain, BlendMode.SRC_OVER))
        draw()
        canvas.restore()
        return
    }
    draw()
    var rest = gain - 1f
    while (rest > 0f) {
        canvas.saveLayer(null, layer(min(1f, rest), BlendMode.PLUS))
        draw()
        canvas.restore()
        rest -= 1f
    }
}

/** Draws one complete scope, as used for PNG export. [unit] is one dp in pixels. */
fun drawScope(canvas: Canvas, w: Float, h: Float, unit: Float, kind: ScopeKind, scene: Scene, zoom: Zoom) {
    val cache = ScopeCache()
    cache.drawTraces(canvas, w, h, unit, kind, scene, zoom)
    cache.drawOverlay(canvas, w, h, unit, kind, scene, zoom)
}

/** The part that only changes with the data, options, zoom or size. */
fun ScopeCache.drawTraces(canvas: Canvas, w: Float, h: Float, unit: Float, kind: ScopeKind, scene: Scene, zoom: Zoom) {
    begin()
    canvas.drawColor(scene.settings.theme.colour)
    canvas.save()
    canvas.clipRect(0f, 0f, w, h)
    if (kind == ScopeKind.HISTOGRAM) {
        drawHistogram(canvas, w, h, unit, scene)
    } else {
        zoomed(canvas, w, h, zoom) {
            val line = unit / zoom.scale
            if (kind == ScopeKind.VECTORSCOPE) {
                drawVectorscope(canvas, w, h, unit, line, scene)
            } else {
                drawColumns(canvas, w, h, unit, line, kind, scene)
            }
        }
    }
    drawBadge(canvas, w, unit, scene)
    canvas.restore()
}

/** The selected pixel and the peak dots, which change much more often than the traces. */
fun ScopeCache.drawOverlay(canvas: Canvas, w: Float, h: Float, unit: Float, kind: ScopeKind, scene: Scene, zoom: Zoom) {
    begin()
    canvas.save()
    canvas.clipRect(0f, 0f, w, h)
    if (kind == ScopeKind.HISTOGRAM) {
        drawPeaks(canvas, w, h, unit, scene)
        drawHistogramMarker(canvas, w, h, unit, scene)
    } else {
        val marker = scene.marker
        if (marker != null) {
            zoomed(canvas, w, h, zoom) {
                val line = unit / zoom.scale
                if (kind == ScopeKind.VECTORSCOPE) {
                    drawVectorMarker(canvas, w, h, line, scene.settings, marker)
                } else {
                    drawColumnMarker(canvas, w, h, line, kind, marker)
                }
            }
        }
    }
    canvas.restore()
}

private inline fun zoomed(canvas: Canvas, w: Float, h: Float, zoom: Zoom, draw: () -> Unit) {
    canvas.save()
    canvas.translate(w / 2 + zoom.x, h / 2 + zoom.y)
    canvas.scale(zoom.scale, zoom.scale)
    canvas.translate(-w / 2, -h / 2)
    draw()
    canvas.restore()
}

private fun ScopeCache.drawBadge(canvas: Canvas, w: Float, unit: Float, scene: Scene) {
    if (scene.binsB == null) return
    val label = when (scene.compareMode) {
        CompareMode.OVERLAY -> "A+B"
        CompareMode.DIFF -> "|A−B|"
        CompareMode.DIFF_OVERLAY -> "A+DIFF"
    }
    canvas.drawText(label, w - 4 * unit, 12 * unit, text(0xFF78FFFF.toInt(), 10 * unit, Paint.Align.RIGHT))
}
private fun frameFor(frames: Frames, kind: ScopeKind): Bitmap = when (kind) {
    ScopeKind.WAVEFORM -> frames.waveform
    ScopeKind.PARADE -> frames.parade
    ScopeKind.RGB_WAVEFORM -> frames.rgbWaveform
    else -> frames.vectorscope
}

/** Draws A, B or the difference according to the compare mode. */
private fun ScopeCache.drawTrace(canvas: Canvas, rect: RectF, kind: ScopeKind, scene: Scene) {
    val paint = bitmapPaint()
    val diff = scene.diff
    if (diff != null && scene.compareMode == CompareMode.DIFF) {
        canvas.drawBitmap(frameFor(diff, kind), null, rect, paint)
        return
    }
    canvas.drawBitmap(frameFor(scene.frames, kind), null, rect, paint)
    if (diff != null && scene.compareMode == CompareMode.DIFF_OVERLAY) {
        paint.alpha = 128
        canvas.drawBitmap(frameFor(diff, kind), null, rect, paint)
    } else if (scene.framesB != null && scene.compareMode == CompareMode.OVERLAY) {
        paint.alpha = (scene.bAlpha * 255).toInt()
        canvas.drawBitmap(frameFor(scene.framesB, kind), null, rect, paint)
    }
}

private fun ScopeCache.drawColumns(canvas: Canvas, w: Float, h: Float, unit: Float, line: Float, kind: ScopeKind, scene: Scene) {
    val settings = scene.settings
    withGain(canvas, settings.traceBrightness) { drawTrace(canvas, RectF(0f, 0f, w, h), kind, scene) }
    withGain(canvas, settings.gridBrightness) { drawColumnGrid(canvas, w, h, unit, line, kind, scene) }
    if (kind == ScopeKind.WAVEFORM && settings.rgbAverage) withGain(canvas, settings.traceBrightness) {
        averages(scene.frames.columnAverage, w, h).forEachIndexed { channel, path ->
            canvas.drawPath(path, stroke(CHANNEL[channel] and 0x00FFFFFF or (0x99 shl 24), 2 * line))
        }
    }
}

private fun ScopeCache.drawColumnGrid(canvas: Canvas, w: Float, h: Float, unit: Float, line: Float, kind: ScopeKind, scene: Scene) {
    val grid = stroke(argb(46, 120, 140, 170), line)
    for (i in 1..3) canvas.drawLine(0f, h * i / 4, w, h * i / 4, grid)
    fun level(v: Float) = h - v / 255f * h

    if (kind == ScopeKind.PARADE) {
        val divider = stroke(argb(115, 120, 140, 170), line * 1.2f)
        for (i in 1..2) canvas.drawLine(w * i / 3, 0f, w * i / 3, h, divider)
        listOf("R", "G", "B").forEachIndexed { i, label ->
            canvas.drawText(label, w * (2 * i + 1) / 6, 16 * unit, text(CHANNEL[i], 13 * unit))
        }
    }
    if (kind == ScopeKind.WAVEFORM && scene.settings.ire) {
        // SMPTE mapping: 100 IRE = luma 235.
        val colour = argb(140, 240, 200, 80)
        val paint = dashed(colour, line, 4 * line, 3 * line)
        for (ire in intArrayOf(0, 10, 20, 40, 60, 80, 100)) {
            val y = level(ire / 100f * 235f)
            canvas.drawLine(0f, y, w, y, paint)
            canvas.drawText("$ire IRE", w - 26 * unit, (y - 2 * unit).coerceAtLeast(10 * unit), text(colour, 9 * unit))
        }
    }
}

private fun ScopeCache.drawColumnMarker(canvas: Canvas, w: Float, h: Float, line: Float, kind: ScopeKind, marker: Marker) {
    fun level(v: Float) = h - v / 255f * h
    val accent = 0xFF78FFC8.toInt()
    fun cross(x: Float, y: Float, colour: Int) {
        val r = 6 * line
        val paint = stroke(colour, 1.5f * line)
        canvas.drawLine(x - r, y, x + r, y, paint)
        canvas.drawLine(x, y - r, x, y + r, paint)
        canvas.drawCircle(x, y, r * 0.6f, paint)
    }
    val x = marker.column * w
    val guide = dashed(if (marker.full) argb(150, 120, 255, 200) else argb(200, 240, 200, 80), line, 4 * line, 4 * line)
    when (kind) {
        ScopeKind.WAVEFORM -> {
            canvas.drawLine(x, 0f, x, h, guide)
            if (marker.full) {
                canvas.drawLine(0f, level(marker.luma), w, level(marker.luma), guide)
                cross(x, level(marker.luma), accent)
                canvas.drawText("Y${marker.luma.toInt()}", x + 9 * line, level(marker.luma) - 8 * line, text(accent, 10 * line, Paint.Align.LEFT))
            }
        }
        ScopeKind.RGB_WAVEFORM -> {
            canvas.drawLine(x, 0f, x, h, guide)
            if (marker.full) intArrayOf(marker.r, marker.g, marker.b).forEachIndexed { i, v -> cross(x, level(v.toFloat()), CHANNEL[i]) }
        }
        ScopeKind.PARADE -> intArrayOf(marker.r, marker.g, marker.b).forEachIndexed { i, v ->
            val sx = (i + marker.column) * w / 3
            val y = level(v.toFloat())
            if (marker.full) canvas.drawLine(i * w / 3, y, (i + 1) * w / 3, y, guide)
            cross(sx, y, CHANNEL[i])
        }
        else -> Unit
    }
}
private class Target(val cr: Float, val cb: Float, val label: String, val colour: Int)

private val TARGETS = listOf(
    Target(0.996f, -0.336f, "R", 0xFFFF5D5D.toInt()),
    Target(-0.834f, -0.660f, "G", 0xFF5DFF95.toInt()),
    Target(-0.162f, 0.996f, "B", 0xFF6AA0FF.toInt()),
    Target(-0.996f, 0.335f, "C", 0xFF5DFFFF.toInt()),
    Target(0.834f, 0.660f, "M", 0xFFFF5DFF.toInt()),
    Target(0.162f, -0.996f, "Y", 0xFFFFFF5D.toInt()),
)

private const val SKIN_X = 0.610f
private const val SKIN_Y = 0.792f

private val OUTLINE_ORDER = intArrayOf(0, 5, 1, 3, 2, 4).map { TARGETS[it].cb to TARGETS[it].cr }
private val WIDE_OUTLINE = OUTLINE_ORDER.map { it.first * 1.37f to it.second * 1.37f }
private val P3_709 by lazy { outlineInP3(REC709_TO_P3) }
private val P3_2020 by lazy { outlineInP3(REC2020_TO_P3) }

/** Same orientation as the web version: the plot is rotated 180 degrees, so red sits top-left. */
private fun ScopeCache.drawVectorscope(canvas: Canvas, w: Float, h: Float, unit: Float, line: Float, scene: Scene) {
    val cx = w / 2
    val cy = h / 2
    val r = min(w, h) / 2 * 0.92f
    val gain = if (scene.settings.vecGain) 2f else 1f
    canvas.save()
    canvas.rotate(180f, cx, cy)
    val reach = r * gain
    withGain(canvas, scene.settings.traceBrightness) {
        drawTrace(canvas, RectF(cx - reach, cy - reach, cx + reach, cy + reach), ScopeKind.VECTORSCOPE, scene)
    }
    withGain(canvas, scene.settings.gridBrightness) { drawVectorGrid(canvas, w, h, unit, line, scene) }
    canvas.restore()

    // Labels are drawn unrotated so they stay upright.
    withGain(canvas, scene.settings.gridBrightness) {
        for (t in TARGETS) {
            canvas.drawText(t.label, cx - t.cr * r * 0.86f, cy + t.cb * r * 0.86f + 4 * line, text(t.colour, 11 * line))
        }
        if (scene.settings.gamut) {
            canvas.drawText("Rec.709 / Rec.2020", cx, h - 4 * unit, text(0xFF00FFFF.toInt(), 9 * line))
        }
        if (gain != 1f) canvas.drawText("2×", 14 * unit, h - 6 * unit, text(0xFFF0C850.toInt(), 12 * unit))
    }
}

/** The fixed part of the vectorscope, drawn on the already rotated canvas. */
private fun ScopeCache.drawVectorGrid(canvas: Canvas, w: Float, h: Float, unit: Float, line: Float, scene: Scene) {
    val cx = w / 2
    val cy = h / 2
    val r = min(w, h) / 2 * 0.92f
    val gain = if (scene.settings.vecGain) 2f else 1f
    val ring = stroke(argb(72, 180, 170, 120), line)
    for (i in 1..4) canvas.drawCircle(cx, cy, r * i / 4, ring)
    canvas.drawLine(cx - r, cy, cx + r, cy, ring)
    canvas.drawLine(cx, cy - r, cx, cy + r, ring)
    canvas.drawCircle(cx, cy, r * 0.75f, stroke(argb(115, 240, 200, 80), line * 1.4f))
    for (deg in 0 until 360 step 15) {
        val major = deg % 30 == 0
        canvas.save()
        canvas.rotate(deg.toFloat(), cx, cy)
        canvas.drawLine(
            cx + r * 0.97f, cy, cx + r * (if (major) 0.92f else 0.942f), cy,
            stroke(argb(if (major) 100 else 56, 240, 200, 80), line),
        )
        canvas.restore()
    }

    val skin = dashed(argb(166, 240, 200, 80), line * 1.5f, 4 * line, 3 * line)
    for (sign in intArrayOf(1, -1)) {
        canvas.drawLine(
            cx + sign * SKIN_X * r * 0.08f, cy + sign * SKIN_Y * r * 0.08f,
            cx + sign * SKIN_X * r * 0.95f, cy + sign * SKIN_Y * r * 0.95f, skin,
        )
    }
    val box = 7 * line
    // At 2x the colour targets would fall off the plot, so only their directions remain.
    if (gain == 1f) for (t in TARGETS) {
        val x = cx + t.cr * r
        val y = cy - t.cb * r
        canvas.drawRect(x - box, y - box, x + box, y + box, stroke(t.colour, line * 1.6f))
    }
    if (scene.settings.gamut) {
        fun hexagon(points: List<Pair<Float, Float>>, paint: Paint) {
            val path = Path()
            points.forEachIndexed { i, (cb, cr) ->
                val x = cx + cr * r * gain
                val y = cy - cb * r * gain
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, paint)
        }
        val p3 = scene.settings.colourSpace == ColourSpaceMode.DISPLAY_P3
        hexagon(if (p3) P3_709 else OUTLINE_ORDER, stroke(argb(178, 0, 255, 255), 1.6f * line))
        hexagon(
            if (p3) P3_2020 else WIDE_OUTLINE,
            dashed(argb(140, 255, 255, 255), 1.3f * line, 5 * line, 3 * line),
        )
    }
}

private fun ScopeCache.drawVectorMarker(canvas: Canvas, w: Float, h: Float, line: Float, settings: Settings, marker: Marker) {
    val cx = w / 2
    val cy = h / 2
    val r = min(w, h) / 2 * 0.92f
    val (cb, cr) = cbCr(marker.r.toFloat(), marker.g.toFloat(), marker.b.toFloat())
    val (dx, dy) = vectorPosition(cb, cr, if (settings.vecGain) 2f else 1f)
    val x = cx + dx * r
    val y = cy + dy * r
    val accent = if (marker.full) 0xFF78FFC8.toInt() else 0xFFF0C850.toInt()
    canvas.drawLine(cx, cy, x, y, dashed(accent, line, 3 * line, 3 * line))
    canvas.drawCircle(x, y, 8 * line, stroke(accent, 1.6f * line))
    canvas.drawCircle(x, y, 2 * line, fill(accent))
    if (marker.full) {
        val hex = "#%02X%02X%02X".format(marker.r, marker.g, marker.b)
        canvas.drawText(hex, x + 11 * line, y - 8 * line, text(accent, 10 * line, Paint.Align.LEFT))
    }
}

private val EDGES = intArrayOf(0xF2FF7878.toInt(), 0xF28CFFB4.toInt(), 0xF28CB4FF.toInt(), 0xD9FFFFFF.toInt())

private fun level(v: Float, log: Boolean) = if (log) ln(v + 1f) else v

/** The count at the top of the overlaid histogram; shared by the curves and the peak dots. */
private fun histogramTop(scene: Scene): Float {
    val channels = if (scene.settings.luma) 4 else 3
    var max = 1
    for (i in 0 until channels * 256) if (scene.bins.data[i] > max) max = scene.bins.data[i]
    val b = scene.binsB
    if (b != null && scene.compareMode == CompareMode.OVERLAY) {
        for (i in 0 until 768) if (b.data[i] > max) max = b.data[i]
    }
    return level(max.toFloat(), scene.settings.log)
}

private fun ScopeCache.drawPeaks(canvas: Canvas, w: Float, h: Float, unit: Float, scene: Scene) {
    val s = scene.settings
    if (!s.peak || s.histParade || (scene.binsB != null && scene.compareMode == CompareMode.DIFF)) return
    val top = histogramTop(scene)
    withGain(canvas, s.traceBrightness) {
      for (c in 0 until if (s.luma) 4 else 3) {
        val paint = fill(EDGES[c])
        for (i in 0 until 256) {
            val value = scene.peaks?.get(c * 256 + i) ?: scene.bins.data[c * 256 + i].toFloat()
            if (value <= 0f) continue
            val x = i / 255f * w
            val y = h - min(1f, level(value, s.log) / top) * (h - 6 * unit)
            canvas.drawRect(x - unit, y - unit, x + unit, y + unit, paint)
        }
      }
    }
}

private fun ScopeCache.drawHistogramMarker(canvas: Canvas, w: Float, h: Float, unit: Float, scene: Scene) {
    val m = scene.marker ?: return
    if (!m.full) return
    val values = mutableListOf(m.r.toFloat(), m.g.toFloat(), m.b.toFloat())
    if (scene.settings.luma) values += m.luma
    values.forEachIndexed { i, v ->
        val x = v / 255f * w
        canvas.drawLine(x, 0f, x, h, stroke(CHANNEL[i], 1.5f * unit))
    }
}
private fun ScopeCache.drawHistogram(canvas: Canvas, w: Float, h: Float, unit: Float, scene: Scene) {
    val s = scene.settings
    val data = scene.bins.data
    val b = scene.binsB
    withGain(canvas, s.gridBrightness) {
        val grid = stroke(argb(36, 120, 140, 170), unit)
        for (i in 1..3) canvas.drawLine(0f, h * i / 4, w, h * i / 4, grid)
        for (i in 1..7) canvas.drawLine(w * i / 8, 0f, w * i / 8, h, grid)
    }
    fun level(v: Float) = if (s.log) ln(v + 1f) else v
    fun x(i: Int) = i / 255f * w

    fun curve(values: (Int) -> Float, top: Float, paint: Paint, close: Boolean, left: Float = 0f, width: Float = w) {
        val path = Path()
        for (i in 0 until 256) {
            val px = left + i / 255f * width
            val py = h - level(values(i)) / top * (h - 6 * unit)
            if (i == 0) {
                if (close) {
                    path.moveTo(px, h)
                    path.lineTo(px, py)
                } else {
                    path.moveTo(px, py)
                }
            } else {
                path.lineTo(px, py)
            }
        }
        if (close) {
            path.lineTo(left + width, h)
            path.close()
        }
        canvas.drawPath(path, paint)
    }

    val diffMode = b != null && scene.compareMode != CompareMode.OVERLAY
    withGain(canvas, s.traceBrightness) {
    if (!(diffMode && scene.compareMode == CompareMode.DIFF)) {
        val channels = if (s.luma) 4 else 3
        val top = histogramTop(scene)
        val fills = intArrayOf(argb(140, 255, 93, 93), argb(128, 93, 255, 149), argb(140, 106, 160, 255), argb(46, 255, 255, 255))
        val edges = EDGES

        if (s.histParade) {
            val gap = 6 * unit
            val section = (w - gap * 2) / 3
            for (c in 0 until 3) {
                val left = c * (section + gap)
                curve({ data[c * 256 + it].toFloat() }, top, fill(fills[c]), true, left, section)
                curve({ data[c * 256 + it].toFloat() }, top, stroke(edges[c], 1.2f * unit), false, left, section)
            }
        } else {
            scene.ghost?.let { ghost ->
                for (c in 0 until channels) {
                    curve({ ghost[c][it].toFloat() }, top, dashed(edges[c] and 0x00FFFFFF or (0x66 shl 24), unit, 3 * unit, 3 * unit), false)
                }
                canvas.drawText("SNAPSHOT", w - 44 * unit, 24 * unit, text(0xB3F0B429.toInt(), 9 * unit))
            }
            for (c in 0 until channels) {
                val paint = fill(fills[c]).apply { blendMode = BlendMode.PLUS }
                curve({ data[c * 256 + it].toFloat() }, top, paint, true)
                curve({ data[c * 256 + it].toFloat() }, top, stroke(edges[c], 1.2f * unit), false)
            }
            if (b != null && !diffMode) {
                for (c in 0 until 3) {
                    val colour = edges[c] and 0x00FFFFFF or ((scene.bAlpha * 255).toInt() shl 24)
                    curve({ b.data[c * 256 + it].toFloat() }, top, dashed(colour, 1.6f * unit, 4 * unit, 3 * unit), false)
                }
            }
        }
    }

    }

    if (s.histParade && !(diffMode && scene.compareMode == CompareMode.DIFF)) withGain(canvas, s.gridBrightness) {
        val section = (w - 12 * unit) / 3
        for (c in 0 until 3) {
            val left = c * (section + 6 * unit)
            canvas.drawText("RGB"[c].toString(), left + section / 2, 14 * unit, text(EDGES[c], 11 * unit))
        }
    }

    if (diffMode && b != null) withGain(canvas, s.traceBrightness) {
        val diff = FloatArray(768) { abs(data[it] - b.data[it]).toFloat() }
        var max = 1f
        for (v in diff) if (v > max) max = v
        val top = level(max)
        val bar = w / 256
        for (i in diff.indices) {
            val v = diff[i]
            if (v <= scene.diffThreshold) continue
            val paint = fill(heatColour(v / max)).apply {
                blendMode = BlendMode.PLUS
                alpha = if (scene.compareMode == CompareMode.DIFF) 150 else 75
            }
            val left = (i % 256) * bar
            canvas.drawRect(left, h - level(v) / top * (h - 6 * unit), left + bar + 1, h, paint)
        }
    }

    if (s.cdf) withGain(canvas, s.traceBrightness) {
        for (c in 0 until 4) {
            val running = LongArray(256)
            var sum = 0L
            for (i in 0 until 256) {
                sum += data[c * 256 + i]
                running[i] = sum
            }
            val total = sum.coerceAtLeast(1).toFloat()
            val colour = intArrayOf(0xE6FF7878.toInt(), 0xE68CFFB4.toInt(), 0xE68CB4FF.toInt(), 0xBFFFFFFF.toInt())[c]
            val path = Path()
            for (i in 0 until 256) {
                val y = h - running[i] / total * (h - 6 * unit)
                if (i == 0) path.moveTo(x(i), y) else path.lineTo(x(i), y)
            }
            canvas.drawPath(path, stroke(colour, 1.2f * unit))
            path.lineTo(w, h)
            path.lineTo(0f, h)
            path.close()
            canvas.drawPath(path, fill(colour and 0x00FFFFFF or (0x33 shl 24)))
        }
        canvas.drawText("CDF", 4 * unit, 48 * unit, text(0xB3FFFFFF.toInt(), 9 * unit, Paint.Align.LEFT))
    }

    if (s.zones) withGain(canvas, s.gridBrightness) {
        intArrayOf(0, 26, 51, 77, 102, 128, 153, 179, 204, 230, 255).forEachIndexed { zone, value ->
            val colour = when (zone) {
                5 -> 0xCCF0B429.toInt()
                0, 10 -> 0x99FF5050.toInt()
                else -> 0x66B4C8E6
            }
            val paint = if (zone == 5) stroke(colour, 1.4f * unit) else dashed(colour, unit, 3 * unit, 3 * unit)
            canvas.drawLine(x(value), 0f, x(value), h, paint)
            val at = x(value).coerceIn(5 * unit, w - 5 * unit)
            canvas.drawText(zone.toString(), at, h - 3 * unit, text(colour or (0xFF shl 24), 9 * unit))
        }
    }
    if (s.percentiles) withGain(canvas, s.traceBrightness) {
        val luma = scene.bins.histogram(3)
        val colours = intArrayOf(0xD974DFFF.toInt(), 0xF2B874FF.toInt(), 0xD9FFB45A.toInt())
        floatArrayOf(0.25f, 0.5f, 0.75f).forEachIndexed { i, fraction ->
            val value = percentile(luma, fraction)
            canvas.drawLine(x(value), 0f, x(value), h, dashed(colours[i], 1.4f * unit, 4 * unit, 3 * unit))
            val at = x(value).coerceIn(20 * unit, w - 20 * unit)
            canvas.drawText("p${(fraction * 100).toInt()}=$value", at, (12 + 11 * i) * unit, text(colours[i], 9 * unit))
        }
    }

    withGain(canvas, s.gridBrightness) {
        val axis = text(0x9996A5BE.toInt(), 10 * unit, Paint.Align.LEFT)
        canvas.drawText(if (s.log) "log" else "lin", 4 * unit, 12 * unit, axis)
        if (!s.zones) {
            canvas.drawText("0", 4 * unit, h - 4 * unit, axis)
            canvas.drawText("255", w - 22 * unit, h - 4 * unit, axis)
        }
    }
}

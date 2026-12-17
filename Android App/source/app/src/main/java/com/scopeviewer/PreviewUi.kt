package com.scopeviewer

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min

/** Screen position back to normalised image-on-screen coordinates, undoing zoom and pan. */
private fun normalise(at: Offset, width: Int, height: Int, zoom: Zoom): Pair<Float, Float> {
    val x = (at.x - width / 2f - zoom.x) / zoom.scale + width / 2f
    val y = (at.y - height / 2f - zoom.y) / zoom.scale + height / 2f
    return x / width to y / height
}

/** A stored pixel value, tagged with the colour space it was read in. */
private fun onScreen(argb: Int, space: ColourSpaceMode): Color =
    if (space == ColourSpaceMode.SRGB) {
        Color(argb)
    } else {
        Color((argb shr 16 and 255) / 255f, (argb shr 8 and 255) / 255f, (argb and 255) / 255f, 1f, ColorSpaces.DisplayP3)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreviewSection(model: ScopeViewModel) {
    val image = model.shown ?: return
    val settings = model.settings
    var loupe by remember { mutableStateOf(false) }
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = model::rotate) { Text("⟳ Rotate") }
            TextButton(onClick = { model.flip(true) }) { Text("Flip H") }
            TextButton(onClick = { model.flip(false) }) { Text("Flip V") }
            Toggle("Zebra", settings.zebra) { model.update(settings.copy(zebra = !settings.zebra)) }
            Toggle("False colour", settings.previewFalseColour) {
                model.update(settings.copy(previewFalseColour = !settings.previewFalseColour))
            }
            Toggle("Qualifier", model.qualifier, model::toggleQualifier)
            Choice("Guides", settings.guide, Guide.entries, { it.label }) { model.update(settings.copy(guide = it)) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val ratio = image.width.toFloat() / image.height
            val height = min(maxWidth.value / ratio, 360f).dp
            Canvas(
                Modifier
                    .size((height.value * ratio).dp, height)
                    .clipToBounds()
                    // Outermost, so that a loupe drag is handled (and consumed) before panning.
                    .pointerInput(image) { zoomGestures({ model.previewZoom }) { model.previewZoom = it } }
                    .pointerInput(image) {
                        detectTapGestures(
                            onTap = {
                                val (u, v) = normalise(it, size.width, size.height, model.previewZoom)
                                model.select(u, v)
                            },
                            onDoubleTap = { model.previewZoom = Zoom() },
                        )
                    }
                    .pointerInput(image) {
                        fun pick(at: Offset) {
                            val (u, v) = normalise(at, size.width, size.height, model.previewZoom)
                            model.select(u, v)
                        }
                        detectDragGesturesAfterLongPress(
                            onDragStart = { loupe = true; pick(it) },
                            onDragEnd = { loupe = false },
                            onDragCancel = { loupe = false },
                            onDrag = { change, _ -> change.consume(); pick(change.position) },
                        )
                    },
            ) {
                val zoom = model.previewZoom
                withTransform({
                    translate(zoom.x, zoom.y)
                    scale(zoom.scale, zoom.scale, center)
                }) {
                    val target = IntSize(size.width.toInt(), size.height.toInt())
                    drawImage(image.asImageBitmap(), dstOffset = IntOffset.Zero, dstSize = target)
                    model.overlay?.let { drawImage(it.asImageBitmap(), dstOffset = IntOffset.Zero, dstSize = target) }
                    drawGuide(settings.guide, zoom.scale)
                    drawPoints(model, zoom.scale)
                }
                if (loupe) drawLoupe(model)
            }
        }
        PixelPanel(model)
    }
}

private fun DrawScope.drawGuide(guide: Guide, scale: Float) {
    val width = 1.dp.toPx() / scale
    val colour = Color(0xCCFFB45A)
    fun vertical(f: Float) = drawLine(colour, Offset(size.width * f, 0f), Offset(size.width * f, size.height), width)
    fun horizontal(f: Float) = drawLine(colour, Offset(0f, size.height * f), Offset(size.width, size.height * f), width)
    fun box(margin: Float) = drawRect(
        colour,
        Offset(size.width * margin, size.height * margin),
        Size(size.width * (1 - 2 * margin), size.height * (1 - 2 * margin)),
        style = Stroke(width),
    )
    when (guide) {
        Guide.NONE -> Unit
        Guide.THIRDS -> listOf(1 / 3f, 2 / 3f).forEach { vertical(it); horizontal(it) }
        Guide.GOLDEN -> listOf(0.382f, 0.618f).forEach { vertical(it); horizontal(it) }
        Guide.CENTER -> {
            vertical(0.5f)
            horizontal(0.5f)
            drawLine(colour, Offset.Zero, Offset(size.width, size.height), width)
            drawLine(colour, Offset(size.width, 0f), Offset(0f, size.height), width)
            drawCircle(colour, 6.dp.toPx() / scale, style = Stroke(width))
        }
        Guide.SAFE -> {
            box(0.05f) // title safe 90%
            box(0.10f) // action safe 80%
        }
    }
}

private fun DrawScope.drawPoints(model: ScopeViewModel, scale: Float) {
    val (width, height) = model.analysed
    if (width == 0) return
    fun position(p: Pixel): Offset {
        val (u, v) = model.orientation.toDisplay((p.x + 0.5f) / width, (p.y + 0.5f) / height)
        return Offset(u * size.width, v * size.height)
    }
    val line = 1.dp.toPx() / scale
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 11 * line
        setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK)
    }
    model.pins.forEachIndexed { i, pin ->
        val at = position(pin)
        drawCircle(Color.White, 5 * line, at, style = Stroke(1.5f * line))
        drawIntoCanvas { it.nativeCanvas.drawText("${i + 1}", at.x + 7 * line, at.y - 5 * line, label) }
    }
    model.pixel?.let {
        val at = position(it)
        if (model.qualifier) {
            drawCircle(Color(0xFF78FFC8), 10 * line, at, style = Stroke(2 * line))
        } else {
            // Probe line along the image column that the waveform marks.
            val (topU, topV) = model.orientation.toDisplay((it.x + 0.5f) / width, 0f)
            val (endU, endV) = model.orientation.toDisplay((it.x + 0.5f) / width, 1f)
            drawLine(Color(0xFFF0C850), Offset(topU * size.width, topV * size.height), Offset(endU * size.width, endV * size.height), line)
            drawCircle(Color(0xFFF0C850), 4 * line, at, style = Stroke(1.5f * line))
        }
    }
}

private fun DrawScope.drawLoupe(model: ScopeViewModel) {
    val pixel = model.pixel ?: return
    val radius = 6
    val cells = radius * 2 + 1
    val cell = 9.dp.toPx()
    val side = cell * cells
    // Keep the loupe away from the finger.
    val (u, _) = model.orientation.toDisplay((pixel.x + 0.5f) / model.analysed.first, (pixel.y + 0.5f) / model.analysed.second)
    val origin = Offset(if (u < 0.5f) size.width - side else 0f, 0f)
    model.neighbourhood(pixel, radius).forEachIndexed { i, argb ->
        val at = origin + Offset((i % cells) * cell, (i / cells) * cell)
        drawRect(argb?.let { onScreen(it, model.settings.colourSpace) } ?: Color.Black, at, Size(cell + 1, cell + 1))
    }
    drawRect(Color.White, origin + Offset(radius * cell, radius * cell), Size(cell, cell), style = Stroke(2.dp.toPx()))
    drawRect(Color.White, origin, Size(side, side), style = Stroke(1.dp.toPx()))
}

@Composable
private fun PixelPanel(model: ScopeViewModel) {
    val pixel = model.pixel
    val preset = model.settings.preset
    if (pixel == null) {
        Text("Tap to read a pixel · long-press for loupe · pinch to zoom", style = MaterialTheme.typography.bodySmall)
    } else {
        Swatch(pixel, preset, model.settings.colourSpace)
        androidx.compose.foundation.layout.Row {
            TextButton(onClick = model::pin) { Text("Pin") }
            TextButton(onClick = model::clearPixel) { Text("Clear") }
        }
    }
    model.pins.forEachIndexed { i, pin ->
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}. ", style = MaterialTheme.typography.bodySmall)
            Box(Modifier.weight(1f)) { Swatch(pin, preset, model.settings.colourSpace) }
            TextButton(onClick = { model.selectPixel(pin) }) { Text("Show") }
            TextButton(onClick = { model.pins.remove(pin) }) { Text("✕") }
        }
    }
    if (model.pins.size > 1) TextButton(onClick = { model.pins.clear() }) { Text("Clear all pins") }
}

@Composable
private fun Swatch(pixel: Pixel, preset: LumaPreset, space: ColourSpaceMode) {
    val luma = preset.luma(pixel.argb)
    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(20.dp).height(20.dp)) { drawRect(onScreen(pixel.argb, space)) }
        Text(
            "  x:${pixel.x} y:${pixel.y}  R${pixel.r} G${pixel.g} B${pixel.b}  ${pixel.hex}  Y${luma.toInt()} (${"%.1f".format(luma / 235 * 100)} IRE)",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

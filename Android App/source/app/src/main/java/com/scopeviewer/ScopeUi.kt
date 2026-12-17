package com.scopeviewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun ScopeCard(model: ScopeViewModel, scene: Scene, kind: ScopeKind, modifier: Modifier = Modifier) {
    var fullscreen by remember { mutableStateOf(false) }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(kind.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { model.export(listOf(kind)) }, enabled = !model.busy) { Text("PNG") }
            if (kind == ScopeKind.HISTOGRAM) {
                TextButton(onClick = model::exportHistogramCsv, enabled = !model.busy) { Text("CSV") }
            }
            TextButton(onClick = { fullscreen = true }) { Text("⤢") }
        }
        ScopeOptions(model, kind)
        ScopeView(model, scene, kind, Modifier.fillMaxWidth().aspectRatio(kind.aspect))
    }
    if (fullscreen) {
        Dialog({ fullscreen = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(kind.title, Modifier.weight(1f))
                        TextButton(onClick = { fullscreen = false }) { Text("Close") }
                    }
                    ScopeOptions(model, kind)
                    ScopeView(model, scene, kind, Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeOptions(model: ScopeViewModel, kind: ScopeKind) {
    val s = model.settings
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when (kind) {
            ScopeKind.HISTOGRAM -> {
                Toggle("Log", s.log) { model.update(s.copy(log = !s.log)) }
                Toggle("Luma", s.luma) { model.update(s.copy(luma = !s.luma)) }
                Toggle("Peak", s.peak) { model.update(s.copy(peak = !s.peak)) }
                Toggle("Parade", s.histParade) { model.update(s.copy(histParade = !s.histParade)) }
                Toggle("Zones", s.zones) { model.update(s.copy(zones = !s.zones)) }
                Toggle("Percentiles", s.percentiles) { model.update(s.copy(percentiles = !s.percentiles)) }
                Toggle("CDF", s.cdf) { model.update(s.copy(cdf = !s.cdf)) }
                Toggle("Snapshot", model.ghost != null, model::snapshot)
            }
            ScopeKind.VECTORSCOPE -> {
                Toggle("Colour trace", s.colourTrace) { model.update(s.copy(colourTrace = !s.colourTrace)) }
                Toggle("Gamut", s.gamut) { model.update(s.copy(gamut = !s.gamut)) }
                Toggle("2× gain", s.vecGain) { model.update(s.copy(vecGain = !s.vecGain)) }
            }
            ScopeKind.WAVEFORM -> {
                Choice("Trace", s.waveMode, WaveMode.entries, { it.label }) { model.update(s.copy(waveMode = it)) }
                Toggle("IRE", s.ire) { model.update(s.copy(ire = !s.ire)) }
                Toggle("RGB average", s.rgbAverage) { model.update(s.copy(rgbAverage = !s.rgbAverage)) }
            }
            else -> Unit
        }
    }
}

@Composable
private fun ScopeView(model: ScopeViewModel, scene: Scene, kind: ScopeKind, modifier: Modifier) {
    var zoom by remember(scene.bins) { mutableStateOf(Zoom()) }
    val peaks = if (kind == ScopeKind.HISTOGRAM && scene.settings.peak) rememberPeaks(scene.bins) else null
    var area = modifier.clipToBounds()
    if (kind != ScopeKind.HISTOGRAM) {
        area = area
            .pointerInput(scene.bins) { detectTapGestures(onDoubleTap = { zoom = Zoom() }) }
            .pointerInput(scene.bins) { zoomGestures({ zoom }) { zoom = it } }
    }
    val traces = remember { ScopeCache() }
    val markers = remember { ScopeCache() }
    Box(area) {
        // Separate layers: moving the selected pixel or a falling peak does not redraw the traces.
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            drawIntoCanvas { traces.run { drawTraces(it.nativeCanvas, size.width, size.height, density, kind, scene, zoom) } }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val current = scene.copy(marker = model.marker(), peaks = peaks?.value)
            drawIntoCanvas { markers.run { drawOverlay(it.nativeCanvas, size.width, size.height, density, kind, current, zoom) } }
        }
    }
}

/** Peak levels that stay after the image or preset changes and then fall back. */
@Composable
private fun rememberPeaks(bins: ScopeBins): State<FloatArray> {
    val peaks = remember { mutableStateOf(FloatArray(1024)) }
    LaunchedEffect(bins) {
        val from = peaks.value.copyOf()
        val to = FloatArray(1024) { bins.data[it].toFloat() }
        var start = -1L
        var elapsed = 0L
        // Ends after a fixed time, whatever the screen's refresh rate. The frame clock stops in the background.
        while (true) {
            peaks.value = FloatArray(1024) { peakLevel(from[it], to[it], elapsed) }
            if (elapsed >= PEAK_FALL_MS || from.indices.all { from[it] <= to[it] }) break
            withFrameNanos {
                if (start < 0) start = it
                elapsed = (it - start) / 1_000_000
            }
        }
    }
    return peaks
}

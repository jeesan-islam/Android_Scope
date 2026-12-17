package com.scopeviewer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
private fun BrightnessSlider(label: String, value: Float, change: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label ${(value * 100).roundToInt()}%", Modifier.width(96.dp), style = MaterialTheme.typography.bodySmall)
        // Snaps to steps of 5%, so that 100% is easy to hit.
        Slider(value, { change((it * 20).roundToInt() / 20f) }, Modifier.weight(1f), valueRange = BRIGHTNESS_RANGE)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppBar(model: ScopeViewModel) {
    val s = model.settings
    var saving by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Choice("Colour", s.colourSpace, ColourSpaceMode.entries, { it.label }) { model.update(s.withColourSpace(it)) }
        Choice("Luma", s.preset, LumaPreset.entries, { it.label }) { model.update(s.copy(preset = it)) }
        Choice("Theme", s.theme, ScopeTheme.entries, { it.label }) { model.update(s.copy(theme = it)) }
        Choice("Layout", s.layout, LayoutMode.entries, { it.label }) { model.update(s.copy(layout = it)) }
        TextButton(onClick = { model.update(s.copy(lightUi = !s.lightUi)) }) { Text(if (s.lightUi) "Dark UI" else "Light UI") }
        Choice("Presets", "${model.presets.size}", model.presets.keys.toList(), { it }) { name ->
            model.presets[name]?.let(model::update)
        }
        TextButton(onClick = { saving = true }) { Text("Save preset") }
        TextButton(onClick = { model.export(ScopeKind.entries) }, enabled = model.scene != null && !model.busy) { Text("Export all") }
        TextButton(onClick = { help = true }) { Text("Help") }
    }
    BrightnessSlider("Grid", s.gridBrightness) { model.update(model.settings.copy(gridBrightness = it)) }
    BrightnessSlider("Trace", s.traceBrightness) { model.update(model.settings.copy(traceBrightness = it)) }
    if (s.gridBrightness != 1f || s.traceBrightness != 1f) {
        TextButton(onClick = { model.update(s.copy(gridBrightness = 1f, traceBrightness = 1f)) }) { Text("Reset brightness") }
    }
    if (saving) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Presets") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it.take(24) }, singleLine = true, label = { Text("Name") })
                    model.presets.keys.forEach {
                        Text("✕ Delete “$it”", Modifier.fillMaxWidth().clickable { model.deletePreset(it) }.padding(vertical = 8.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { model.savePreset(name); saving = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("Close") } },
        )
    }
    if (help) {
        AlertDialog(
            onDismissRequest = { help = false },
            title = { Text("Gestures") },
            text = {
                Text(
                    "Tap the preview: read a pixel and mark its column\n" +
                        "Long-press and drag: loupe\n" +
                        "Pinch: zoom the preview or a scope\n" +
                        "Drag when zoomed: pan\n" +
                        "Double-tap: reset zoom\n" +
                        "Qualifier: mark the selected pixel on every scope\n" +
                        "⤢: fullscreen scope",
                )
            },
            confirmButton = { TextButton(onClick = { help = false }) { Text("Close") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompareSection(model: ScopeViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        if (it != null) model.loadB(it)
    }
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(
                enabled = !model.busy,
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            ) { Text("⇄ Compare with…") }
            if (model.nameB != null) {
                Choice("Mode", model.compareMode, CompareMode.entries, { it.label }) { model.setCompare(mode = it) }
                TextButton(onClick = model::clearB) { Text("Remove B") }
            }
        }
        val name = model.nameB ?: return@Column
        Text("B: $name", style = MaterialTheme.typography.bodySmall)
        if (model.compareMode == CompareMode.OVERLAY) {
            Text("B opacity ${(model.bAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
            Slider(model.bAlpha, { model.setCompare(alpha = it) }, valueRange = 0.1f..1f)
        } else {
            var threshold by remember { mutableStateOf(model.diffThreshold.toFloat()) }
            Text("Threshold ${threshold.roundToInt()}", style = MaterialTheme.typography.bodySmall)
            Slider(
                threshold, { threshold = it },
                valueRange = 0f..50f,
                onValueChangeFinished = { model.setCompare(threshold = threshold.roundToInt()) },
            )
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(value, Modifier.weight(2f), style = MaterialTheme.typography.bodySmall)
    }
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

@Composable
fun InfoPanels(model: ScopeViewModel, scene: Scene) {
    var open by remember { mutableStateOf(setOf("Statistics")) }
    @Composable
    fun Section(title: String, content: @Composable () -> Unit) {
        Column {
            TextButton(onClick = { open = if (title in open) open - title else open + title }) {
                Text((if (title in open) "▾ " else "▸ ") + title)
            }
            if (title in open) content()
        }
    }
    Column {
        model.file?.let { file ->
            val (w, h) = model.size
            Section("Image info") {
                Field("Name", file.name)
                Field("Dimensions", "$w×$h")
                if (model.analysed != model.size) Field("Analysed at", "${model.analysed.first}×${model.analysed.second}")
                Field("File size", "${file.bytes / 1024} KB")
                Field("Megapixels", "%.2f MP".format(w.toLong() * h / 1e6))
                val divisor = gcd(w, h).coerceAtLeast(1)
                Field("Aspect", "${w / divisor}:${h / divisor}")
            }
            Section("EXIF") {
                if (file.exif.isEmpty()) Text("No EXIF data", style = MaterialTheme.typography.bodySmall)
                file.exif.forEach { Field(it.first, it.second) }
            }
        }
        Section("Statistics") {
            val all = remember(scene.bins) { List(4) { statsOf(scene.bins.histogram(it)) } }
            listOf("Red", "Green", "Blue", "Luma").forEachIndexed { channel, name ->
                val stats = all[channel]
                Field(name, "min ${stats.min}  max ${stats.max}  mean ${"%.1f".format(stats.mean)}  median ${stats.median}")
            }
            Field("Mean luma", "${"%.1f".format(all[3].mean / 235 * 100)} IRE")
        }
    }
}

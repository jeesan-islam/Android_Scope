package com.scopeviewer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    private val shared: ScopeViewModel by viewModels()

    private fun openShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(shared::open)
    }

    override fun onStart() {
        super.onStart()
        shared.setForeground(true)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) shared.setForeground(false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openShared(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Not on recreation (rotation), or the shared photo would be loaded again.
        if (savedInstanceState == null) openShared(intent)
        setContent {
            val model: ScopeViewModel = viewModel()
            val light = model.settings.lightUi
            LaunchedEffect(light) {
                // Status bar icons must contrast with the app theme, not the system theme.
                val clear = android.graphics.Color.TRANSPARENT
                val style = if (light) SystemBarStyle.light(clear, clear) else SystemBarStyle.dark(clear)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            // Wide-gamut rendering costs power, so only when it can show something sRGB cannot.
            val wide = model.settings.colourSpace == ColourSpaceMode.DISPLAY_P3 && model.wideSource &&
                resources.configuration.isScreenWideColorGamut
            LaunchedEffect(wide) {
                window.colorMode =
                    if (wide) ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT else ActivityInfo.COLOR_MODE_DEFAULT
            }
            MaterialTheme(colorScheme = if (light) lightColorScheme() else darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { App(model) }
            }
        }
    }
}

@Composable
private fun App(model: ScopeViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        if (it != null) model.load(it)
    }
    BoxWithConstraints(Modifier.safeDrawingPadding()) {
        val columns = when (model.settings.layout) {
            LayoutMode.ONE, LayoutMode.FOCUS -> 1
            LayoutMode.TWO -> 2
            LayoutMode.THREE -> 3
            LayoutMode.AUTO -> (maxWidth.value / 400).toInt().coerceIn(1, 3)
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                enabled = !model.busy,
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Open photo") }

            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            AppBar(model)
            PreviewSection(model)

            val scene = model.scene ?: return@Column
            CompareSection(model)
            if (model.settings.layout == LayoutMode.FOCUS) {
                var focus by remember { mutableStateOf(ScopeKind.WAVEFORM) }
                Choice("Scope", focus, ScopeKind.entries, { it.title }) { focus = it }
                ScopeCard(model, scene, focus)
            } else {
                ScopeKind.entries.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { ScopeCard(model, scene, it, Modifier.weight(1f)) }
                        repeat(columns - row.size) { Column(Modifier.weight(1f)) {} }
                    }
                }
            }
            InfoPanels(model, scene)
        }
    }
}

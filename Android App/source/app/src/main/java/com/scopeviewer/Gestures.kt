package com.scopeviewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged

/** Pinch to zoom; one finger pans once zoomed in, and otherwise scrolls the page. */
suspend fun PointerInputScope.zoomGestures(current: () -> Zoom, change: (Zoom) -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var travelled = Offset.Zero
        do {
            val event = awaitPointerEvent()
            val zoom = current()
            val consumed = event.changes.any { it.isConsumed }
            travelled += event.calculatePan()
            // Ignore finger jitter, so that taps and long presses still work while zoomed.
            val dragging = zoom.scale > 1f && travelled.getDistance() > viewConfiguration.touchSlop
            if (!consumed && (event.changes.count { it.pressed } > 1 || dragging)) {
                val scale = (zoom.scale * event.calculateZoom()).coerceIn(1f, 12f)
                val pan = event.calculatePan()
                val limitX = size.width * (scale - 1) / 2
                val limitY = size.height * (scale - 1) / 2
                change(Zoom(scale, (zoom.x + pan.x).coerceIn(-limitX, limitX), (zoom.y + pan.y).coerceIn(-limitY, limitY)))
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

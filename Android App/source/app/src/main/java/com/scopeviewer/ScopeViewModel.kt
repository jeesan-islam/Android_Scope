package com.scopeviewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_ANALYSIS_SIDE = 8192
private const val MAX_PREVIEW_SIDE = 1600

/** A selected pixel, in analysis-image coordinates. */
data class Pixel(val x: Int, val y: Int, val argb: Int) {
    val r get() = argb shr 16 and 255
    val g get() = argb shr 8 and 255
    val b get() = argb and 255
    val hex get() = "#%02X%02X%02X".format(r, g, b)
}

private class Decoded(val bitmap: Bitmap, val originalWidth: Int, val originalHeight: Int, val wideGamut: Boolean)

class ScopeViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)

    var settings by mutableStateOf(store.load())
        private set
    var presets by mutableStateOf(store.presets())
        private set

    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var shown by mutableStateOf<Bitmap?>(null) // preview after rotate/flip
        private set
    var overlay by mutableStateOf<Bitmap?>(null) // false colour / zebra, same size as shown
        private set
    var orientation by mutableStateOf(Orientation())
        private set
    var previewZoom by mutableStateOf(Zoom())

    var scene by mutableStateOf<Scene?>(null)
        private set
    var file by mutableStateOf<FileInfo?>(null)
        private set
    var size by mutableStateOf(0 to 0) // original
        private set
    var analysed by mutableStateOf(0 to 0)
        private set
    var nameB by mutableStateOf<String?>(null)
        private set
    var wideSource by mutableStateOf(false) // image A has colours outside sRGB
        private set

    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    var pixel by mutableStateOf<Pixel?>(null)
        private set
    var qualifier by mutableStateOf(false)
        private set
    val pins = mutableStateListOf<Pixel>()

    var compareMode by mutableStateOf(CompareMode.OVERLAY)
        private set
    var bAlpha by mutableStateOf(0.4f)
        private set
    var diffThreshold by mutableStateOf(0)
        private set
    var ghost by mutableStateOf<Array<IntArray>?>(null)
        private set

    private var full: Bitmap? = null
    private var uriA: Uri? = null
    private var uriB: Uri? = null
    private var pending: Uri? = null // shared while another operation was running
    private var binsA: ScopeBins? = null
    private var binsB: ScopeBins? = null

    private val glExecutor = Executors.newSingleThreadExecutor()
    private val gl = glExecutor.asCoroutineDispatcher()
    private var engine: ScopeEngine? = null // touched only on the GL thread
    private var renderJob: Job? = null
    private var overlayJob: Job? = null
    private val renderLock = Mutex()
    private var cacheA: Pair<FrameKey, Frames>? = null
    private var cacheB: Pair<FrameKey, Frames>? = null
    private var cacheDiff: Pair<Triple<ScopeBins, ScopeBins, Int>, Frames>? = null
    private var turnedFrom: Pair<Bitmap, Orientation>? = null
    private var inBackground = false

    private fun engine() = engine ?: ScopeEngine().also { engine = it }

    private fun toast(message: String) = Toast.makeText(getApplication(), message, Toast.LENGTH_SHORT).show()

    private suspend fun decode(uri: Uri, maxSide: Int, space: ColourSpaceMode): Decoded = withContext(Dispatchers.IO) {
        var width = 0
        var height = 0
        var wide = false
        val source = ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, header, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val named = if (space == ColourSpaceMode.DISPLAY_P3) ColorSpace.Named.DISPLAY_P3 else ColorSpace.Named.SRGB
            decoder.setTargetColorSpace(ColorSpace.get(named))
            width = header.size.width
            height = header.size.height
            wide = header.colorSpace?.isWideGamut == true
            val long = max(width, height)
            if (long > maxSide) {
                val scale = maxSide.toFloat() / long
                decoder.setTargetSize(max(1, (width * scale).toInt()), max(1, (height * scale).toInt()))
            }
        }
        val converted = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false).also { bitmap.recycle() }
        }
        Decoded(converted, width, height, wide)
    }

    private class Analysis(val image: Decoded, val small: Bitmap, val bins: ScopeBins)

    /** Decodes image A and computes its scopes; nothing is published until both succeed. */
    private suspend fun analyse(uri: Uri, next: Settings): Analysis {
        val maxSide = withContext(gl) { minOf(engine().maxTextureSize, MAX_ANALYSIS_SIDE) }
        val image = decode(uri, maxSide, next.colourSpace)
        val small = withContext(Dispatchers.Default) {
            val bitmap = image.bitmap
            val scale = minOf(1f, MAX_PREVIEW_SIDE.toFloat() / max(bitmap.width, bitmap.height))
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).roundToInt()),
                max(1, (bitmap.height * scale).roundToInt()),
                true,
            )
        }
        val bins = withContext(gl) {
            val e = engine()
            e.release(1)
            e.upload(image.bitmap)
            e.compute(next.preset)
        }
        return Analysis(image, small, bins)
    }

    private suspend fun analyseB(uri: Uri, a: Bitmap, next: Settings): ScopeBins {
        val image = decode(uri, max(a.width, a.height), next.colourSpace)
        return withContext(gl) {
            engine().upload(image.bitmap, 1)
            image.bitmap.recycle()
            engine().compute(next.preset, 1)
        }
    }

    private fun publish(result: Analysis) {
        val old = full
        full = result.image.bitmap
        if (old != null && old !== preview) old.recycle()
        binsA = result.bins
        ghost = null
        preview = result.small
        size = result.image.originalWidth to result.image.originalHeight
        analysed = result.image.bitmap.width to result.image.bitmap.height
        wideSource = result.image.wideGamut
    }

    /** A photo shared from another app; waits if something else is running. */
    fun open(uri: Uri) {
        if (busy) pending = uri else load(uri)
    }

    fun load(uri: Uri) = work {
        val started = SystemClock.elapsedRealtime()
        val info = withContext(Dispatchers.IO) { readFileInfo(getApplication<Application>().contentResolver, uri) }
        val result = analyse(uri, settings)
        binsB = null
        uriA = uri
        uriB = null
        nameB = null
        pixel = null
        pins.clear()
        orientation = Orientation()
        previewZoom = Zoom()
        file = info
        publish(result)
        refreshPreview()
        render()
        Log.i("ScopeViewer", "Analysed ${size.first}x${size.second} in ${SystemClock.elapsedRealtime() - started} ms")
    }

    fun loadB(uri: Uri) {
        val a = full ?: return
        work {
            val info = withContext(Dispatchers.IO) { readFileInfo(getApplication<Application>().contentResolver, uri) }
            binsB = analyseB(uri, a, settings)
            uriB = uri
            nameB = info.name
            render()
        }
    }

    fun clearB() {
        if (busy) return
        binsB = null
        uriB = null
        nameB = null
        viewModelScope.launch(gl) { engine?.release(1) }
        render()
    }

    private fun apply(next: Settings) {
        settings = next
        store.save(next)
    }

    /** Re-decodes both images, keeping pins, selection and orientation. */
    private fun changeColourSpace(uri: Uri, next: Settings) = work {
        val (result, b) = try {
            val a = analyse(uri, next)
            a to uriB?.let { analyseB(it, a.image.bitmap, next) }
        } catch (e: Throwable) {
            releaseGraphics() // they are uploaded again from the current image when next needed
            throw e
        }
        apply(next)
        binsB = b
        publish(result)
        fun reread(p: Pixel) = read(result.image.bitmap, p.x, p.y)
        val kept = pins.map(::reread)
        pins.clear()
        pins.addAll(kept)
        pixel = pixel?.let(::reread)
        refreshPreview()
        render()
    }

    fun update(next: Settings) {
        val old = settings
        val spaceChanged = next.colourSpace != old.colourSpace
        // A new preset or colour space needs a GPU pass, which cannot start while another one runs.
        if ((next.preset != old.preset || spaceChanged) && busy) return
        val uri = uriA
        if (spaceChanged && uri != null) {
            changeColourSpace(uri, next)
            return
        }
        apply(next)
        if (next.preset != old.preset && binsA != null) {
            work {
                val a = withContext(gl) {
                    val e = engine()
                    if (!e.has(0)) e.upload(checkNotNull(full))
                    e.compute(next.preset)
                }
                binsB = binsB?.let { recomputeB(next) ?: it }
                binsA = a
                render()
                refreshPreview()
            }
            return
        }
        if (next.waveMode != old.waveMode || next.colourTrace != old.colourTrace) {
            render()
        } else {
            scene = scene?.copy(settings = next)
        }
        if (next.previewFalseColour != old.previewFalseColour || next.zebra != old.zebra) refreshPreview()
    }
    /** Null, with a message, if B had to be read again and no longer can be. */
    private suspend fun recomputeB(next: Settings): ScopeBins? = try {
        if (withContext(gl) { engine().has(1) }) {
            withContext(gl) { engine().compute(next.preset, 1) }
        } else {
            analyseB(checkNotNull(uriB), checkNotNull(full), next)
        }
    } catch (e: Exception) {
        error = "The comparison image can no longer be read, so its scopes were not updated"
        null
    }

    /** Frees the GL context and textures (about 200 MB for a large photo). */
    private fun releaseGraphics() {
        viewModelScope.launch(gl) {
            engine?.release()
            engine = null
        }
    }

    fun setForeground(visible: Boolean) {
        inBackground = !visible
        if (!visible && !busy) releaseGraphics()
    }

    fun setCompare(mode: CompareMode = compareMode, alpha: Float = bAlpha, threshold: Int = diffThreshold) {
        val rebuild = mode != compareMode || threshold != diffThreshold
        compareMode = mode
        bAlpha = alpha
        diffThreshold = threshold
        if (rebuild) render() else scene = scene?.copy(bAlpha = alpha)
    }

    /** Rebuilds the density bitmaps. A newer request replaces a pending one. */
    private fun render() {
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val a = binsA ?: return@launch
            val b = binsB
            val s = settings
            val mode = compareMode
            val threshold = diffThreshold
            val lastA = cacheA
            val lastB = cacheB
            val lastDiff = cacheDiff
            val keyA = FrameKey(a, s.waveMode, s.colourTrace)
            val keyB = b?.let { FrameKey(it, s.waveMode, s.colourTrace) }
            val diffKey = if (b != null && mode != CompareMode.OVERLAY) Triple(a, b, threshold) else null
            val built = renderLock.withLock {
                withContext(Dispatchers.Default) {
                    val framesB = keyB?.let { async { frames(it, lastB) } }
                    val diff = diffKey?.let { key ->
                        lastDiff?.takeIf { it.first == key }?.second
                            ?: buildDiffFrames(key.first, key.second, key.third).also { it.prepareToDraw() }
                    }
                    Scene(
                        settings = s,
                        bins = a,
                        frames = frames(keyA, lastA),
                        binsB = b,
                        framesB = framesB?.await(),
                        diff = diff,
                        compareMode = mode,
                        diffThreshold = threshold,
                    )
                }
            }
            cacheA = keyA to built.frames
            cacheB = keyB?.let { it to built.framesB!! }
            cacheDiff = diffKey?.let { it to built.diff!! }
            scene = built.copy(settings = settings, bAlpha = bAlpha, ghost = ghost)
        }
    }

    private suspend fun frames(key: FrameKey, last: Pair<FrameKey, Frames>?): Frames =
        if (last?.first == key) {
            last.second
        } else {
            buildFrames(key, last?.second, frameChanges(last?.first, key)).also { it.prepareToDraw() }
        }

    // ---- preview ----

    fun rotate() = orient(orientation.copy(quarter = (orientation.quarter + 1) % 4))

    fun flip(horizontal: Boolean) {
        // Flips apply in screen space, so they swap axes when the image is turned.
        val h = horizontal != orientation.swapped
        orient(orientation.copy(flipH = orientation.flipH != h, flipV = orientation.flipV != !h))
    }

    private fun orient(next: Orientation) {
        orientation = next
        previewZoom = Zoom()
        refreshPreview()
    }

    private fun refreshPreview() {
        overlayJob?.cancel()
        val source = preview ?: return
        val o = orientation
        val s = settings
        // Turning is only repeated when the picture or orientation changes, not for zebra or false colour.
        val ready = shown?.takeIf { turnedFrom?.first === source && turnedFrom?.second == o }
        overlayJob = viewModelScope.launch {
            val (turned, marks) = withContext(Dispatchers.Default) {
                val turned = ready ?: run {
                    val matrix = Matrix().apply {
                        postScale(if (o.flipH) -1f else 1f, if (o.flipV) -1f else 1f)
                        postRotate(90f * o.quarter)
                    }
                    Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                        .also { it.prepareToDraw() }
                }
                turned to if (s.previewFalseColour || s.zebra) marks(turned, s).also { it.prepareToDraw() } else null
            }
            turnedFrom = source to o
            shown = turned
            overlay = marks
        }
    }

    private fun marks(image: Bitmap, s: Settings): Bitmap {
        val w = image.width
        val h = image.height
        val pixels = IntArray(w * h)
        readRaw(image, pixels)
        val stripeWidth = max(3, w / 160)
        val colours = IntArray(256) { falseColour(it) and 0x00FFFFFF or (235 shl 24) }
        val preset = s.preset
        for (i in pixels.indices) {
            val p = pixels[i]
            // Luma in units of 1/10000, in integers.
            val luma = preset.r * (p shr 16 and 255) + preset.g * (p shr 8 and 255) + preset.b * (p and 255)
            var out = if (s.previewFalseColour) colours[(luma + 5000) / 10000] else 0
            if (s.zebra && ((i % w + i / w) / stripeWidth) % 2 == 0) {
                if (luma >= 2_420_000) out = 0xC8FF5050.toInt() else if (luma <= 140_000) out = 0xC85078FF.toInt()
            }
            pixels[i] = out
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    // ---- pixel tools ----

    /** [u], [v] are normalised display coordinates on the preview. */
    fun select(u: Float, v: Float) {
        val image = full ?: return
        if (u !in 0f..1f || v !in 0f..1f) return
        val (iu, iv) = orientation.toImage(u, v)
        val x = (iu * image.width).toInt().coerceIn(0, image.width - 1)
        val y = (iv * image.height).toInt().coerceIn(0, image.height - 1)
        pixel = read(image, x, y)
    }

    fun selectPixel(p: Pixel) {
        pixel = p
    }

    /** Square neighbourhood around a pixel for the loupe; null outside the image. */
    fun neighbourhood(p: Pixel, radius: Int): List<Int?> {
        val image = full ?: return emptyList()
        val side = radius * 2 + 1
        val left = (p.x - radius).coerceAtLeast(0)
        val top = (p.y - radius).coerceAtLeast(0)
        val width = (p.x + radius + 1).coerceAtMost(image.width) - left
        val height = (p.y + radius + 1).coerceAtMost(image.height) - top
        // One block copy of the stored values instead of a call per pixel on every finger movement.
        val block = Bitmap.createBitmap(image, left, top, width, height)
        val values = IntArray(width * height)
        readRaw(block, values)
        if (block !== image) block.recycle()
        return List(side * side) {
            val x = p.x - radius + it % side - left
            val y = p.y - radius + it / side - top
            if (x in 0 until width && y in 0 until height) values[y * width + x] else null
        }
    }

    fun toggleQualifier() {
        qualifier = !qualifier
    }

    fun clearPixel() {
        pixel = null
    }

    fun pin() {
        val p = pixel ?: return
        if (pins.none { it.x == p.x && it.y == p.y }) pins.add(p)
    }

    fun marker(): Marker? {
        val p = pixel ?: return null
        val width = analysed.first.takeIf { it > 0 } ?: return null
        return Marker((p.x + 0.5f) / width, p.r, p.g, p.b, settings.preset.luma(p.argb), qualifier)
    }

    // ---- histogram snapshot, presets, export ----

    fun snapshot() {
        val bins = binsA ?: return
        ghost = if (ghost == null) Array(4) { bins.histogram(it) } else null
        scene = scene?.copy(ghost = ghost)
    }

    fun savePreset(name: String) {
        if (name.isBlank()) return
        presets = (presets + (name.trim() to settings)).toSortedMap()
        store.putPresets(presets)
    }

    fun deletePreset(name: String) {
        presets = presets - name
        store.putPresets(presets)
    }

    fun export(kinds: List<ScopeKind>) {
        val current = scene?.copy(marker = marker()) ?: return
        work {
            withContext(Dispatchers.IO) { exportPng(getApplication(), kinds, current) }
            toast("Saved to Pictures/ScopeViewer")
        }
    }

    fun exportHistogramCsv() {
        val bins = binsA ?: return
        work {
            withContext(Dispatchers.IO) { exportCsv(getApplication(), bins) }
            toast("Saved to Download/ScopeViewer")
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } catch (e: OutOfMemoryError) {
                error = "Not enough memory for this image"
            } finally {
                busy = false
                val next = pending
                pending = null
                if (next != null) load(next) else if (inBackground) releaseGraphics()
            }
        }
    }

    override fun onCleared() {
        glExecutor.execute { engine?.release() }
        glExecutor.shutdown()
    }
}

/** The stored values in the bitmap's own colour space; getPixel would convert them to sRGB. */
private fun read(image: Bitmap, x: Int, y: Int): Pixel {
    val colour = image.getColor(x, y)
    fun byte(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
    val argb = (0xFF shl 24) or (byte(colour.red()) shl 16) or (byte(colour.green()) shl 8) or byte(colour.blue())
    return Pixel(x, y, argb)
}

/** All stored values of an ARGB_8888 bitmap as ARGB ints, without colour conversion. */
internal fun readRaw(image: Bitmap, into: IntArray) {
    val buffer = ByteBuffer.allocate(image.rowBytes * image.height)
    image.copyPixelsToBuffer(buffer)
    val bytes = buffer.array()
    for (y in 0 until image.height) for (x in 0 until image.width) {
        val i = y * image.rowBytes + x * 4
        into[y * image.width + x] = (bytes[i + 3].toInt() and 255 shl 24) or (bytes[i].toInt() and 255 shl 16) or
            (bytes[i + 1].toInt() and 255 shl 8) or (bytes[i + 2].toInt() and 255)
    }
}

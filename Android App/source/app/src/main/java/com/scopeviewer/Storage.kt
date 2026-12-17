package com.scopeviewer

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.json.JSONObject

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("scopeViewer", Context.MODE_PRIVATE)

    fun load(): Settings = prefs.getString("settings", null)
        ?.let { runCatching { Settings.fromJson(JSONObject(it)) }.getOrNull() }
        ?: Settings()

    fun save(settings: Settings) = prefs.edit().putString("settings", settings.toJson().toString()).apply()

    fun presets(): Map<String, Settings> = runCatching {
        val all = JSONObject(prefs.getString("presets", "{}")!!)
        all.keys().asSequence().sorted().associateWith { Settings.fromJson(all.getJSONObject(it)) }
    }.getOrDefault(emptyMap())

    fun putPresets(presets: Map<String, Settings>) {
        val all = JSONObject()
        presets.forEach { (name, value) -> all.put(name, value.toJson()) }
        prefs.edit().putString("presets", all.toString()).apply()
    }
}

private fun write(resolver: ContentResolver, collection: Uri, folder: String, name: String, mime: String, block: (java.io.OutputStream) -> Unit) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/ScopeViewer")
    }
    val uri = checkNotNull(resolver.insert(collection, values)) { "Cannot create file" }
    checkNotNull(resolver.openOutputStream(uri)).use(block)
}

/** One scope, or all of them stacked in a grid, as a PNG in Pictures/ScopeViewer. */
fun exportPng(context: Context, kinds: List<ScopeKind>, scene: Scene) {
    val cell = 1200
    val columns = if (kinds.size > 1) 2 else 1
    val cellHeight = (cell / kinds.minOf { it.aspect }).toInt()
    val rows = (kinds.size + columns - 1) / columns
    val height = if (kinds.size == 1) (cell / kinds[0].aspect).toInt() else rows * cellHeight
    val bitmap = Bitmap.createBitmap(cell * columns, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(scene.settings.theme.colour)
    val unit = cell / 400f
    kinds.forEachIndexed { i, kind ->
        canvas.save()
        canvas.translate((i % columns * cell).toFloat(), (i / columns * cellHeight).toFloat())
        drawScope(canvas, cell.toFloat(), cell / kind.aspect, unit, kind, scene, Zoom())
        if (kinds.size > 1) {
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFDDDDDD.toInt()
                textSize = 11 * unit
            }
            canvas.drawText(kind.title, 36 * unit, 12 * unit, label)
        }
        canvas.restore()
    }
    val name = if (kinds.size == 1) kinds[0].name.lowercase() else "all"
    write(
        context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES,
        "scope-$name-${System.currentTimeMillis()}.png", "image/png",
    ) { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "PNG encoding failed" } }
}

fun histogramCsv(bins: ScopeBins): String = buildString {
    appendLine("value,r,g,b,y")
    for (i in 0 until 256) appendLine("$i,${bins.data[i]},${bins.data[256 + i]},${bins.data[512 + i]},${bins.data[768 + i]}")
}

fun exportCsv(context: Context, bins: ScopeBins) = write(
    context.contentResolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS,
    "histogram-${System.currentTimeMillis()}.csv", "text/csv",
) { it.write(histogramCsv(bins).toByteArray()) }

data class FileInfo(val name: String, val bytes: Long, val exif: List<Pair<String, String>>)

private val EXIF_TAGS = listOf(
    "Camera make" to ExifInterface.TAG_MAKE,
    "Camera model" to ExifInterface.TAG_MODEL,
    "Lens" to "LensModel",
    "Exposure (s)" to ExifInterface.TAG_EXPOSURE_TIME,
    "Aperture (f)" to ExifInterface.TAG_F_NUMBER,
    "ISO" to ExifInterface.TAG_ISO_SPEED_RATINGS,
    "Focal length" to ExifInterface.TAG_FOCAL_LENGTH,
    "Exposure bias" to ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
    "Taken" to ExifInterface.TAG_DATETIME_ORIGINAL,
    "Orientation" to ExifInterface.TAG_ORIENTATION,
    "Software" to ExifInterface.TAG_SOFTWARE,
)

fun readFileInfo(resolver: ContentResolver, uri: Uri): FileInfo {
    var name = "image"
    var bytes = 0L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.getString(0) ?: name
                bytes = it.getLong(1)
            }
        }
    }
    val exif = runCatching {
        resolver.openInputStream(uri)!!.use { stream ->
            val data = ExifInterface(stream)
            EXIF_TAGS.mapNotNull { (label, tag) -> data.getAttribute(tag)?.let { label to it } }
        }
    }.getOrDefault(emptyList())
    return FileInfo(name, bytes, exif)
}

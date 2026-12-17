package com.scopeviewer

import org.json.JSONObject

enum class ScopeKind(val title: String, val aspect: Float) {
    HISTOGRAM("Histogram", 1.6f),
    VECTORSCOPE("Vectorscope", 1f),
    WAVEFORM("Waveform", 1.6f),
    PARADE("RGB Parade", 1.6f),
    RGB_WAVEFORM("RGB Waveform", 1.6f),
}

enum class WaveMode(val label: String) { LUMA("Luma"), COLOUR("Colour"), FALSE_COLOUR("False colour") }

enum class ScopeTheme(val label: String, val colour: Int) {
    CLASSIC("Classic", 0xFF07080B.toInt()),
    BLUE("Blue", 0xFF0A0F1A.toInt()),
    GREY("Grey", 0xFF181820.toInt()),
    GREEN("Green", 0xFF0A120C.toInt()),
    HICON("Hi-Con", 0xFF000000.toInt()),
}

enum class LayoutMode(val label: String) { AUTO("Auto"), ONE("1 col"), TWO("2 col"), THREE("3 col"), FOCUS("Focus") }

enum class CompareMode(val label: String) { OVERLAY("Overlay"), DIFF("Difference"), DIFF_OVERLAY("Diff overlay") }

enum class Guide(val label: String) { NONE("Off"), THIRDS("Thirds"), GOLDEN("Golden"), CENTER("Centre"), SAFE("Safe area") }

/** The colour space the pixel values are read in. */
enum class ColourSpaceMode(val label: String) { SRGB("sRGB"), DISPLAY_P3("Display P3") }

/** Scope brightness: 1 is normal. */
val BRIGHTNESS_RANGE = 0.25f..3f

fun brightness(value: Float): Float = if (value.isNaN()) 1f else value.coerceIn(BRIGHTNESS_RANGE)

/** Everything that is persisted and stored in presets. */
data class Settings(
    val preset: LumaPreset = LumaPreset.REC709,
    val log: Boolean = false,
    val luma: Boolean = false,
    val peak: Boolean = false,
    val histParade: Boolean = false,
    val zones: Boolean = false,
    val percentiles: Boolean = false,
    val cdf: Boolean = false,
    val waveMode: WaveMode = WaveMode.LUMA,
    val ire: Boolean = false,
    val rgbAverage: Boolean = false,
    val gamut: Boolean = false,
    val colourTrace: Boolean = true,
    val previewFalseColour: Boolean = false,
    val zebra: Boolean = false,
    val guide: Guide = Guide.NONE,
    val theme: ScopeTheme = ScopeTheme.CLASSIC,
    val layout: LayoutMode = LayoutMode.AUTO,
    val lightUi: Boolean = false,
    val vecGain: Boolean = false,
    val colourSpace: ColourSpaceMode = ColourSpaceMode.SRGB,
    /** Brightness of the fixed lines, targets and labels. */
    val gridBrightness: Float = 1f,
    /** Brightness of what is drawn from the photo. */
    val traceBrightness: Float = 1f,
) {
    /** Switches colour space and picks the luma weights that match it. */
    fun withColourSpace(space: ColourSpaceMode): Settings = copy(
        colourSpace = space,
        preset = when {
            space == ColourSpaceMode.DISPLAY_P3 -> LumaPreset.P3
            preset == LumaPreset.P3 -> LumaPreset.REC709
            else -> preset
        },
    )

    fun toJson(): JSONObject = JSONObject()
        .put("preset", preset.name).put("log", log).put("luma", luma).put("peak", peak)
        .put("histParade", histParade).put("zones", zones).put("percentiles", percentiles).put("cdf", cdf)
        .put("waveMode", waveMode.name).put("ire", ire).put("rgbAverage", rgbAverage).put("gamut", gamut)
        .put("colourTrace", colourTrace).put("previewFalseColour", previewFalseColour).put("zebra", zebra)
        .put("guide", guide.name).put("theme", theme.name).put("layout", layout.name).put("lightUi", lightUi)
        .put("vecGain", vecGain).put("colourSpace", colourSpace.name)
        .put("gridBrightness", gridBrightness.toDouble()).put("traceBrightness", traceBrightness.toDouble())

    companion object {
        fun fromJson(j: JSONObject): Settings {
            val d = Settings()
            return Settings(
                preset = enumOr(j, "preset", d.preset),
                log = j.optBoolean("log"),
                luma = j.optBoolean("luma"),
                peak = j.optBoolean("peak"),
                histParade = j.optBoolean("histParade"),
                zones = j.optBoolean("zones"),
                percentiles = j.optBoolean("percentiles"),
                cdf = j.optBoolean("cdf"),
                waveMode = enumOr(j, "waveMode", d.waveMode),
                ire = j.optBoolean("ire"),
                rgbAverage = j.optBoolean("rgbAverage"),
                gamut = j.optBoolean("gamut"),
                colourTrace = j.optBoolean("colourTrace", true),
                previewFalseColour = j.optBoolean("previewFalseColour"),
                zebra = j.optBoolean("zebra"),
                guide = enumOr(j, "guide", d.guide),
                theme = enumOr(j, "theme", d.theme),
                layout = enumOr(j, "layout", d.layout),
                lightUi = j.optBoolean("lightUi"),
                vecGain = j.optBoolean("vecGain"),
                colourSpace = enumOr(j, "colourSpace", d.colourSpace),
                gridBrightness = brightness(j.optDouble("gridBrightness", 1.0).toFloat()),
                traceBrightness = brightness(j.optDouble("traceBrightness", 1.0).toFloat()),
            )
        }

        private inline fun <reified T : Enum<T>> enumOr(j: JSONObject, key: String, fallback: T): T =
            enumValues<T>().firstOrNull { it.name == j.optString(key) } ?: fallback
    }
}

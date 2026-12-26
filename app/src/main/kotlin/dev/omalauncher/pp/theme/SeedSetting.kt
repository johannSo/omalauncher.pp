package dev.omalauncher.pp.theme

import org.json.JSONException
import org.json.JSONObject

data class WrittenSeed(
    val seed: String? = null,
    val replaced: String? = null,
)

data class SeedChange(
    val setting: String?,
    val written: WrittenSeed,
)

class SeedSetting(
    private val monochromeStyle: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun seeded(
        setting: String?,
        written: WrittenSeed,
        seed: Int,
        shownOnHome: Boolean,
    ): SeedChange? {
        val values = parse(setting)
        val hex = hexOf(seed)
        val current = paletteIn(values)
        if (written.seed == hex) {
            if (current != null) return null
            if (!shownOnHome) return change(setting, values.withOwnStyle(written), written)
        }
        val someoneElses = current != null && current != written.seed
        val next = if (written.seed == null || someoneElses) WrittenSeed(hex, partOf(values).toString()) else written.copy(seed = hex)
        val styled = if (someoneElses) copy(values) else values.withOwnStyle(written)
        styled.put(PALETTE, hex).put(ACCENT, hex).put(SOURCE, FROM_HOME_WALLPAPER)
        if (monochromeStyle && isGrey(seed)) styled.put(STYLE, MONOCHROMATIC)
        return change(setting, styled, next, written)
    }

    fun restored(
        setting: String?,
        written: WrittenSeed,
        shownOnHome: Boolean,
    ): SeedChange? {
        if (written.seed == null) return null
        val values = parse(setting)
        val current = paletteIn(values)
        val replaced = parse(written.replaced)
        val restored =
            when {
                current == written.seed || (current == null && shownOnHome) -> copy(values).also { out -> KEYS.forEach { out.put(it, replaced.opt(it)) } }
                current == null -> values.withOwnStyle(written)
                else -> values
            }
        return change(setting, restored, WrittenSeed(), written)
    }

    private fun change(
        setting: String?,
        values: JSONObject,
        next: WrittenSeed,
        written: WrittenSeed = next,
    ): SeedChange? {
        val same = values.toMap() == parse(setting).toMap()
        if (same && next == written) return null
        return SeedChange(if (same) null else copy(values).put(APPLIED_AT, now()).toString(), next)
    }

    private fun JSONObject.withOwnStyle(written: WrittenSeed): JSONObject {
        val out = copy(this)
        val ours = monochromeStyle && written.seed != null && isGrey(written.seed.toInt(16)) && optString(STYLE) == MONOCHROMATIC
        return if (ours) out.put(STYLE, parse(written.replaced).opt(STYLE)) else out
    }

    private fun JSONObject.toMap(): Map<String, String> = keys().asSequence().associateWith { get(it).toString() }

    private fun partOf(values: JSONObject) = JSONObject().also { out -> KEYS.forEach { out.put(it, values.opt(it)) } }

    private fun copy(values: JSONObject) = JSONObject(values.toString())

    private fun parse(text: String?): JSONObject =
        try {
            JSONObject(text.orEmpty())
        } catch (_: JSONException) {
            JSONObject()
        }

    private fun paletteIn(values: JSONObject) = values.optString(PALETTE).removePrefix("#").uppercase().takeLast(6).ifEmpty { null }

    companion object {
        const val NAME = "theme_customization_overlay_packages"

        private const val PALETTE = "android.theme.customization.system_palette"
        private const val ACCENT = "android.theme.customization.accent_color"
        private const val SOURCE = "android.theme.customization.color_source"
        private const val STYLE = "android.theme.customization.theme_style"
        private const val APPLIED_AT = "_applied_timestamp"
        private val KEYS = listOf(PALETTE, ACCENT, SOURCE, STYLE)

        private const val FROM_HOME_WALLPAPER = "home_wallpaper"
        private const val MONOCHROMATIC = "MONOCHROMATIC"

        internal fun hexOf(color: Int) = "%06X".format(color and 0xFFFFFF)
    }
}

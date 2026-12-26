package dev.omalauncher.pp.theme

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemColorsTest {
    private val seeds = SeedSetting(monochromeStyle = true) { 42 }

    private fun setting(vararg values: Pair<String, String>) = JSONObject(values.associate { (key, value) -> "$PREFIX$key" to value }).toString()

    private fun valuesOf(setting: String?) = JSONObject(checkNotNull(setting)).let { json -> json.keys().asSequence().associate { it.removePrefix(PREFIX) to json.get(it).toString() } }

    private fun seeded(
        setting: String?,
        written: WrittenSeed,
        seed: Int,
        shownOnHome: Boolean = false,
    ) = checkNotNull(seeds.seeded(setting, written, seed, shownOnHome))

    @Test fun greyAccentsAreTheOnesMonetDrops() {
        for (grey in listOf(VANTABLACK, 0xFF6E6E6E.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())) assertTrue("%08X".format(grey), isGrey(grey))
        for (color in listOf(BLUE, GREEN, 0xFF7D8590.toInt(), 0xFFDCD7BA.toInt())) assertFalse("%08X".format(color), isGrey(color))
    }

    @Test fun chromaMatchesAndroids() {
        assertEquals(113.36, chroma(0xFFFF0000.toInt()), 0.1)
        assertEquals(108.41, chroma(0xFF00FF00.toInt()), 0.1)
        assertEquals(87.23, chroma(0xFF0000FF.toInt()), 0.1)
    }

    @Test fun picturesSeedIsTheirMainColorThatIsntGrey() {
        assertEquals(listOf(GREEN, BLUE), seedFirst(listOf(GREEN, BLUE)))
        assertEquals(listOf(BLUE, VANTABLACK, GREEN), seedFirst(listOf(VANTABLACK, BLUE, GREEN)))
        assertEquals(listOf(VANTABLACK), seedFirst(listOf(VANTABLACK)))
    }

    @Test fun missingAndBrokenSettingsAreWrittenAnew() {
        for (setting in listOf(null, "", "{broken")) {
            val change = seeded(setting, WrittenSeed(), BLUE)
            assertEquals(mapOf("system_palette" to "7AA2F7", "accent_color" to "7AA2F7", "color_source" to "home_wallpaper", "_applied_timestamp" to "42"), valuesOf(change.setting))
            assertEquals("7AA2F7", change.written.seed)
        }
    }

    @Test fun unrelatedKeysStay() {
        val before = setting("font" to "com.example.font", "adaptive_icon_shape" to "circle", "theme_style" to "VIBRANT")
        val after = valuesOf(seeded(before, WrittenSeed(), BLUE).setting)
        assertEquals("com.example.font", after["font"])
        assertEquals("circle", after["adaptive_icon_shape"])
        assertEquals("VIBRANT", after["theme_style"])
    }

    @Test fun nothingIsWrittenTwice() {
        val first = seeded(null, WrittenSeed(), BLUE)
        assertNull(seeds.seeded(first.setting, first.written, BLUE, shownOnHome = true))
    }

    @Test fun greyThemeIsMonochromeAndTheOwnStyleComesBackAfterIt() {
        for (own in listOf("VIBRANT", null)) {
            val before = if (own == null) null else setting("theme_style" to own)
            val grey = seeded(before, WrittenSeed(), VANTABLACK)
            assertEquals("MONOCHROMATIC", valuesOf(grey.setting)["theme_style"])
            val blue = seeded(grey.setting, grey.written, BLUE)
            assertEquals(own, valuesOf(blue.setting)["theme_style"])
        }
    }

    @Test fun greyThemeKeepsTheOwnStyleBeforeAndroid14() {
        val change = checkNotNull(SeedSetting(monochromeStyle = false).seeded(setting("theme_style" to "VIBRANT"), WrittenSeed(), VANTABLACK, shownOnHome = false))
        assertEquals("VIBRANT", valuesOf(change.setting)["theme_style"])
    }

    @Test fun offPutsBackWhatWasThere() {
        val before = setting("system_palette" to "FF0000", "color_source" to "preset", "theme_style" to "VIBRANT", "font" to "com.example.font")
        val grey = seeded(before, WrittenSeed(), VANTABLACK)
        val blue = seeded(grey.setting, grey.written, BLUE)
        val off = checkNotNull(seeds.restored(blue.setting, blue.written, shownOnHome = true))
        assertEquals(valuesOf(before) + ("_applied_timestamp" to "42"), valuesOf(off.setting))
        assertEquals(WrittenSeed(), off.written)
        assertNull(seeds.restored(off.setting, off.written, shownOnHome = true))
    }

    @Test fun offLeavesAColorPickedSinceAlone() {
        val ours = seeded(null, WrittenSeed(), BLUE)
        val picked = setting("system_palette" to "FF0000", "color_source" to "preset")
        val off = checkNotNull(seeds.restored(picked, ours.written, shownOnHome = true))
        assertNull(off.setting)
        assertEquals(WrittenSeed(), off.written)
    }

    @Test fun aColorPickedSinceStaysUntilTheSeedChangesAndIsWhatOffPutsBack() {
        val ours = seeded(null, WrittenSeed(), BLUE)
        val picked = setting("system_palette" to "FF0000", "color_source" to "preset")
        assertNull(seeds.seeded(picked, ours.written, BLUE, shownOnHome = true))
        val next = seeded(picked, ours.written, GREEN)
        assertEquals("9ECE6A", valuesOf(next.setting)["system_palette"])
        val off = checkNotNull(seeds.restored(next.setting, next.written, shownOnHome = true))
        assertEquals(valuesOf(picked), valuesOf(off.setting) - "_applied_timestamp")
    }

    @Test fun aSeedAndroidDroppedComesBackOnlyUnderTheOwnWallpaper() {
        val ours = seeded(setting("system_palette" to "FF0000", "color_source" to "preset"), WrittenSeed(), BLUE)
        val dropped = setting("color_source" to "home_wallpaper")
        assertNull(seeds.seeded(dropped, ours.written, BLUE, shownOnHome = false))
        val again = seeded(dropped, ours.written, BLUE, shownOnHome = true)
        assertEquals("7AA2F7", valuesOf(again.setting)["system_palette"])
        assertEquals("FF0000", valuesOf(checkNotNull(seeds.restored(again.setting, again.written, shownOnHome = true)).setting)["system_palette"])
    }

    @Test fun anotherWallpaperAfterAGreyThemeIsntMonochrome() {
        val grey = seeded(null, WrittenSeed(), VANTABLACK)
        val dropped = setting("color_source" to "home_wallpaper", "theme_style" to "MONOCHROMATIC")
        val fixed = seeded(dropped, grey.written, VANTABLACK)
        assertEquals(null, valuesOf(fixed.setting)["theme_style"])
        assertEquals(null, valuesOf(fixed.setting)["system_palette"])
        assertNotNull(fixed.written.seed)
        assertNull(seeds.seeded(fixed.setting, fixed.written, VANTABLACK, shownOnHome = false))
    }

    private companion object {
        const val PREFIX = "android.theme.customization."
        val BLUE = 0xFF7AA2F7.toInt()
        val GREEN = 0xFF9ECE6A.toInt()
        val VANTABLACK = 0xFF8D8D8D.toInt()
    }
}

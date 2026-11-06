package dev.omalauncher.pp.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeGeneratorTest {
    private fun solid(
        argb: Int,
        size: Int = 64 * 64,
    ) = IntArray(size) { argb }

    /** A left-to-right gradient from black to white, in grays only. */
    private fun grayscale() =
        IntArray(128 * 64) { i ->
            val v = (i % 128) * 2
            (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }

    /** A picture that's mostly deep blue sky with an orange sun and a strip of dark green: a wallpaper's mix. */
    private fun landscape() =
        IntArray(160 * 100) { i ->
            val x = i % 160
            val y = i / 160
            when {
                y > 80 -> 0xff1f3d1a.toInt()
                (x - 120) * (x - 120) + (y - 30) * (y - 30) < 144 -> 0xfff08a24.toInt()
                else -> (0xff shl 24) or ((20 + y / 4) shl 16) or ((40 + y / 3) shl 8) or (120 + y)
            }
        }

    private val sources =
        mapOf(
            "solid red" to ThemeGenerator.sourceOf(solid(0xffcc2233.toInt()))!!,
            "solid blue" to ThemeGenerator.sourceOf(solid(0xff3366cc.toInt()))!!,
            "solid yellow" to ThemeGenerator.sourceOf(solid(0xffffee00.toInt()))!!,
            "grayscale" to ThemeGenerator.sourceOf(grayscale())!!,
            "landscape" to ThemeGenerator.sourceOf(landscape())!!,
            "white" to ThemeGenerator.sourceOf(solid(0xffffffff.toInt()))!!,
            "black" to ThemeGenerator.sourceOf(solid(0xff000000.toInt()))!!,
        )

    private fun each(check: (String, Boolean, Map<String, String>) -> Unit) {
        for ((name, source) in sources) for (dark in listOf(true, false)) check(name, dark, ThemeGenerator.colors(source, dark))
    }

    private fun contrast(
        a: String?,
        b: String?,
    ) = Tone.contrast(Tone.parse(a!!), Tone.parse(b!!))

    private fun hue(hex: String?) = Tone.lch(Tone.parse(hex!!)).h

    @Test fun textIsReadable() =
        each { name, dark, c ->
            val bg = c["background"]
            for (key in listOf("foreground", "light_foreground", "bright_foreground")) {
                assertTrue("$name ${if (dark) "dark" else "light"} $key ${contrast(c[key], bg)}", contrast(c[key], bg) >= ThemeGenerator.TEXT_CONTRAST)
            }
            for (key in listOf("muted", "dark_foreground", "accent", "red", "green", "yellow", "blue", "magenta", "cyan", "orange")) {
                assertTrue("$name ${if (dark) "dark" else "light"} $key ${contrast(c[key], bg)}", contrast(c[key], bg) >= ThemeGenerator.MUTED_CONTRAST)
            }
            // Selected text is bright_foreground on selection, and the launcher's cards are lighter_background.
            assertTrue(contrast(c["bright_foreground"], c["selection"]) >= ThemeGenerator.MUTED_CONTRAST)
            assertTrue(contrast(c["foreground"], c["lighter_background"]) >= ThemeGenerator.MUTED_CONTRAST)
        }

    @Test fun terminalColorsKeepTheirHues() {
        val ranges =
            mapOf(
                "red" to 5.0..45.0,
                "yellow" to 60.0..105.0,
                "green" to 125.0..165.0,
                "cyan" to 180.0..225.0,
                "blue" to 235.0..280.0,
                "magenta" to 300.0..345.0,
            )
        each { name, dark, c ->
            for ((key, range) in ranges) {
                for (k in listOf(key, "bright_$key")) {
                    assertTrue("$name ${if (dark) "dark" else "light"} $k ${c[k]} at ${hue(c[k])}", hue(c[k]) in range)
                    assertTrue("$k ${c[k]} is gray", Tone.lch(Tone.parse(c[k]!!)).c > 0.05)
                }
            }
        }
    }

    @Test fun terminalColorsLeanTowardsTheSource() {
        // A blue picture pulls green towards cyan and magenta towards blue, as harmonize does.
        val blue = ThemeGenerator.colors(sources.getValue("solid blue"), dark = true)
        val gray = ThemeGenerator.colors(sources.getValue("grayscale"), dark = true)
        assertTrue(hue(blue["green"]) > hue(gray["green"]))
        assertTrue(hue(blue["magenta"]) < hue(gray["magenta"]))
        assertEquals(145.0, ThemeGenerator.harmonize(145.0, null), 0.0)
        assertEquals(160.0, ThemeGenerator.harmonize(145.0, 260.0), 1e-9)
        assertEquals(150.0, ThemeGenerator.harmonize(145.0, 155.0), 1e-9)
        assertEquals(10.0, ThemeGenerator.harmonize(25.0, 300.0), 1e-9)
    }

    @Test fun darkAndLight() =
        each { name, dark, c ->
            assertEquals(if (dark) "dark" else "light", c["mode"])
            val bg = Tone.tone(Tone.parse(c["background"]!!))
            val fg = Tone.tone(Tone.parse(c["foreground"]!!))
            if (dark) assertTrue("$name $bg $fg", bg < 15 && fg > 80) else assertTrue("$name $bg $fg", bg > 90 && fg < 35)
            // What the launcher and Omarchy decide from the colors alone agrees.
            assertEquals(c["mode"], ThemeColors.resolve(c - "mode")["mode"])
        }

    @Test fun accentFollowsTheImage() {
        val blue = ThemeGenerator.colors(sources.getValue("solid blue"), dark = true)
        assertEquals(Tone.lch(0xff3366cc.toInt()).h, hue(blue["accent"]), 2.0)
        val red = ThemeGenerator.colors(sources.getValue("solid red"), dark = false)
        assertEquals(Tone.lch(0xffcc2233.toInt()).h, hue(red["accent"]), 2.0)
        // The landscape is mostly sky.
        val landscape = ThemeGenerator.colors(sources.getValue("landscape"), dark = true)
        assertTrue(hue(landscape["accent"]) in 235.0..285.0)
        // The background takes a tint of it.
        assertEquals(hue(blue["accent"]), hue(blue["background"]), 5.0)
    }

    @Test fun grayImagesMakeGrayThemes() {
        assertTrue(ImageColors.seeds(ImageColors.quantize(grayscale())).isEmpty())
        for (name in listOf("grayscale", "white", "black")) {
            assertNull(sources.getValue(name).hue)
            for (dark in listOf(true, false)) {
                val c = ThemeGenerator.colors(sources.getValue(name), dark)
                for (key in listOf("background", "foreground", "accent", "muted", "selection")) {
                    assertTrue("$name $key ${c[key]}", Tone.lch(Tone.parse(c[key]!!)).c < 0.01)
                }
            }
        }
    }

    @Test fun sameImageSameTheme() {
        val a = ThemeGenerator.colors(ThemeGenerator.sourceOf(landscape())!!, dark = true)
        val b = ThemeGenerator.colors(ThemeGenerator.sourceOf(landscape())!!, dark = true)
        assertEquals(a, b)
        assertEquals(ImageColors.quantize(landscape()).map { it.argb }, ImageColors.quantize(landscape()).map { it.argb })
    }

    @Test fun transparentImagesHaveNoTheme() {
        assertNull(ThemeGenerator.sourceOf(IntArray(100)))
        assertTrue(ImageColors.quantize(IntArray(0)).isEmpty())
    }

    @Test fun quantizesToTheImagesColors() {
        val two = IntArray(1000) { if (it < 700) 0xff2050c0.toInt() else 0xffe0a020.toInt() }
        val clusters = ImageColors.quantize(two)
        assertEquals(2, clusters.size)
        assertEquals(700, clusters[0].population)
        // Bins average their pixels, so the colors come back as they were, give or take rounding.
        assertTrue(Tone.contrast(clusters[0].argb, 0xff2050c0.toInt()) < 1.05)
        // Most of the picture wins over the more saturated rest.
        assertEquals(Tone.lch(0xff2050c0.toInt()).h, Tone.lch(ImageColors.seeds(clusters).first()).h, 3.0)
    }

    @Test fun solvesTones() {
        for (hue in listOf(0.0, 90.0, 145.0, 264.0)) {
            for (tone in listOf(10.0, 40.0, 50.0, 80.0, 95.0)) {
                assertEquals("$hue $tone", tone, Tone.tone(Tone.solve(hue, 0.2, tone)), 0.6)
            }
        }
        assertEquals("#000000", Tone.hex(Tone.solve(30.0, 0.1, 0.0)))
        assertEquals("#ffffff", Tone.hex(Tone.solve(30.0, 0.1, 100.0)))
        assertEquals(21.0, Tone.contrast(0xff000000.toInt(), 0xffffffff.toInt()), 0.01)
        // Gray is gray.
        val gray = Tone.solve(0.0, 0.0, 50.0)
        assertEquals(gray shr 16 and 0xff, gray and 0xff)
    }

    @Test fun androidPalettesAreFollowed() {
        // Android's system_accent1 shades of a teal: 0 is tone 100, 1000 tone 0.
        val shades = mapOf(100.0 to 0xffffffff.toInt(), 90.0 to 0xffa0f0f0.toInt(), 50.0 to 0xff008080.toInt(), 10.0 to 0xff002020.toInt(), 0.0 to 0xff000000.toInt())
        val palette = SampledPalette(shades)
        assertEquals(50.0, Tone.tone(palette.tone(50.0)), 0.6)
        assertEquals(Tone.lch(0xff008080.toInt()).h, Tone.lch(palette.tone(70.0)).h, 3.0)
        assertEquals(70.0, Tone.tone(palette.tone(70.0)), 0.6)
    }

    @Test fun writesColorsToml() {
        val c = ThemeGenerator.colors(sources.getValue("landscape"), dark = false)
        val toml = ThemeGenerator.toml(c, system = false)
        val parsed = ThemeColors.parse(toml)
        assertEquals(c, LinkedHashMap(parsed))
        assertEquals("light", ThemeColors.resolve(parsed)["mode"])
        assertNotNull(ThemeColors.resolve(parsed)["color15"])
        assertTrue(toml.startsWith("# Made by OmaLauncher++ from an image"))
    }
}

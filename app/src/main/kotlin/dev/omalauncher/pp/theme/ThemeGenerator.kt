package dev.omalauncher.pp.theme

/**
 * A color's tones from black (0) to white (100) at one hue, as Material You builds a scheme from: every role of a
 * theme is a tone of one of a few of these. See [Tone] for what tone means and why it makes contrast predictable.
 */
fun interface TonalPalette {
    /** The color at [tone], 0..100, as ARGB. */
    fun tone(tone: Double): Int
}

/** [hue] at a fixed [chroma], given up where sRGB has less at a tone (see [Tone.solve]). */
internal class KeyPalette(
    private val hue: Double,
    private val chroma: Double,
) : TonalPalette {
    override fun tone(tone: Double) = Tone.solve(hue, chroma, tone)
}

/**
 * A palette known only at some tones, like Android's system palettes (system_accent1_0 … _1000 are tones 100 … 0):
 * between two, hue and chroma are interpolated and the tone is solved exactly, so contrast holds as with a [KeyPalette].
 */
internal class SampledPalette(
    samples: Map<Double, Int>,
) : TonalPalette {
    private val points = samples.entries.sortedBy { it.key }.map { it.key to Tone.lch(it.value) }

    override fun tone(tone: Double): Int {
        val above = points.indexOfFirst { it.first >= tone }.let { if (it < 0) points.lastIndex else it }
        val below = maxOf(0, above - 1)
        val (t0, a) = points[below]
        val (t1, b) = points[above]
        val f = if (t1 == t0) 0.0 else ((tone - t0) / (t1 - t0)).coerceIn(0.0, 1.0)
        // Black and white have no hue: the other end's holds.
        val hue =
            when {
                a.c < 0.005 -> b.h
                b.c < 0.005 -> a.h
                else -> a.h + Tone.hueDelta(a.h, b.h) * f
            }
        return Tone.solve(hue, a.c + (b.c - a.c) * f, tone)
    }
}

/**
 * What a theme is made of, as in a Material You scheme: [primary] for the accent, [neutral] for backgrounds and text,
 * [neutralVariant] for what's in between (borders, selection, dimmer text). [hue] is the source color's, which the
 * terminal colors lean towards; null for a gray source, which leaves them where they are.
 */
class ThemeSource(
    val primary: TonalPalette,
    val neutral: TonalPalette,
    val neutralVariant: TonalPalette,
    val hue: Double?,
)

/**
 * Omarchy themes made from an image or from Android's own colors, as matugen makes them on Linux: the image's best
 * color (see [ImageColors]) becomes a set of tonal palettes, then each colors.toml key takes a tone of one of them,
 * chosen for its contrast with the background. Terminal colors aren't taken from the image, where a wallpaper with
 * no green would leave the terminal without one: they keep their usual hues, each turned up to 15° towards the
 * source's, like matugen's harmonize, so red is still red but sits with the picture.
 *
 * Pure Kotlin, no Android: the same pixels always make the same theme, and unit tests check the contrast.
 */
object ThemeGenerator {
    /** The name of the theme made from an image; making another replaces it. */
    const val IMAGE_THEME = "from-image"

    /** The name of the theme made from Android's colors (Material You, Android 12 and up). */
    const val SYSTEM_THEME = "material-you"

    /** Written into a theme made here; a theme of the user's of the same name is never replaced. Hidden from Linux, as dotfiles are. */
    const val MARKER = ".omalauncher-generated"

    /** The least WCAG contrast of each kind of text with the background: body text (AAA), dimmer text and accents (AA). */
    const val TEXT_CONTRAST = 7.0
    const val MUTED_CONTRAST = 4.5

    /**
     * The theme of an image's pixels (ARGB, a downscaled bitmap's): its best color, or gray for an image without
     * color. Null for an image with no opaque pixels at all.
     */
    fun sourceOf(pixels: IntArray): ThemeSource? {
        val clusters = ImageColors.quantize(pixels)
        if (clusters.isEmpty()) return null
        return sourceOf(ImageColors.seeds(clusters).firstOrNull())
    }

    /**
     * Material You's "tonal spot" palettes for [seed], closer to the seed's own chroma (as matugen's "content" scheme
     * is) so a vivid wallpaper gives a vivid accent: the accent keeps the seed's chroma within bounds, backgrounds
     * take a tint of it. A null seed makes everything gray.
     */
    fun sourceOf(seed: Int?): ThemeSource {
        if (seed == null) return ThemeSource(KeyPalette(0.0, 0.0), KeyPalette(0.0, 0.0), KeyPalette(0.0, 0.0), null)
        val lch = Tone.lch(seed)
        val c = lch.c
        return ThemeSource(
            primary = KeyPalette(lch.h, c.coerceIn(0.06, 0.17)),
            neutral = KeyPalette(lch.h, minOf(c * 0.12, 0.018)),
            neutralVariant = KeyPalette(lch.h, minOf(c * 0.25, 0.035)),
            hue = lch.h,
        )
    }

    /**
     * The usual terminal hues in OKLCH, before harmonizing: about where most themes' colors sit. Yellow is the amber of
     * Tokyo Night's and Gruvbox's rather than xterm's lemon (110°), which turned lime once harmonized towards a blue
     * and olive when darkened for a light background.
     */
    internal val ANSI_HUES =
        linkedMapOf(
            "red" to 25.0,
            "orange" to 55.0,
            "yellow" to 82.0,
            "green" to 145.0,
            "cyan" to 200.0,
            "blue" to 255.0,
            "magenta" to 325.0,
        )

    /** How far a terminal color may turn towards the source's hue; matugen's (and Material's Blend.harmonize) 15°. */
    private const val MAX_HARMONIZE = 15.0

    /** [hue] turned half the way to [source], at most [MAX_HARMONIZE]. */
    internal fun harmonize(
        hue: Double,
        source: Double?,
    ): Double {
        if (source == null) return hue
        val delta = Tone.hueDelta(hue, source)
        val turn = minOf(kotlin.math.abs(delta) * 0.5, MAX_HARMONIZE) * Math.signum(delta)
        return (hue + turn + 360) % 360
    }

    /**
     * The tones each key takes, dark and light. Backgrounds and text are Material's surface and on-surface roles
     * moved a little towards where Omarchy's themes sit (a background of tone 8 rather than 6, say); text tones are
     * far enough from the background's to clear [TEXT_CONTRAST], dimmer ones [MUTED_CONTRAST], which [colors] makes sure of.
     */
    private class Tones(
        val background: Double,
        val darkBackground: Double,
        val darkerBackground: Double,
        val lighterBackground: Double,
        val selection: Double,
        val muted: Double,
        val foreground: Double,
        val darkForeground: Double,
        val lightForeground: Double,
        val brightForeground: Double,
        val accent: Double,
        val ansi: Double,
        val brightAnsi: Double,
        val brown: Double,
        val ansiChroma: Double,
    )

    private val DARK = Tones(8.0, 5.0, 3.0, 14.0, 25.0, 60.0, 90.0, 70.0, 94.0, 98.0, 80.0, 68.0, 80.0, 35.0, 0.14)

    // Light themes darken every background from the page, as Catppuccin Latte and Flexoki Light do.
    private val LIGHT = Tones(96.0, 92.0, 87.0, 90.0, 85.0, 45.0, 22.0, 40.0, 30.0, 12.0, 40.0, 45.0, 52.0, 30.0, 0.16)

    /**
     * The theme's colors.toml, key by key in the order Omarchy's own themes write them, with `mode` saying whether
     * it's [dark]. Values are `#rrggbb`. The ANSI color0…color15, cursor and selection_foreground follow from these
     * keys as Omarchy derives them (see [ThemeColors.resolve]): color0 is the background, color8 muted, color15
     * bright_foreground, and so on.
     */
    fun colors(
        source: ThemeSource,
        dark: Boolean,
    ): LinkedHashMap<String, String> {
        val t = if (dark) DARK else LIGHT
        val bg = source.neutral.tone(t.background)

        /** [palette] at [tone], or further from the background until it has [min] contrast with it. */
        fun readable(
            palette: TonalPalette,
            tone: Double,
            min: Double,
        ): Int {
            var at = tone
            var color = palette.tone(at)
            while (Tone.contrast(color, bg) < min && at in 0.0..100.0) {
                at += if (dark) 1.0 else -1.0
                color = palette.tone(at.coerceIn(0.0, 100.0))
            }
            return color
        }

        fun ansi(
            name: String,
            tone: Double,
            min: Double,
        ) = readable(KeyPalette(harmonize(ANSI_HUES.getValue(name), source.hue), t.ansiChroma), tone, min)
        val out = LinkedHashMap<String, String>()
        fun put(
            key: String,
            argb: Int,
        ) {
            out[key] = Tone.hex(argb)
        }
        out["mode"] = if (dark) "dark" else "light"
        put("accent", readable(source.primary, t.accent, MUTED_CONTRAST))
        put("selection", source.neutralVariant.tone(t.selection))
        put("muted", readable(source.neutralVariant, t.muted, MUTED_CONTRAST))
        put("background", bg)
        put("dark_background", source.neutral.tone(t.darkBackground))
        put("darker_background", source.neutral.tone(t.darkerBackground))
        put("lighter_background", source.neutral.tone(t.lighterBackground))
        put("foreground", readable(source.neutral, t.foreground, TEXT_CONTRAST))
        put("dark_foreground", readable(source.neutralVariant, t.darkForeground, MUTED_CONTRAST))
        put("light_foreground", readable(source.neutral, t.lightForeground, TEXT_CONTRAST))
        put("bright_foreground", readable(source.neutral, t.brightForeground, TEXT_CONTRAST))
        for (name in listOf("red", "yellow", "orange", "green", "cyan", "blue", "magenta")) put(name, ansi(name, t.ansi, MUTED_CONTRAST))
        put("brown", Tone.solve(harmonize(ANSI_HUES.getValue("orange"), source.hue), 0.08, t.brown))
        for (name in listOf("red", "yellow", "green", "cyan", "blue", "magenta")) put("bright_$name", ansi(name, t.brightAnsi, 3.0))
        return out
    }

    /** [colors] as a colors.toml, with a comment saying where it came from: Android's colors if [system], else an image. */
    fun toml(
        colors: Map<String, String>,
        system: Boolean,
    ): String =
        buildString {
            val from = if (system) "Android's colors" else "an image"
            append("# Made by OmaLauncher++ from $from (style › theme › from image). Edit it as you like, but making\n")
            append("# another theme from $from replaces it: copy the folder under another name to keep it.\n\n")
            for ((k, v) in colors) append(k).append(" = \"").append(v).append("\"\n")
        }
}

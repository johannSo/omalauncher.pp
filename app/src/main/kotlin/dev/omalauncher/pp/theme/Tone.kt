package dev.omalauncher.pp.theme

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A color as hue, chroma and tone, the way Material You's HCT describes one, for making themes from an image (see
 * [ThemeGenerator]). Hue and chroma are OKLCH's, which keeps a hue looking like itself from dark to light (a blue
 * doesn't drift to purple as it lightens, as it does in HSL); tone is CIELAB's L*, as in HCT, because L* is a function
 * of luminance alone: two colors' tones then fix their WCAG contrast, whatever their hues, so a palette can promise
 * readable text by picking tones rather than by checking every pair afterwards. Full HCT (CAM16) would add a
 * viewing-conditions model and a solver several times this size for differences no one sees in a terminal.
 *
 * Plain Kotlin on ARGB ints, without Android, so it runs in unit tests.
 */
internal object Tone {
    /** OKLCH of [argb]: lightness (0..1), chroma (0..~0.37) and hue in degrees, 0..360. */
    class Lch(
        val l: Double,
        val c: Double,
        val h: Double,
    )

    fun lch(argb: Int): Lch {
        val lab = oklab(linear(argb shr 16 and 0xff), linear(argb shr 8 and 0xff), linear(argb and 0xff))
        val h = Math.toDegrees(atan2(lab[2], lab[1])).let { if (it < 0) it + 360 else it }
        return Lch(lab[0], hypot(lab[1], lab[2]), h)
    }

    /** CIELAB's L* of [argb], 0 (black) to 100 (white). */
    fun tone(argb: Int): Double = lstar(luminance(argb))

    /** WCAG's relative luminance of [argb]. */
    fun luminance(argb: Int): Double = 0.2126 * linear(argb shr 16 and 0xff) + 0.7152 * linear(argb shr 8 and 0xff) + 0.0722 * linear(argb and 0xff)

    /** WCAG's contrast ratio of two colors, from 1 (the same) to 21 (black on white). */
    fun contrast(
        a: Int,
        b: Int,
    ): Double {
        val ya = luminance(a)
        val yb = luminance(b)
        return (maxOf(ya, yb) + 0.05) / (minOf(ya, yb) + 0.05)
    }

    /**
     * The sRGB color of [hue] at [tone], as close to [chroma] as sRGB allows there: chroma is given up, never tone or
     * hue, as HCT's solver does, so a palette's tones (and with them its contrast) hold for every hue. A saturated
     * yellow, say, only exists light; asked for dark, it comes out a dark olive of the same hue.
     */
    fun solve(
        hue: Double,
        chroma: Double,
        tone: Double,
    ): Int {
        if (tone <= 0.0) return 0xff000000.toInt()
        if (tone >= 100.0) return 0xffffffff.toInt()
        val y = yFromLstar(tone)
        val rad = Math.toRadians(hue)
        val ca = cos(rad)
        val sa = sin(rad)
        if (chroma > 0) {
            val l = at(y, chroma * ca, chroma * sa)
            if (inGamut(l, chroma * ca, chroma * sa)) return argb(l, chroma * ca, chroma * sa)
        }
        // The most chroma that fits: in gamut at 0, out at [chroma].
        var lo = 0.0
        var hi = maxOf(chroma, 0.0)
        repeat(if (chroma > 0) 20 else 0) {
            val mid = (lo + hi) / 2
            if (inGamut(at(y, mid * ca, mid * sa), mid * ca, mid * sa)) lo = mid else hi = mid
        }
        return argb(at(y, lo * ca, lo * sa), lo * ca, lo * sa)
    }

    /** [argb] as `#rrggbb`. */
    fun hex(argb: Int) = "#%06x".format(argb and 0xffffff)

    /** `#rrggbb` as an opaque ARGB int. */
    fun parse(hex: String): Int = (0xff000000 or hex.removePrefix("#").toLong(16)).toInt()

    /** The signed way round from [from] to [to], in degrees, -180..180. */
    fun hueDelta(
        from: Double,
        to: Double,
    ): Double = ((to - from) % 360 + 540) % 360 - 180

    fun hueDistance(
        a: Double,
        b: Double,
    ) = abs(hueDelta(a, b))

    /**
     * OKLab lightness giving luminance [y] at the chroma (a, b): luminance rises with lightness at a fixed chroma
     * (exactly L³ when it's gray), so halving finds it.
     */
    private fun at(
        y: Double,
        a: Double,
        b: Double,
    ): Double {
        var lo = 0.0
        var hi = 1.0
        repeat(40) {
            val mid = (lo + hi) / 2
            val rgb = rgbLinear(mid, a, b)
            if (0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2] < y) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    private fun inGamut(
        l: Double,
        a: Double,
        b: Double,
    ) = rgbLinear(l, a, b).all { it in -1e-4..1.0001 }

    private fun argb(
        l: Double,
        a: Double,
        b: Double,
    ): Int {
        val rgb = rgbLinear(l, a, b)
        val (r, g, bl) = rgb.map { (gamma(it.coerceIn(0.0, 1.0)) * 255).roundToInt() }
        return (0xff shl 24) or (r shl 16) or (g shl 8) or bl
    }

    /** Linear sRGB to OKLab, Björn Ottosson's matrices. */
    internal fun oklab(
        r: Double,
        g: Double,
        b: Double,
    ): DoubleArray {
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    /** OKLab to linear sRGB, unclipped: outside 0..1 is out of gamut. */
    internal fun rgbLinear(
        lightness: Double,
        a: Double,
        b: Double,
    ): DoubleArray {
        val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
    }

    /** OKLab of [argb], for averaging colors where averages look right. */
    internal fun oklab(argb: Int): DoubleArray = oklab(linear(argb shr 16 and 0xff), linear(argb shr 8 and 0xff), linear(argb and 0xff))

    /** An OKLab color back to sRGB, clipped into gamut. */
    internal fun fromOklab(lab: DoubleArray): Int = argb(lab[0], lab[1], lab[2])

    /** OKLCH (as [Lch] gives it) to OKLab's a and b. */
    internal fun ab(
        c: Double,
        h: Double,
    ) = doubleArrayOf(c * cos(h * PI / 180), c * sin(h * PI / 180))

    private val LINEAR = DoubleArray(256) { i -> (i / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) } }

    private fun linear(channel: Int) = LINEAR[channel]

    private fun gamma(v: Double) = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055

    private const val EPSILON = 216.0 / 24389.0
    private const val KAPPA = 24389.0 / 27.0

    private fun lstar(y: Double) = if (y > EPSILON) 116 * cbrt(y) - 16 else y * KAPPA

    private fun yFromLstar(lstar: Double): Double = ((lstar + 16) / 116).let { if (it * it * it > EPSILON) it * it * it else lstar / KAPPA }
}

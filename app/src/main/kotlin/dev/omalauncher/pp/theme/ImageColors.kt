package dev.omalauncher.pp.theme

import kotlin.math.roundToInt

/**
 * An image's main colors, and which of them a theme should be built on: the first half of what matugen (and Material
 * You before it) does with a wallpaper. Quantizing is a weighted k-means in OKLab over the image's distinct colors,
 * where Material Color Utilities runs Wu then WSMeans: the same idea, at the scale of a downscaled wallpaper, in a
 * fraction of the code. Scoring is Material's own (Score.kt there), with chroma measured in OKLCH.
 *
 * Plain Kotlin on ARGB pixels, so the same image always gives the same colors, here and in unit tests.
 */
internal object ImageColors {
    /** One of an image's colors, and how many of its pixels came closest to it. */
    class Cluster(
        val argb: Int,
        val population: Int,
    )

    /** At most this many pixels are read; a bigger image is stepped through, as the caller should have scaled it down anyway. */
    private const val MAX_PIXELS = 1 shl 16

    /** How many colors an image is reduced to; Material's default is 128 before scoring, but a few dozen pick the same seed. */
    private const val COLORS = 24

    private const val ITERATIONS = 12

    /**
     * [pixels] (ARGB, as Bitmap.getPixels gives them) reduced to at most [colors] colors, the most common first.
     * Mostly transparent pixels are skipped: a PNG's transparent area has no color worth a theme.
     */
    fun quantize(
        pixels: IntArray,
        colors: Int = COLORS,
    ): List<Cluster> {
        // First into 32768 bins (5 bits a channel), so k-means runs over a few thousand points rather than every pixel.
        val count = IntArray(1 shl 15)
        val sum = LongArray(3 shl 15)
        val step = maxOf(1, pixels.size / MAX_PIXELS)
        var i = 0
        while (i < pixels.size) {
            val p = pixels[i]
            i += step
            if (p ushr 24 < 128) continue
            val r = p shr 16 and 0xff
            val g = p shr 8 and 0xff
            val b = p and 0xff
            val bin = (r shr 3 shl 10) or (g shr 3 shl 5) or (b shr 3)
            count[bin]++
            sum[bin * 3] += r.toLong()
            sum[bin * 3 + 1] += g.toLong()
            sum[bin * 3 + 2] += b.toLong()
        }
        val bins = count.indices.filter { count[it] > 0 }
        if (bins.isEmpty()) return emptyList()
        val points =
            bins.map { bin ->
                val n = count[bin]
                val rgb = (0..2).map { c -> (sum[bin * 3 + c] / n).toInt() }
                Tone.oklab((0xff shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2])
            }
        val weights = bins.map { count[it].toDouble() }
        val k = minOf(colors, points.size)
        val centers = seedCenters(points, weights, k)
        val assigned = IntArray(points.size)
        repeat(ITERATIONS) {
            for (p in points.indices) assigned[p] = nearest(points[p], centers)
            val acc = Array(k) { DoubleArray(4) }
            for (p in points.indices) {
                val a = acc[assigned[p]]
                val w = weights[p]
                a[0] += points[p][0] * w
                a[1] += points[p][1] * w
                a[2] += points[p][2] * w
                a[3] += w
            }
            // A center that lost every point stays where it was rather than collapsing to black.
            for (c in 0 until k) if (acc[c][3] > 0) centers[c] = doubleArrayOf(acc[c][0] / acc[c][3], acc[c][1] / acc[c][3], acc[c][2] / acc[c][3])
        }
        for (p in points.indices) assigned[p] = nearest(points[p], centers)
        val population = IntArray(k)
        for (p in points.indices) population[assigned[p]] += weights[p].toInt()
        return (0 until k)
            .filter { population[it] > 0 }
            .map { Cluster(Tone.fromOklab(centers[it]), population[it]) }
            .sortedWith(compareByDescending<Cluster> { it.population }.thenBy { it.argb })
    }

    /**
     * k-means++'s starting centers without its dice: the most common color, then each time the color that's both common
     * and furthest from the centers so far. Deterministic, so a wallpaper always makes the same theme.
     */
    private fun seedCenters(
        points: List<DoubleArray>,
        weights: List<Double>,
        k: Int,
    ): Array<DoubleArray> {
        val first = weights.indices.maxBy { weights[it] }
        val centers = ArrayList<DoubleArray>(k).apply { add(points[first].copyOf()) }
        val dist = DoubleArray(points.size) { distance(points[it], centers[0]) }
        while (centers.size < k) {
            val next = points.indices.maxBy { weights[it] * dist[it] }
            if (dist[next] == 0.0) break
            centers.add(points[next].copyOf())
            for (p in points.indices) dist[p] = minOf(dist[p], distance(points[p], centers.last()))
        }
        // Fewer distinct colors than k: the rest start on the first, and stay empty.
        while (centers.size < k) centers.add(centers[0].copyOf())
        return centers.toTypedArray()
    }

    private fun nearest(
        p: DoubleArray,
        centers: Array<DoubleArray>,
    ): Int {
        var best = 0
        var bestD = Double.MAX_VALUE
        for (c in centers.indices) {
            val d = distance(p, centers[c])
            if (d < bestD) {
                bestD = d
                best = c
            }
        }
        return best
    }

    private fun distance(
        a: DoubleArray,
        b: DoubleArray,
    ): Double {
        val dl = a[0] - b[0]
        val da = a[1] - b[1]
        val db = a[2] - b[2]
        return dl * dl + da * da + db * db
    }

    /** Below this OKLCH chroma a color counts as gray: Material's cutoff, about 5 in HCT's chroma. */
    private const val MIN_CHROMA = 0.02

    /** The chroma Material scores best, 48 in HCT's. */
    private const val TARGET_CHROMA = 0.12

    /** OKLCH chroma to HCT's, roughly, so Material's weights apply as they are. */
    private const val HCT_PER_OKLCH = 400.0

    /** Below this share of the image (with its neighbouring hues), a color is an accent of the picture, not its color. */
    private const val MIN_PROPORTION = 0.01

    /**
     * The colors worth building a theme on, best first, at least 15° of hue apart; empty for an image without color
     * (black and white, or nearly), which then gets a gray theme rather than one in a color it doesn't have.
     * Material's scoring: how much of the image is near the color's hue counts most, then a chroma near 48.
     */
    fun seeds(clusters: List<Cluster>): List<Int> {
        val total = clusters.sumOf { it.population }.toDouble()
        if (total == 0.0) return emptyList()
        val lch = clusters.map { Tone.lch(it.argb) }
        val hues = DoubleArray(360)
        clusters.forEachIndexed { i, c -> hues[lch[i].h.roundToInt() % 360] += c.population / total }
        // Each hue counts its neighbours too, -14..15 as in Material.
        val excited = DoubleArray(360) { h -> (h - 14..h + 15).sumOf { hues[(it + 360) % 360] } }
        val scored =
            clusters.indices
                .filter { lch[it].c >= MIN_CHROMA && excited[lch[it].h.roundToInt() % 360] > MIN_PROPORTION }
                .map { i ->
                    val c = lch[i].c
                    val proportion = excited[lch[i].h.roundToInt() % 360] * 100 * 0.7
                    val chroma = (c - TARGET_CHROMA) * HCT_PER_OKLCH * if (c < TARGET_CHROMA) 0.1 else 0.3
                    i to proportion + chroma
                }.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
        val chosen = ArrayList<Int>()
        for ((i, _) in scored) {
            if (chosen.none { Tone.hueDistance(lch[it].h, lch[i].h) < 15 }) chosen.add(i)
        }
        return chosen.map { clusters[it].argb }
    }
}

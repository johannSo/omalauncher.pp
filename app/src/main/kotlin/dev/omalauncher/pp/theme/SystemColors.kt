package dev.omalauncher.pp.theme

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import dev.omalauncher.pp.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/** Android builds its system colors from the primary one. Null while nothing is known yet. */
@MainThread
suspend fun systemColors(context: Context): WallpaperColors? {
    val (choice, saved) =
        withContext(Dispatchers.IO) {
            StyleStore.read(context)[ForkStyle.SYSTEM_COLORS] to ThemeStore.savedWallpaper(context, setOf(WallpaperPlace.Home))
        }
    val theme = themeWallpaperColors(saved.colors)
    if (choice != ForkStyle.COLORS_FROM_WALLPAPER) return theme
    val source = saved.sources.getValue(WallpaperPlace.Home)
    val picture = if (source.animated == null) source.image else stillOf(context, source.animated, source.image) ?: return null
    return picture?.let { withContext(Dispatchers.IO) { pictureColors(it) } } ?: theme
}

private suspend fun stillOf(
    context: Context,
    animated: String,
    behind: File?,
): File? {
    val widgets = (context.applicationContext as App).runtime.widgets
    if (widgets.specs.isEmpty()) return null
    return widgets.wallpapers().firstOrNull { it.file.name == animated }?.let { widgets.wallpaperStill(it) } ?: behind
}

@WorkerThread
private fun pictureColors(file: File): WallpaperColors? {
    val small =
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / PICTURE_SIDE).coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: return null
    return pictureColors(small).also { small.recycle() }
}

private fun pictureColors(picture: Bitmap): WallpaperColors {
    val found = WallpaperColors.fromBitmap(picture)
    val colors = seedFirst(listOfNotNull(found.primaryColor, found.secondaryColor, found.tertiaryColor).map { it.toArgb() }).map(Color::valueOf)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return WallpaperColors(colors[0], colors.getOrNull(1), colors.getOrNull(2))
    return WallpaperColors(colors[0], colors.getOrNull(1), colors.getOrNull(2), found.colorHints)
}

class ReportedColors(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onChange: () -> Unit,
) {
    @Volatile
    var colors: WallpaperColors? = null
        private set

    private var reading: Job? = null

    @MainThread
    fun refresh() {
        reading?.cancel()
        reading =
            scope.launch {
                val next = systemColors(context) ?: colors ?: themeOnly()
                if (next == colors) return@launch
                colors = next
                onChange()
            }
    }

    private suspend fun themeOnly() = withContext(Dispatchers.IO) { themeWallpaperColors(ThemeStore.savedWallpaper(context, emptySet()).colors) }
}

internal fun seedFirst(colors: List<Int>): List<Int> {
    val seed = colors.firstOrNull { !isGrey(it) } ?: return colors
    return listOf(seed) + (colors - seed)
}

internal fun isGrey(argb: Int): Boolean = chroma(argb) < MONET_MIN_CHROMA

/** Android's Cam.getChroma: CAM16 under the viewing conditions Monet uses. */
internal fun chroma(argb: Int): Double {
    val (red, green, blue) = listOf(16, 8, 0).map { linear((argb shr it) and 0xFF) }
    val x = 0.41233895 * red + 0.35762064 * green + 0.18051042 * blue
    val y = 0.2126 * red + 0.7152 * green + 0.0722 * blue
    val z = 0.01932141 * red + 0.11916382 * green + 0.95034478 * blue
    val r = adapted(1.02117770 * (0.401288 * x + 0.650173 * y - 0.051461 * z))
    val g = adapted(0.98630773 * (-0.250268 * x + 1.204414 * y + 0.045854 * z))
    val b = adapted(0.93396051 * (-0.002079 * x + 0.048952 * y + 0.953127 * z))
    val redGreen = (11 * r - 12 * g + b) / 11
    val yellowBlue = (r + g - 2 * b) / 9
    val brightness = (40 * r + 20 * g + b) / 20 * BACKGROUND_INDUCTION
    if (brightness <= 0) return 0.0
    val lightness = (brightness / WHITE_RESPONSE).pow(SURROUND * BASE_EXPONENT)
    val hue = atan2(yellowBlue, redGreen).let { if (it < FIRST_HUE) it + 2 * PI else it }
    val eccentricity = 0.25 * (cos(hue + 2) + 3.8)
    val t = 50_000.0 / 13 * eccentricity * BACKGROUND_INDUCTION * hypot(redGreen, yellowBlue) / ((20 * r + 20 * g + 21 * b) / 20 + 0.305)
    return t.pow(0.9) * (1.64 - 0.29.pow(BACKGROUND)).pow(0.73) * sqrt(lightness)
}

private fun linear(channel: Int): Double {
    val c = channel / 255.0
    return 100 * if (c <= 0.040449936) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

private fun adapted(cone: Double): Double {
    val f = (LUMINANCE * abs(cone) / 100).pow(0.42)
    return sign(cone) * 400 * f / (f + 27.13)
}

private const val PICTURE_SIDE = 256

private const val MONET_MIN_CHROMA = 5.0

private const val BACKGROUND = 0.18418652
private const val BACKGROUND_INDUCTION = 1.01691918
private const val WHITE_RESPONSE = 29.98099719
private const val LUMINANCE = 0.38848145
private const val SURROUND = 0.69
private const val BASE_EXPONENT = 1.90916957
private const val FIRST_HUE = 20.14 * PI / 180

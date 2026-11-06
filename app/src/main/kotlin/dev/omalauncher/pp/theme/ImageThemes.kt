package dev.omalauncher.pp.theme

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.annotation.RequiresApi
import dev.omalauncher.pp.LauncherData
import dev.omalauncher.pp.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

private const val TAG = "image-themes"

/**
 * Themes made from a picture or from Android's own colors, like matugen makes them on Omarchy; [ThemeGenerator] picks
 * the colors. What's made is an ordinary theme of the user's in ~/.config/omarchy/themes ([ThemeGenerator.IMAGE_THEME]
 * or [ThemeGenerator.SYSTEM_THEME]): colors.toml, the picture in backgrounds/, and a light.mode for a light one. So it
 * is applied, rendered into Linux's configs, edited and backed up like any other, and making another replaces it.
 */
class ImageThemes(
    private val context: Context,
    private val store: ThemeStore,
) {
    /** Where a picked image waits until it's made into a theme, or another is picked. In the cache: nothing's lost if Android clears it. */
    private val staging = File(context.cacheDir, "theme-image")

    /**
     * Copies the image Android's picker gave into [staging], as [ThemeStore.addBackground] copies a background: a
     * content Uri may stop working once the picker's grant lapses, and Linux can't read HEIC or GIF, which become JPEG.
     */
    suspend fun stage(uri: Uri): File =
        withContext(Dispatchers.IO) {
            fresh { out -> copyImage(context, uri, out) }
        }

    /**
     * An image in Linux (for the MCP server's theme_from_image), copied into [staging] like a picked one; a format
     * Linux can show but Android can't read fails with [R.string.theme_image_unreadable].
     */
    suspend fun stage(file: File): File =
        withContext(Dispatchers.IO) {
            if (!file.isFile || !decodes(file)) throw ThemeFailure(R.string.theme_image_unreadable)
            fresh { out ->
                val ext = file.extension.lowercase()
                if (ext in listOf("png", "jpg", "jpeg", "webp")) {
                    file.copyTo(out(ext))
                } else {
                    val bmp = BitmapFactory.decodeFile(file.path) ?: throw ThemeFailure(R.string.theme_image_unreadable)
                    out("jpg").also { f -> f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
                }
            }
        }

    /**
     * The phone's wallpaper, copied into [staging]; null when Android won't hand it over. Since Android 8.1 that takes
     * a storage permission this app doesn't ask for (and on 13, one only system apps get), so on most phones it's null
     * and [wallpaperSeed] stands in. Also null with a live wallpaper, which has no image.
     */
    // Asking for the permission would be all-files access for one picture: where Android says no, the color will do.
    @SuppressLint("MissingPermission")
    suspend fun stageWallpaper(): File? =
        withContext(Dispatchers.IO) {
            val fd: ParcelFileDescriptor =
                runCatching { WallpaperManager.getInstance(context).getWallpaperFile(WallpaperManager.FLAG_SYSTEM) }
                    .onFailure { Log.i(TAG, "wallpaper not readable: $it") }
                    .getOrNull() ?: return@withContext null
            runCatching {
                fresh { out ->
                    val raw = out("img")
                    ParcelFileDescriptor.AutoCloseInputStream(fd).use { input -> raw.outputStream().use { input.copyTo(it) } }
                    // Android keeps it without a name: what it is shows in its first bytes.
                    val ext =
                        when (BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(raw.path, it) }.outMimeType) {
                            "image/png" -> "png"
                            "image/jpeg" -> "jpg"
                            "image/webp" -> "webp"
                            else -> return@fresh raw.also { it.delete() }
                        }
                    out(ext).also { raw.renameTo(it) }
                }.takeIf { decodes(it) }
            }.getOrNull()
        }

    /**
     * The main color Android found in its wallpaper, which it gives any app: the theme's color when the image itself
     * can't be read. Null without a wallpaper (or with one of no color, which Android reports as white or black).
     */
    fun wallpaperSeed(): Int? =
        runCatching { WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }
            .getOrNull()

    /** The theme's palettes from [image]'s pixels, read from a copy at most [SAMPLE] pixels across. */
    suspend fun sourceOf(image: File): ThemeSource =
        withContext(Dispatchers.Default) {
            val bitmap = sampled(image) ?: throw ThemeFailure(R.string.theme_image_unreadable)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
            ThemeGenerator.sourceOf(pixels) ?: throw ThemeFailure(R.string.theme_image_unreadable)
        }

    /**
     * Android's Material You palettes (Android 12 and up), the colors its own apps and settings use, taken as they are:
     * system_accent1 for the accent, neutral1 and neutral2 for backgrounds and text. Their shades 0 … 1000 are tones
     * 100 … 0, so a theme made from them has the same contrast as one made from an image.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun systemSource(): ThemeSource {
        fun palette(ids: IntArray) = SampledPalette(SHADES.indices.associate { i -> (100.0 - SHADES[i] / 10.0) to context.getColor(ids[i]) })
        return ThemeSource(
            primary = palette(ACCENT1),
            neutral = palette(NEUTRAL1),
            neutralVariant = palette(NEUTRAL2),
            // The seed, as near as Android shows it: accent1's middle shade.
            hue = Tone.lch(context.getColor(android.R.color.system_accent1_500)).h,
        )
    }

    /**
     * Makes [colors] the theme [ThemeGenerator.IMAGE_THEME] with [image] as its background, or, for [system], the theme
     * [ThemeGenerator.SYSTEM_THEME], and applies it. Replaces the one made before; a theme of the user's that happens to
     * have the name is left alone ([R.string.theme_image_name_taken]).
     */
    suspend fun save(
        colors: Map<String, String>,
        image: File?,
        system: Boolean,
    ) {
        val name = if (system) ThemeGenerator.SYSTEM_THEME else ThemeGenerator.IMAGE_THEME
        val user = LauncherData.userThemesDir(context)
        withContext(Dispatchers.IO) {
            val target = File(user, name)
            if (target.exists() && !File(target, ThemeGenerator.MARKER).exists()) throw ThemeFailure(R.string.theme_image_name_taken)
            val dir = File(user.parentFile, ".theme-generate")
            try {
                LauncherData.deleteTree(dir)
                dir.mkdirs()
                File(dir, "colors.toml").writeText(ThemeGenerator.toml(colors, system))
                File(dir, ThemeGenerator.MARKER).writeText(if (system) "android\n" else "image\n")
                // Omarchy's older marker of a light theme, which some of its scripts still look for besides mode.
                if (colors["mode"] == "light") File(dir, "light.mode").writeText("")
                if (image != null) {
                    // Named for when it was made, so the launcher and Linux don't keep showing the last one by its name.
                    image.copyTo(File(dir, "backgrounds/${name}-${System.currentTimeMillis()}.${image.extension}"))
                } else {
                    writePreview(colors, File(dir, "preview.png"))
                }
                user.mkdirs()
                LauncherData.deleteTree(target)
                if (!dir.renameTo(target)) throw ThemeFailure(R.string.store_theme_cant_move)
            } finally {
                runCatching { LauncherData.deleteTree(dir) }
            }
        }
        store.rescan()
        store.themes.firstOrNull { it.name == name }?.let { store.apply(it) }
    }

    /** A new file in [staging], the one before it deleted: [write] gets a maker of the file by extension. */
    private fun fresh(write: ((String) -> File) -> File): File {
        LauncherData.deleteTree(staging)
        staging.mkdirs()
        return write { ext -> File(staging, "image-${System.currentTimeMillis()}.$ext") }
    }

    /** Whether Android can read [file] as an image, from its header alone. */
    private fun decodes(file: File) = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }.outWidth > 0

    /**
     * [file] at most [SAMPLE] pixels on its longer side: a theme's colors don't need more, and the same image always
     * comes out the same size, so it always makes the same theme.
     */
    private fun sampled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SAMPLE * 2) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = SAMPLE.toFloat() / maxOf(decoded.width, decoded.height)
        if (scale >= 1f) return decoded
        val small = Bitmap.createScaledBitmap(decoded, maxOf(1, (decoded.width * scale).toInt()), maxOf(1, (decoded.height * scale).toInt()), true)
        if (small !== decoded) decoded.recycle()
        return small
    }

    /**
     * A theme without a picture still wants one for the theme menus (and Omarchy's theme switcher in Linux): a window
     * in its colors, with lines of text and the terminal's colors along the bottom.
     */
    private fun writePreview(
        colors: Map<String, String>,
        out: File,
    ) {
        fun color(key: String) = colors[key]?.let(Tone::parse) ?: 0xff808080.toInt()
        val w = 640f
        val h = 400f
        val bitmap = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(color("background"))
        paint.color = color("lighter_background")
        canvas.drawRoundRect(RectF(40f, 40f, w - 40f, h - 110f), 18f, 18f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        paint.color = color("accent")
        canvas.drawRoundRect(RectF(40f, 40f, w - 40f, h - 110f), 18f, 18f, paint)
        paint.style = Paint.Style.FILL
        val lines = listOf("accent" to 0.35f, "foreground" to 0.8f, "foreground" to 0.6f, "dark_foreground" to 0.7f, "muted" to 0.45f)
        lines.forEachIndexed { i, (key, length) ->
            paint.color = color(key)
            val y = 80f + i * 34f
            canvas.drawRoundRect(RectF(76f, y, 76f + (w - 152f) * length, y + 14f), 7f, 7f, paint)
        }
        val swatches = listOf("red", "green", "yellow", "blue", "magenta", "cyan", "orange", "accent")
        val size = (w - 80f) / swatches.size
        swatches.forEachIndexed { i, key ->
            paint.color = color(key)
            canvas.drawRect(40f + i * size, h - 80f, 40f + (i + 1) * size, h - 40f, paint)
        }
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    companion object {
        /** The longest side an image is read at for its colors. */
        private const val SAMPLE = 128

        private val SHADES = intArrayOf(0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)

        @RequiresApi(Build.VERSION_CODES.S)
        private val ACCENT1 =
            intArrayOf(
                android.R.color.system_accent1_0, android.R.color.system_accent1_10, android.R.color.system_accent1_50,
                android.R.color.system_accent1_100, android.R.color.system_accent1_200, android.R.color.system_accent1_300,
                android.R.color.system_accent1_400, android.R.color.system_accent1_500, android.R.color.system_accent1_600,
                android.R.color.system_accent1_700, android.R.color.system_accent1_800, android.R.color.system_accent1_900,
                android.R.color.system_accent1_1000,
            )

        @RequiresApi(Build.VERSION_CODES.S)
        private val NEUTRAL1 =
            intArrayOf(
                android.R.color.system_neutral1_0, android.R.color.system_neutral1_10, android.R.color.system_neutral1_50,
                android.R.color.system_neutral1_100, android.R.color.system_neutral1_200, android.R.color.system_neutral1_300,
                android.R.color.system_neutral1_400, android.R.color.system_neutral1_500, android.R.color.system_neutral1_600,
                android.R.color.system_neutral1_700, android.R.color.system_neutral1_800, android.R.color.system_neutral1_900,
                android.R.color.system_neutral1_1000,
            )

        @RequiresApi(Build.VERSION_CODES.S)
        private val NEUTRAL2 =
            intArrayOf(
                android.R.color.system_neutral2_0, android.R.color.system_neutral2_10, android.R.color.system_neutral2_50,
                android.R.color.system_neutral2_100, android.R.color.system_neutral2_200, android.R.color.system_neutral2_300,
                android.R.color.system_neutral2_400, android.R.color.system_neutral2_500, android.R.color.system_neutral2_600,
                android.R.color.system_neutral2_700, android.R.color.system_neutral2_800, android.R.color.system_neutral2_900,
                android.R.color.system_neutral2_1000,
            )
    }
}

/**
 * Copies the image at [uri] to a file [out] makes for its extension: PNG, WebP and JPEG as they are, anything else
 * (HEIC, GIF), which Linux can't show, re-encoded as JPEG. Throws when it can't be read.
 */
internal fun copyImage(
    context: Context,
    uri: Uri,
    out: (String) -> File,
): File {
    val type = context.contentResolver.getType(uri)
    val ext =
        when (type) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
    val file = out(ext)
    try {
        file.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        if (type in listOf("image/png", "image/webp", "image/jpeg")) {
            input.use { i -> file.outputStream().use { i.copyTo(it) } }
        } else {
            val bmp = input.use(BitmapFactory::decodeStream) ?: error("can't decode $type")
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        }
        return file
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

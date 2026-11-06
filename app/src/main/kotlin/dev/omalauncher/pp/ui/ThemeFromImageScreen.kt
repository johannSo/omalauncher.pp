package dev.omalauncher.pp.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.omalauncher.pp.R
import dev.omalauncher.pp.theme.ThemeColors
import dev.omalauncher.pp.theme.ThemeError
import dev.omalauncher.pp.theme.ThemeFailure
import dev.omalauncher.pp.theme.ThemeGenerator
import dev.omalauncher.pp.theme.ThemeSource
import dev.omalauncher.pp.theme.ThemeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where the theme's colors came from, which decides its name and what the screen says about it. */
private enum class Origin {
    /** A picture from the gallery, a file, or the phone's wallpaper: it's the background too. */
    Image,

    /** The phone's wallpaper's main color, from Android, when the picture itself can't be read. */
    WallpaperColor,

    /** Android's Material You palettes. */
    System,
}

/**
 * A theme from a picture, as matugen makes one on Omarchy: its colors for the launcher and Linux's apps, and the
 * picture as the background (see [ThemeGenerator]). Off the style menu's theme heading. The theme shows here as it
 * will look, dark or light, before it's applied; applying writes it to ~/.config/omarchy/themes and closes the screen
 * on the style menu, where it's the theme picked.
 */
@Composable
fun ThemeFromImageScreen(
    store: ThemeStore,
    onDismiss: () -> Unit,
) {
    val images = store.images
    val scope = rememberCoroutineScope()
    var image by remember { mutableStateOf<File?>(null) }
    var origin by remember { mutableStateOf<Origin?>(null) }
    var source by remember { mutableStateOf<ThemeSource?>(null) }
    // Dark, as most of Omarchy's themes are; the switch is right here.
    var dark by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<ThemeError?>(null) }
    val colors = remember(source, dark) { source?.let { ThemeGenerator.colors(it, dark) } }

    /** Runs [block] with the screen showing it's busy, and what it threw as the error. */
    fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (e: ThemeFailure) {
                error = ThemeError(e.reason)
            } catch (e: Exception) {
                error = ThemeError(null, e.message ?: e.toString())
            } finally {
                busy = false
            }
        }
    }

    fun useImage(stage: suspend () -> File) =
        work {
            val file = stage()
            source = images.sourceOf(file)
            image = file
            origin = Origin.Image
        }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) useImage { images.stage(uri) } }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) useImage { images.stage(uri) } }

    OverlayPanel(stringResource(R.string.theme_image_title), onDismiss, contentWidth = ReadingWidth) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            BasicText(stringResource(R.string.theme_image_intro), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            Heading(R.string.theme_image_source)
            FlowRow {
                BracketAction(stringResource(R.string.theme_image_gallery), Palette.accent) {
                    pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                BracketAction(stringResource(R.string.theme_image_file), Palette.accent) { pickFile.launch(arrayOf("image/*")) }
                // With our live wallpaper, Android's wallpaper is the current theme's background: nothing new in it.
                if (!store.liveWallpaperActive) {
                    BracketAction(stringResource(R.string.theme_image_wallpaper), Palette.accent) {
                        work {
                            val file = images.stageWallpaper()
                            if (file != null) {
                                source = images.sourceOf(file)
                                image = file
                                origin = Origin.Image
                            } else {
                                val seed = images.wallpaperSeed() ?: throw ThemeFailure(R.string.theme_image_no_wallpaper)
                                source = ThemeGenerator.sourceOf(seed)
                                image = null
                                origin = Origin.WallpaperColor
                            }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BracketAction(stringResource(R.string.theme_image_system), Palette.accent) {
                        work {
                            source = images.systemSource()
                            image = null
                            origin = Origin.System
                        }
                    }
                }
            }
            image?.let { SourceImage(it) }
            val note =
                when {
                    busy -> stringResource(R.string.theme_image_working) to Palette.accent
                    error != null -> stringResource(R.string.style_failed, error?.text().orEmpty()) to Palette.red
                    origin == Origin.WallpaperColor -> stringResource(R.string.theme_image_wallpaper_color) to Palette.muted
                    origin == Origin.System -> stringResource(R.string.theme_image_system_note) to Palette.muted
                    origin == null -> stringResource(R.string.theme_image_pick) to Palette.muted
                    else -> null
                }
            note?.let { (text, color) -> BasicText(text, Modifier.padding(top = 8.dp), style = Mono.copy(color = color, fontSize = TextSize.Small)) }
            if (colors != null) {
                Heading(R.string.theme_image_theme)
                StyleOption(R.string.theme_image_mode, listOf(stringResource(R.string.theme_image_dark), stringResource(R.string.theme_image_light)), if (dark) 0 else 1) { dark = it == 0 }
                ColorsPreview(colors)
                val name = if (origin == Origin.System) ThemeGenerator.SYSTEM_THEME else ThemeGenerator.IMAGE_THEME
                OptionHint(stringResource(R.string.theme_image_saved_as, name), Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                    BracketAction(stringResource(R.string.theme_image_apply), if (busy) Palette.muted else Palette.accent) {
                        work {
                            images.save(colors, image, system = origin == Origin.System)
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

/** The picture the theme is made from, as the background will crop it on a landscape screen. */
@Composable
private fun SourceImage(file: File) {
    val bitmap by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decodeSampled(file, 480, 0)?.asImageBitmap() }
    }
    Box(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .frame(2.dp, Palette.border, Palette.surface, radius = 12.dp),
    ) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/**
 * The made theme in its own colors, not the launcher's: a card as the launcher draws its panels (the accent frame
 * on the background, a surface inside), a few terminal lines in its ANSI colors, and its sixteen terminal colors in
 * the order a terminal numbers them.
 */
@Composable
private fun ColorsPreview(colors: Map<String, String>) {
    val all = remember(colors) { ThemeColors.resolve(colors) }
    fun c(key: String) = hexColor(all[key]) ?: Color.Gray
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        OptionLabel(stringResource(R.string.style_preview))
        Column(
            Modifier
                .weight(1f)
                .frame(2.dp, c("accent"), c("background"), radius = 12.dp)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val mono = Mono.copy(color = c("foreground"), fontSize = TextSize.Small)
            BasicText(
                buildAnnotatedString {
                    fun run(
                        text: String,
                        key: String? = null,
                        bold: Boolean = false,
                    ) = withStyle(SpanStyle(color = key?.let(::c) ?: Color.Unspecified, fontWeight = if (bold) FontWeight.Bold else null)) { append(text) }
                    run("~", "green")
                    run(" ❯ ", "blue")
                    run("ls\n")
                    run("Documents", "blue", bold = true)
                    run("  notes.md  ")
                    run("run.sh\n", "green")
                    run("# 0O 1lI {} []\n", "muted")
                    run(" M", "red")
                    run(" greet.py  ", "cyan")
                    run("??", "yellow")
                    run(" todo.txt", "magenta")
                },
                style = mono,
            )
            // The launcher's cards and subtitles: lighter_background, dark_foreground.
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(c("lighter_background"))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                BasicText(stringResource(R.string.theme_image_title), style = mono.copy(color = c("foreground")))
                BasicText("[ ${stringResource(R.string.theme_image_apply)} ]", style = mono.copy(color = c("accent")))
            }
            for (row in 0..1) {
                Row(Modifier.fillMaxWidth().height(16.dp)) {
                    for (i in 0 until 8) Box(Modifier.weight(1f).fillMaxSize().background(c("color${row * 8 + i}")))
                }
            }
        }
    }
}

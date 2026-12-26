package dev.omalauncher.pp.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.pp.R
import dev.omalauncher.pp.Runtime
import dev.omalauncher.pp.theme.ForkStyle
import dev.omalauncher.pp.theme.Palette
import dev.omalauncher.pp.ui.ActionsRow
import dev.omalauncher.pp.ui.BracketAction
import dev.omalauncher.pp.ui.LeftToRight
import dev.omalauncher.pp.ui.Mono
import dev.omalauncher.pp.ui.TextSize
import kotlinx.coroutines.delay

@Composable
internal fun SystemColorsOption(runtime: Runtime) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val choices =
        listOf(
            R.string.style_theme to ForkStyle.COLORS_FROM_THEME,
            R.string.style_wallpaper to ForkStyle.COLORS_FROM_WALLPAPER,
            R.string.style_off to ForkStyle.COLORS_OFF,
        )
    ChoiceOption(R.string.system_colors, choices, ForkStyle.SYSTEM_COLORS, runtime.style)
    val writer = runtime.systemColors
    if (writer.available && !writer.permitted && runtime.style.style[ForkStyle.SYSTEM_COLORS] != ForkStyle.COLORS_OFF) {
        LaunchedEffect(Unit) {
            while (true) {
                writer.checkPermission()
                delay(PERMISSION_CHECK_MS)
            }
        }
        GrantNote(writer.grantCommand)
    }
}

@Composable
private fun GrantNote(command: String) {
    val context = LocalContext.current
    BasicText(
        stringResource(R.string.system_colors_grant),
        Modifier.padding(top = 4.dp),
        style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small),
    )
    ActionsRow(
        Modifier.fillMaxWidth(),
        actions = {
            BracketAction(stringResource(R.string.ssh_copy), Palette.accent) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
            }
        },
    ) {
        LeftToRight { BasicText(command, style = Mono.copy(fontSize = TextSize.Small)) }
    }
}

private const val PERMISSION_CHECK_MS = 1_000L

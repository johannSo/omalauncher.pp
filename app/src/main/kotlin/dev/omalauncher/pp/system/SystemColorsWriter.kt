package dev.omalauncher.pp.system

import android.Manifest
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.edit
import dev.omalauncher.pp.theme.ForkStyle
import dev.omalauncher.pp.theme.LauncherStyle
import dev.omalauncher.pp.theme.SeedSetting
import dev.omalauncher.pp.theme.Style
import dev.omalauncher.pp.theme.ThemeStore
import dev.omalauncher.pp.theme.WallpaperPlace
import dev.omalauncher.pp.theme.WrittenSeed
import dev.omalauncher.pp.theme.systemColors
import dev.omalauncher.pp.widgets.WidgetEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SystemColorsWriter(
    private val context: Context,
    private val themes: ThemeStore,
    private val widgets: WidgetEngine,
    private val scope: CoroutineScope,
) {
    val available = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.declares(Manifest.permission.WRITE_SECURE_SETTINGS)

    val grantCommand = "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    var permitted by mutableStateOf(false)
        private set

    private val settingChanges = MutableStateFlow(0)

    private val prefs by lazy { context.getSharedPreferences("system_colors", Context.MODE_PRIVATE) }

    private val seeds = SeedSetting(monochromeStyle = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

    fun checkPermission() {
        permitted = available && context.hasPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
    }

    fun start() {
        if (!available) return
        checkPermission()
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    settingChanges.update { it + 1 }
                }
            }
        context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(SeedSetting.NAME), false, observer)
        scope.launch {
            combine(snapshotFlow(::inputs), settingChanges, ::Pair).collectLatest {
                delay(SETTLED_MS)
                if (permitted) follow()
            }
        }
    }

    private fun inputs(): List<Any?> {
        val style = LauncherStyle.style
        return listOf(Style.THEME, Style.BACKGROUND, Style.WALLPAPER, ForkStyle.SYSTEM_COLORS).map { style[it] } +
            listOf(themes.current, themes.background, widgets.wallpapers().map { it.file.name to it.stamp }, permitted)
    }

    private suspend fun follow() {
        val off = LauncherStyle.style[ForkStyle.SYSTEM_COLORS] == ForkStyle.COLORS_OFF
        val seed = if (off) null else (systemColors(context) ?: return).primaryColor.toArgb()
        withContext(Dispatchers.IO) {
            runCatching { write(seed) }.onFailure { Log.w("system-colors", "Android refused the system colors", it) }
        }
    }

    @WorkerThread
    private fun write(seed: Int?) {
        val setting = Settings.Secure.getString(context.contentResolver, SeedSetting.NAME)
        val before = WrittenSeed(prefs.getString(SEED, null), prefs.getString(REPLACED, null))
        val shownOnHome = WallpaperPlace.Home in WallpaperPlace.shown(context)
        val change = (if (seed == null) seeds.restored(setting, before, shownOnHome) else seeds.seeded(setting, before, seed, shownOnHome)) ?: return
        remember(change.written)
        if (change.setting == null) return
        try {
            check(Settings.Secure.putString(context.contentResolver, SeedSetting.NAME, change.setting)) { "${SeedSetting.NAME} wasn't written" }
        } catch (e: Exception) {
            remember(before)
            throw e
        }
    }

    @WorkerThread
    private fun remember(written: WrittenSeed) =
        prefs.edit(commit = true) {
            putString(SEED, written.seed)
            putString(REPLACED, written.replaced)
        }

    private companion object {
        const val SETTLED_MS = 1_000L
        const val SEED = "seed"
        const val REPLACED = "replaced"
    }
}

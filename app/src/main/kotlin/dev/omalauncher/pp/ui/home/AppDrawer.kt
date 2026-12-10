package dev.omalauncher.pp.ui.home

import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import dev.omalauncher.pp.widgets.render.WidgetStrip
import dev.omalauncher.pp.widgets.runtime.WidgetInstance
import dev.omalauncher.pp.widgets.lang.Bool
import dev.omalauncher.pp.widgets.lang.Obj
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import dev.omalauncher.pp.R
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.ColorFilter
import dev.omalauncher.pp.apps.AndroidApp
import dev.omalauncher.pp.apps.AndroidShortcut
import dev.omalauncher.pp.AppTweakStore
import dev.omalauncher.pp.Runtime
import dev.omalauncher.pp.apps.spokenLabel
import dev.omalauncher.pp.linux.LinuxApp
import dev.omalauncher.pp.widgets.WidgetSpec
import dev.omalauncher.pp.widgets.runtime.NotificationDots
import dev.omalauncher.pp.ui.ClearTextButton
import dev.omalauncher.pp.ui.EdgeGap
import dev.omalauncher.pp.ui.Icons
import dev.omalauncher.pp.ui.LauncherStyle
import dev.omalauncher.pp.ui.Mono
import dev.omalauncher.pp.ui.Palette
import dev.omalauncher.pp.ui.TextSize
import dev.omalauncher.pp.ui.leavesUpDown
import dev.omalauncher.pp.ui.iconScale
import dev.omalauncher.pp.ui.HomeGap

internal sealed interface AppHit {
    val key: String

    /** The app's own name. */
    val own: String

    /** What it's called everywhere: the name apps.toml gives it, else [own]. The private space's apps keep theirs. */
    val label: String get() = if (privateSpace) own else AppTweakStore.current.label(key, own)

    /** Hidden in apps.toml: kept out of the drawer, the recent apps and search, but for its full name typed. Never the private space's. */
    val hidden: Boolean get() = !privateSpace && AppTweakStore.current.hidden(key)
    val spoken: String get() = label

    val alias: String? get() = own.takeIf { it != label }

    fun paused(runtime: Runtime) = false

    /** In the private space: kept off home, and opening it isn't counted, so it never shows among recent apps. */
    val privateSpace: Boolean get() = false
    val hasDot: Boolean get() = false

    data class Linux(
        val app: LinuxApp,
    ) : AppHit {
        override val key get() = "l:" + app.id
        override val own get() = app.name
    }

    data class Android(
        val app: AndroidApp,
        /** It offers widgets to put on home (only apps in the launcher's own profile): its menu says "widgets". */
        val widgets: Boolean = false,
    ) : AppHit {
        override val key get() = "a:" + app.key
        override val own get() = app.label
        override val spoken get() = spokenLabel(label, app.profile, app.clone, app.privateSpace)
        override val alias get() = profileKind?.let { "$own $it" } ?: own.takeIf { it != label }
        override val privateSpace get() = app.privateSpace

        override val hasDot get() = NotificationDots.has(app.component.packageName, app.profile)

        override fun paused(runtime: Runtime) = runtime.androidApps.paused(app.profile)
    }

    data class Owl(
        val spec: WidgetSpec,
    ) : AppHit {
        override val key get() = "o:" + spec.file.name
        override val own get() = spec.name
    }

    data class Shortcut(
        val shortcut: AndroidShortcut,
    ) : AppHit {
        override val key get() = "s:" + shortcut.key
        override val own get() = shortcut.label
        override val spoken get() = spokenLabel(label, shortcut.profile, shortcut.clone, shortcut.privateSpace)
        override val alias get() = profileKind?.let { "$own $it" } ?: own.takeIf { it != label }
        override val privateSpace get() = shortcut.privateSpace

        override val hasDot get() = NotificationDots.has(shortcut.ref.packageName, shortcut.profile, shortcut.ref.id)

        override fun paused(runtime: Runtime) = runtime.androidApps.paused(shortcut.profile)
    }
}

internal fun allApps(runtime: Runtime): List<AppHit> =
    runtime.widgets.apps().map { AppHit.Owl(it) } + runtime.linuxApps.apps.map { AppHit.Linux(it) } + runtime.androidApps.apps.map { AppHit.Android(it, runtime.appWidgets.offers(it)) } +
        runtime.androidApps.shortcuts.map { AppHit.Shortcut(it) }

/** [allApps] but the ones hidden in apps.toml: what lists of apps show, as the drawer does. */
internal fun shownApps(runtime: Runtime): List<AppHit> = allApps(runtime).filterNot { it.hidden }
internal class AppHandlers(
    val launch: (AppHit) -> Unit,
    val pin: (AppHit) -> Unit,
    val info: (AndroidApp) -> Unit,
    val uninstall: (AndroidApp) -> Unit,
    val remove: (AndroidShortcut) -> Unit,
    val shortcuts: (AndroidApp) -> ShortcutMenu,
    val edit: (WidgetSpec) -> Unit,
    val voice: (WidgetSpec) -> Unit,
    val share: (WidgetSpec) -> Unit,
    val removeOwl: (WidgetSpec) -> Unit,
    /** Lists an Android app's widgets, to put one on home. */
    val widgets: (AndroidApp) -> Unit,
    /** Hides the app from the drawer, the recent apps and search (true), or shows it again. */
    val hide: (AppHit, Boolean) -> Unit = { _, _ -> },
    /** Asks for a name to call the app by. */
    val rename: (AppHit) -> Unit = {},
    /** Sets an Android app's daily limit, in settings › focus. */
    val timer: (AndroidApp) -> Unit = {},
)

/** What `android.drawer` and `android.recent` call its kind. */
internal val AppHit.kind: String
    get() =
        when (this) {
            is AppHit.Android -> "android"
            is AppHit.Linux -> "linux"
            is AppHit.Owl -> "owl"
            is AppHit.Shortcut -> "shortcut"
        }

internal val AppHit.profileKind: String?
    get() =
        when (this) {
            is AppHit.Android -> profileWord(app.profile, app.clone, app.privateSpace)
            is AppHit.Shortcut -> profileWord(shortcut.profile, shortcut.clone, shortcut.privateSpace)
            else -> null
        }

/** As [AppHit.profileKind] words it, for an app in [profile] (as in [AndroidApp.profile]). */
internal fun profileWord(
    profile: Long?,
    clone: Boolean,
    privateSpace: Boolean,
): String? =
    when {
        profile == null -> null
        clone -> "clone"
        privateSpace -> "private"
        else -> "work"
    }

internal fun AppHit.actionWords(voice: Boolean = true): List<String> {
    val tweaks = if (privateSpace) emptyList() else listOf("rename", if (hidden) "unhide" else "hide")
    return when (this) {
        is AppHit.Linux -> listOf("pin") + tweaks
        is AppHit.Owl -> listOfNotNull("pin", "edit", if (voice) "voice" else null, "share") + tweaks + "remove"
        is AppHit.Android -> listOfNotNull(if (app.privateSpace) null else "pin", if (widgets) "widgets" else null) + tweaks + listOfNotNull("info", if (app.privateSpace) null else "timer", if (app.system) null else "uninstall")
        is AppHit.Shortcut -> listOfNotNull(if (shortcut.privateSpace) null else "pin") + tweaks + "remove"
    }
}

/** A word the app's menu doesn't offer does nothing: widgets call this through `appAction(...)`. */
internal fun AppHit.act(
    word: String,
    handlers: AppHandlers,
) {
    if (word !in actionWords()) return
    when (word) {
        "pin" -> handlers.pin(this)
        "info" -> (this as? AppHit.Android)?.let { handlers.info(it.app) }
        "widgets" -> (this as? AppHit.Android)?.let { handlers.widgets(it.app) }
        "timer" -> (this as? AppHit.Android)?.let { handlers.timer(it.app) }
        "uninstall" -> (this as? AppHit.Android)?.let { handlers.uninstall(it.app) }
        "remove" ->
            when (this) {
                is AppHit.Shortcut -> handlers.remove(shortcut)
                is AppHit.Owl -> handlers.removeOwl(spec)
                else -> {}
            }
        "edit" -> (this as? AppHit.Owl)?.let { handlers.edit(it.spec) }
        "voice" -> (this as? AppHit.Owl)?.let { handlers.voice(it.spec) }
        "share" -> (this as? AppHit.Owl)?.let { handlers.share(it.spec) }
        "rename" -> handlers.rename(this)
        "hide", "unhide" -> handlers.hide(this, word == "hide")
    }
}

internal fun AppHit.icons(runtime: Runtime): Pair<ImageBitmap?, ImageBitmap?> =
    when (this) {
        is AppHit.Linux -> runtime.linuxApps.icons[app.id] to runtime.linuxApps.masks[app.id]
        is AppHit.Owl -> runtime.owlIcon(spec, mono = false) to runtime.owlIcon(spec, mono = true)
        is AppHit.Android -> runtime.androidApps.icons[app.key] to runtime.androidApps.masks[app.key]
        is AppHit.Shortcut -> runtime.androidApps.icons[shortcut.key] to runtime.androidApps.masks[shortcut.key]
    }

internal val AppHit.opensAnimated: Boolean
    get() = LauncherStyle.appAnimation && (this is AppHit.Android || this is AppHit.Shortcut)

internal fun AppHit.open(runtime: Runtime) {
    if (!privateSpace) runtime.usage.record(key)
    when (this) {
        is AppHit.Linux -> runtime.launch(app)
        is AppHit.Android -> runtime.androidApps.open(app)
        is AppHit.Shortcut -> runtime.androidApps.open(shortcut)
        is AppHit.Owl -> runtime.openOwlApp(spec.file.name)
    }
}

internal fun appIconOf(
    runtime: Runtime,
    key: String,
    mono: Boolean,
): ImageBitmap? {
    val id = key.substringAfter(':')
    return when (key.substringBefore(':')) {
        "a", "s" -> (if (mono) runtime.androidApps.masks else runtime.androidApps.icons)[id]
        "l" -> (if (mono) runtime.linuxApps.masks else runtime.linuxApps.icons)[id]
        "o" -> runtime.widgets.apps().firstOrNull { it.file.name == id }?.let { runtime.owlIcon(it, mono) }
        else -> null
    }
}

val RecentStripHeight = 56.dp

@Composable
internal fun stripRoom(
    runtime: Runtime,
    vertical: Boolean,
): Dp {
    val px = if (vertical) runtime.widgets.stripWidthPx else runtime.widgets.stripHeightPx
    return if (px >= 0) with(LocalDensity.current) { px.toDp() } else RecentStripHeight
}

@Composable
private fun stripMax(vertical: Boolean): Dp {
    val config = LocalConfiguration.current
    return if (vertical) (config.screenWidthDp / 4).dp else (config.screenHeightDp / 3).dp
}

@Composable
internal fun RecentStrip(
    runtime: Runtime,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    /** Compose's focus search doesn't find home's tiles from the strip. */
    home: FocusRequester? = null,
    side: HomeSide? = null,
) {
    val widgets = runtime.widgets
    LaunchedEffect(widgets, vertical) { widgets.stripVertical = vertical }
    val inst = widgets.stripInstance()
    val turning = ((inst?.androidValue("strip") as? Obj)?.fields?.get("vertical") as? Bool)?.let { it.v != vertical } == true
    if (inst == null || turning) {
        val room = stripRoom(runtime, vertical)
        Spacer(if (vertical) modifier.width(room) else modifier.height(room))
        return
    }
    val focusManager = LocalFocusManager.current
    val inside = remember { booleanArrayOf(false) }
    val (towardHome, direction) =
        when (side) {
            null -> Key.DirectionUp to FocusDirection.Up
            HomeSide.Left -> Key.DirectionRight to FocusDirection.Right
            HomeSide.Right -> Key.DirectionLeft to FocusDirection.Left
        }
    val keys =
        if (home == null) {
            Modifier
        } else {
            Modifier.onFocusChanged { inside[0] = it.hasFocus }.onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || e.key != towardHome) return@onKeyEvent false
                if (!(focusManager.moveFocus(direction) && inside[0])) home.requestFocus()
                true
            }
        }
    key(runtime.usage.settled) {
        WidgetStrip(
            inst,
            vertical,
            modifier
                .then(if (vertical) Modifier.fillMaxHeight() else Modifier.padding(horizontal = EdgeGap).fillMaxWidth())
                .then(if (vertical) Modifier.widthIn(max = stripMax(true)) else Modifier.heightIn(max = stripMax(false)))
                .clipToBounds()
                .onSizeChanged { widgets.stripMeasured(vertical, if (vertical) it.width else it.height) }
                .then(keys),
        )
    }
}

@Composable
internal fun StripPreview(inst: WidgetInstance) {
    Box(
        Modifier.fillMaxSize().background(Palette.background).safeDrawingPadding().padding(bottom = PromptBarHeight + HomeGap + EdgeGap),
        contentAlignment = Alignment.BottomCenter,
    ) {
        WidgetStrip(inst, vertical = false, Modifier.padding(horizontal = EdgeGap).fillMaxWidth())
    }
}

internal fun familiarApps(
    runtime: Runtime,
    limit: Int,
): List<AppHit> = (recentApps(runtime, limit) + shownApps(runtime)).distinctBy { it.key }.take(limit)

internal fun recentApps(
    runtime: Runtime,
    limit: Int,
): List<AppHit> {
    val android = runtime.androidApps
    val owl by lazy { runtime.widgets.apps() }
    val focus = runtime.focus.active?.profile
    return runtime.usage.recent
        .asSequence()
        .mapNotNull { key ->
            val id = key.substringAfter(':')
            when (key.substringBefore(':')) {
                "a" -> android.byKey[id]?.let(AppHit::Android)
                "s" -> android.shortcuts.lastOrNull { it.key == id }?.let(AppHit::Shortcut)
                "l" -> runtime.linuxApps.apps.lastOrNull { it.id == id }?.let(AppHit::Linux)
                "o" -> owl.lastOrNull { it.file.name == id }?.let(AppHit::Owl)
                else -> null
            }
        }.filter { !it.hidden && runtime.focus.allows(it, focus) }
        .take(limit)
        .toList()
}

@Composable
internal fun rememberDrawerPull(
    state: LauncherState,
    onScrollDown: () -> Unit,
): NestedScrollConnection {
    val screenHeight = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    return remember(state, screenHeight) {
        var keyboardDismissed = false
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput || available.y >= 0f || state.drawer.value >= 1f) return Offset.Zero
                state.dragBy(-available.y / screenHeight)
                return Offset(0f, available.y)
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f && !keyboardDismissed) {
                    keyboardDismissed = true
                    onScrollDown()
                }
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                state.dragBy(-available.y / screenHeight)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                keyboardDismissed = false
                if (state.drawer.value >= 1f) return Velocity.Zero
                state.settle(available.y)
                return available
            }
        }
    }
}

@Composable
internal fun SearchField(
    query: String,
    onChange: (String) -> Unit,
    onGo: () -> Unit,
    placeholder: String,
) {
    val style = Mono.copy(fontSize = TextSize.Item)
    BasicTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(Palette.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        modifier =
            Modifier
                .leavesUpDown()
                .fillMaxWidth()
                .clip(LauncherStyle.shape(24.dp))
                .background(Palette.surface)
                .padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        decorationBox = { inner ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(end = 10.dp)) {
                    if (query.isEmpty()) BasicText(placeholder, style = style.copy(color = Palette.muted))
                    inner()
                }
                if (query.isNotEmpty()) ClearTextButton { onChange("") }
            }
        },
    )
}

@Composable
internal fun SettingsButton(
    runtime: Runtime,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(LauncherStyle.shape(22.dp))
            .background(Palette.surface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(Icons.Gear, stringResource(R.string.home_settings), Modifier.size(22.dp), colorFilter = ColorFilter.tint(Palette.accent))
        if ((runtime.updates.pending?.count ?: 0) > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(8.dp)
                    .background(Palette.red, CircleShape),
            )
        }
    }
}

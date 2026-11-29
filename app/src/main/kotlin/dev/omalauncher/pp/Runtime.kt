package dev.omalauncher.pp

import android.app.ActivityManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import dev.omalauncher.pp.jobs.Jobs
import dev.omalauncher.pp.linux.AGENTS
import dev.omalauncher.pp.linux.Agent
import dev.omalauncher.pp.linux.AgentStore
import dev.omalauncher.pp.linux.AudioBridge
import dev.omalauncher.pp.linux.Bootstrap
import dev.omalauncher.pp.linux.EDIT_COMMAND
import dev.omalauncher.pp.linux.FILES_COMMAND
import dev.omalauncher.pp.linux.TERMINAL_COMMAND
import dev.omalauncher.pp.linux.VOICE_COMMAND
import dev.omalauncher.pp.linux.Gpu
import dev.omalauncher.pp.linux.LinuxApp
import dev.omalauncher.pp.linux.LinuxState
import dev.omalauncher.pp.linux.OpenBridge
import dev.omalauncher.pp.linux.ComputerLink
import dev.omalauncher.pp.linux.DeviceSync
import dev.omalauncher.pp.linux.Pacman
import dev.omalauncher.pp.linux.Proot
import dev.omalauncher.pp.linux.Snapshots
import dev.omalauncher.pp.linux.Ssh
import dev.omalauncher.pp.linux.SystemUpdates
import dev.omalauncher.pp.linux.LauncherFont
import dev.omalauncher.pp.linux.TerminalFont
import dev.omalauncher.pp.mcp.McpBridge
import dev.omalauncher.pp.linux.bundledIcons
import dev.omalauncher.pp.linux.defaultApps
import dev.omalauncher.pp.linux.rootFlags
import dev.omalauncher.pp.linux.matches
import dev.omalauncher.pp.linux.run
import dev.omalauncher.pp.linux.shellQuote
import dev.omalauncher.pp.theme.ForkStyle
import dev.omalauncher.pp.theme.Style
import dev.omalauncher.pp.theme.StyleStore
import dev.omalauncher.pp.theme.ThemeStore
import dev.omalauncher.pp.tiles.QuickTiles
import dev.omalauncher.pp.ui.IconLook
import dev.omalauncher.pp.ui.IconPackStore
import dev.omalauncher.pp.ui.home.Gestures
import dev.omalauncher.pp.ui.KeyboardBridge
import dev.omalauncher.pp.ui.settings.SettingsPage
import dev.omalauncher.pp.voice.Speaker
import dev.omalauncher.pp.voice.VoiceSession
import dev.omalauncher.pp.ui.home.TerminalTiles
import dev.omalauncher.pp.ui.terminal.TerminalWindows
import dev.omalauncher.pp.terminal.TerminalLibrary
import dev.omalauncher.pp.ui.WindowManager
import dev.omalauncher.pp.ui.bitmapMask
import dev.omalauncher.pp.ui.Palette
import dev.omalauncher.pp.ui.decodeImageIcon
import dev.omalauncher.pp.ui.decodeSvgIcon
import dev.omalauncher.pp.upgrade.Provisioner
import dev.omalauncher.pp.wayland.AndroidClipboard
import dev.omalauncher.pp.wayland.GuestImages
import dev.omalauncher.pp.wayland.OutputInfo
import dev.omalauncher.pp.wayland.WaylandServer
import dev.omalauncher.pp.wayland.XdgToplevel
import dev.omalauncher.pp.widgets.Shortcut
import dev.omalauncher.pp.widgets.WidgetEngine
import dev.omalauncher.pp.widgets.WidgetSpec
import dev.omalauncher.pp.widgets.app
import dev.omalauncher.pp.widgets.lang.Program
import dev.omalauncher.pp.widgets.runtime.Dictation
import dev.omalauncher.pp.widgets.runtime.PhoneCalendar
import dev.omalauncher.pp.linux.LinuxDns
import dev.omalauncher.pp.linux.PhoneBridge
import dev.omalauncher.pp.widgets.runtime.Location
import dev.omalauncher.pp.widgets.runtime.NotificationDots
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import dev.omalauncher.pp.apps.AndroidAppCatalog
import dev.omalauncher.pp.apps.AppUsage
import dev.omalauncher.pp.apps.androidAppKey
import dev.omalauncher.pp.apps.androidShortcutKey
import dev.omalauncher.pp.linux.LinuxAppCatalog
import dev.omalauncher.pp.storage.LauncherData
import dev.omalauncher.pp.storage.PhoneFolders

/**
 * Process-wide state: the launcher (themes, widgets, Android apps) and the
 * optional Linux system (the rootfs, the Wayland server, the window manager).
 */
class Runtime(
    private val context: Context,
) {
    val proot = Proot(context)
    val wm = WindowManager()
    val server = WaylandServer(proot.waylandSocket.path, wm).also { wm.server = it }
    private val guestImages = GuestImages(context, File(proot.tmpDir, "clipboard"), proot::guestPath)
    val keyboard = KeyboardBridge(wm, guestImages)
    val terminals = TerminalTiles(this)
    val style = StyleStore(context)
    val terminalFont = TerminalFont(proot, style)
    val launcherFont = LauncherFont(proot, style, context.resources).also { it.restore() }
    val gestures = Gestures(context, style)
    val linuxApps = LinuxAppCatalog(context, proot)
    /** The icon packs on the phone; style.toml's icons.pack picks one. */
    val iconPacks = IconPackStore(context)
    val androidApps = AndroidAppCatalog(context, iconPacks)
    val appWidgets = AppWidgetCatalog(context)
    val usage = AppUsage(context)

    /** Apps hidden and renamed, in apps.toml. */
    val appTweaks = AppTweakStore(context, androidApps)

    /** Focus mode and app timers: which apps show and open now; see [dev.omalauncher.pp.focus.Focus]. */
    val focus = dev.omalauncher.pp.focus.Focus(context, androidApps)
    val themes = ThemeStore(context, proot, style, isLinux = { linux }, onConfigChanged = ::syncGuest)
    private val audio = AudioBridge(proot)
    private val openBridge = OpenBridge(context, proot, onOpenFiles = ::openFiles, onOpenVoice = ::openVoice, onEdit = ::edit, onMcp = { mcp.serve(it) })
    private val mcp = McpBridge(context, proot, this)
    val agents: AgentStore =
        AgentStore(proot, text = { id, arg -> context.getString(id, arg) }) {
            syncGuest()
            if (linux) scope.launch(Dispatchers.IO) { mcp.register(agents.installed) }
        }

    /** Linux apps' notifications, from the guest's session bus. */
    val notifications = LinuxNotifications(context, proot, linuxApps, ::focusApp)

    /** Coding agents' sessions in terminals, reported by their hooks: notifications, and widgets' android.agents. */
    val agentStatus = AgentStatus(context, this)
    val pacman = Pacman(context, proot)
    val widgets = WidgetEngine(context, proot, this)

    /** Widgets' speech(...) and android.speech. */
    val dictation = Dictation(context)

    /** The phone's rough location for `omalauncher location`, as widgets' android.location reads it. */
    val location = Location(context)

    /** Widgets' android.calendar, calendar("request") and calendar("open"). */
    val calendar = PhoneCalendar(context)

    /** The phone's folders the user let Linux reach: in Files, and through `omalauncher`. */
    val phoneFolders = PhoneFolders(context)

    /** `omalauncher` in the guest (and `phone`, its old name): location, calendar and AirPods for agents, as far as widgets were allowed them; the phone folders. */
    private val phoneBridge by lazy { PhoneBridge(context, proot, location, calendar, { widgets.airpods }, phoneFolders, { computerLink }, { deviceSync }, scope) }

    /** Computers linked to the phone (the Omarchy plugin): they change its widgets and theme over SSH to the guest. */
    val computerLink: ComputerLink by lazy { ComputerLink(context, proot, widgets, themes, scope, { deviceSync.devices.isNotEmpty() }).also { it.onPauseChanged = { deviceSync.pauseChanged() } } }

    /** The devices this phone follows (another phone): the other half of [computerLink]. */
    val deviceSync: DeviceSync by lazy { DeviceSync(context, proot, { computerLink.phoneId }, { computerLink.paused }, scope) }

    /** The voice screen's replies, in the phone's voice. */
    val speaker = Speaker(context)

    /** A spoken conversation with a coding agent: the voice screen's (VoiceActivity). */
    private val voiceSession = lazy { VoiceSession(context, proot, agents, speaker) }
    val voice by voiceSession

    init {
        // Not started just for this: a Voice that never ran has nothing to stop.
        agents.release = { agent -> voiceSession.isInitialized() && voice.release(agent.bin) }
    }

    /** Snapshots of the rootfs to roll back to; one is taken before each system update. */
    val snapshots: Snapshots =
        Snapshots(context, proot, style, pacman) {
            bootstrap.reloadJournal()
            updates.forget()
        }
    val updates: SystemUpdates = SystemUpdates(proot, pacman, agents, snapshots::beforeUpdate)

    /** A newer launcher: on Google Play in the play build, on GitHub releases in the foss build. */
    val launcherUpdates = LauncherUpdates(context)

    /** Messages from the developer, shown on home. */
    val announcements = dev.omalauncher.pp.net.Announcements(context)

    val gpu = Gpu(context, proot, pacman)

    /** The SSH server into Linux and its local servers on the LAN; settings › linux › ssh. */
    val ssh = Ssh(context, proot, pacman)

    /** The guest's resolv.conf, on the phone's DNS servers while Linux is up. */
    private val dns = LinuxDns(context, proot.rootfs)

    /** The launcher's own provided files (default widgets, their docs); see [Provisioner]. */
    private val launcherFiles = Provisioner(proot.filesDir, LauncherData.LAUNCHER_MANIFEST, listOf(widgets::managed, style::managed, { jobs.managed() }))

    /** Every launcher-provided file in the guest; synced only while Linux is installed. */
    private val provisioner: Provisioner =
        Provisioner(
            proot.filesDir,
            LauncherData.GUEST_MANIFEST,
            listOf(
                { defaultApps(proot.applications) },
                { rootFlags(proot.home) },
                { bundledIcons(context, proot.home) },
                openBridge::managed,
                notifications::managed,
                { phoneBridge.managed() },
                { computerLink.managed() },
                { deviceSync.managed() },
                proot::managed,
                pacman::managed,
                agents::managed,
                agentStatus::managed,
                themes::managed,
                widgets::guestManaged,
                { mcp.managed(openBridge.guestFifo) },
            ),
        )
    val bootstrap = Bootstrap(context, proot, agents, pacman, provisioner)

    /** Scheduled agent jobs; they start the launcher, and with it Linux, when one is due. */
    val jobs = Jobs(context, proot, agents, bootstrap.state, startLauncher = ::start)

    /** Its jobs write files and start the guest; one that fails (storage full) mustn't take the home screen down. */
    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> Log.e(TAG, "background job failed", e) })

    /** What the bar finds besides apps: the drawer lists it as `android.drawer`'s `search`. */
    val search = dev.omalauncher.pp.search.BarSearch(context, this, scope)

    /** The built-in terminal's windows, where style.toml's terminal.built-in has new terminals open in it. */
    val terminalWindows = TerminalWindows(proot, scope)

    /** [start] was called: the launcher is up in this process (a quick settings tile can bind before it is). */
    var started by mutableStateOf(false)
        private set
    private var prepared = false

    private val prefs = LauncherData.prefs(context)

    /**
     * The first-run screen is done: from then on the home screen shows, with
     * or without Linux. Installs from before Linux was optional count as done.
     */
    var launcherReady by mutableStateOf(prefs.getBoolean(SETUP_DONE, false) || bootstrap.wanted)
        private set

    /** Linux is installed and its services run: guest commands (like the update check) can go. */
    var linux by mutableStateOf(false)
        private set

    /** Whether Linux is up: false while it starts, and while it's stopped or not installed. */
    val linuxRunning get() = linux

    /** The Linux install and removal, its stop and start; one at a time. */
    private var linuxJob: Job? = null

    init {
        // Saved, so removing Linux later doesn't bring the first-run screen back.
        if (launcherReady) prefs.edit().putBoolean(SETUP_DONE, true).apply()
        // Android's share sheet lists Linux only while it's installed; ShareInActivity's alias starts off
        scope.launch {
            bootstrap.state.collect { state ->
                when (state) {
                    LinuxState.Installed -> ShareInActivity.listedInShareSheet(context, true)
                    LinuxState.NotInstalled, LinuxState.Removing -> ShareInActivity.listedInShareSheet(context, false)
                    else -> Unit
                }
            }
        }
        themes.loadPalette()
        // An agent or the user edited style.toml; the rest of the style is read where it's drawn.
        style.onExternalChange = { old, new ->
            val changed = new.changed(old)
            if (Style.THEME.key in changed || Style.BACKGROUND.key in changed) scope.launch { themes.followStyle() }
        }
        // foot.ini follows the terminal settings, from the Style menu or the file alike.
        scope.launch {
            snapshotFlow { style.style[Style.TERMINAL_FONT] to style.style[Style.TERMINAL_TEXT] }.drop(1).collect { terminalFont.write() }
        }
        scope.launch {
            snapshotFlow { style.style[Style.FONT] }.drop(1).collect { launcherFont.apply() }
        }
        // The recent strip's and home's pinned apps.
        androidApps.iconsFirst = {
            usage.recent.take(20).filter { it.startsWith("a:") }.mapTo(HashSet()) { it.substringAfter(':') } + widgets.shortcuts.items.mapNotNull(::androidKeyOf)
        }
        // style.toml's [icons]: a new look, the icon pack updated or the theme's color an icon tint names draws every icon again.
        val density = context.resources.displayMetrics.density
        iconPacks.check(style.style[ForkStyle.ICON_PACK])
        androidApps.look = IconLook.of(style.style, density, iconPacks.stamp)
        scope.launch {
            snapshotFlow { style.style[ForkStyle.ICON_PACK] }.drop(1).collect { iconPacks.check(it) }
        }
        scope.launch {
            snapshotFlow { IconLook.of(style.style, density, iconPacks.stamp) }.drop(1).collect { androidApps.restyle(it) }
        }
        androidApps.start()
        appWidgets.start()
        // Ids bound for widgets that never made it on home (the app stopped while one was being added).
        appWidgets.forgetAllBut(widgets.androidWidgets.ids)
        // Omarchy's Super bindings inside Linux windows; the home screen handles its own (see MainActivity).
        keyboard.onShortcut = { code ->
            when (code) {
                KeyEvent.KEYCODE_ENTER -> true.also { terminal(null, "Terminal") }
                KeyEvent.KEYCODE_W -> wm.focused?.let { wm.close(it) } != null
                else -> false
            }
        }
        // A terminal shown again after the text size changed catches up, with foot's own zoom keys.
        wm.created = { window -> if (followsTerminalFont(window.appId)) terminalFont.track(window) }
        wm.focusGained = { window -> wm.zoom(window, terminalFont.catchUp(window)) }
        wm.openAppWindow = { handle ->
            // Recents uses the activity's manifest label, not the task description's; see the aliases in the manifest.
            val window = wm.windowByHandle(handle)
            val name = window?.let { displayName(it.appId, it.title) }
            openWindowTask(name, agentOf(window?.appId.orEmpty(), name), "omarchy://window/$handle")
        }
    }

    /**
     * Opens a window's own task: LinuxWindowActivity, or the alias whose manifest label is [name] (Recents shows that
     * label, not the task description's), at [uri], which says the window.
     */
    private fun openWindowTask(
        name: String?,
        agent: Agent?,
        uri: String,
    ) {
        val activity =
            when (name) {
                "Terminal" -> "TerminalWindow"
                "btop" -> "BtopWindow"
                else -> agent?.windowAlias ?: "LinuxWindowActivity"
            }
        InstantActivity.startInstantly(
            context,
            Intent()
                .setClassName(context, "dev.omalauncher.pp.$activity")
                .setData(Uri.parse(uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
    }

    /** The launcher first (it never waits for Linux), then Linux if it's installed or an install was started. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            withContext(Dispatchers.IO) {
                // A restore the app was killed during finishes before anything reads the rootfs.
                snapshots.recover()
                launcherFiles.sync()
                agents.load()
            }
            // Linux apps are files on disk: listed now for the recent strip, not after Linux has started.
            if (bootstrap.wanted) scope.launch { linuxApps.refresh() } else linuxApps.listed = true
            // Widgets don't wait for the theme: they draw with the palette, which is already loaded, and the
            // wallpaper decode is the slow part of themes.load().
            widgets.start()
            themes.load()
            style.start()
            appTweaks.start()
            jobs.start()
            // On the first-run screen the download is the screen's job, with progress.
            if (launcherReady) scope.launch { themes.ensureRelease() }
            // Shut down, it stays down: no foreground service, nothing started.
            if (bootstrap.wanted && !bootstrap.isOff) runLinux { bootstrap.run() } else bootstrap.run()
        }
    }

    /** The first-run screen is done; the home screen shows from now on, while the rest of the themes download. */
    fun finishWelcome() {
        prefs.edit().putBoolean(SETUP_DONE, true).apply()
        launcherReady = true
        scope.launch { themes.ensureRelease() }
    }

    /** Installs Linux in the background, with [agents]; progress shows in [Bootstrap.state] and the notification. */
    fun installLinux(agents: List<Agent>) = runLinux { bootstrap.install(agents) }

    /** Continues a failed install, or a failed update of an installed system. */
    fun retryLinux() = runLinux { bootstrap.run() }

    /** Stops an install that hasn't completed, running or failed, and deletes what it downloaded and unpacked. */
    fun cancelLinux() {
        val install = linuxJob
        if (!bootstrap.cancel()) return
        linuxJob =
            scope.launch {
                install?.cancel()
                withContext(Dispatchers.IO) { proot.killAll() }
                install?.join()
                bootstrap.remove()
                setService(false)
            }
    }

    /** Runs [work] with the foreground service up, so it goes on outside the app; then starts Linux if it's installed. */
    private fun runLinux(work: suspend () -> Unit) {
        if (linuxJob?.isActive == true) return
        linuxJob = scope.launch { withService(work) }
    }

    private suspend fun withService(work: suspend () -> Unit) {
        setService(true)
        withContext(Dispatchers.IO) {
            if (!prepared) {
                proot.prepare()
                prepared = true
            }
        }
        work()
        if (bootstrap.isInstalled) onLinuxReady() else setService(false)
    }

    /**
     * Shuts Linux down until [startLinux]: its windows, terminals, agents and PulseAudio end, once any pacman
     * job is done. Its files stay; widgets that need Linux turn back into placeholders.
     */
    fun shutDownLinux() {
        if (!linux || linuxJob?.isActive == true) return
        linuxJob =
            scope.launch {
                shuttingDown = true
                linux = false
                widgets.linuxChanged(false)
                audio.stop()
                notifications.stop()
                computerLink.linuxChanged(false)
                deviceSync.linuxChanged(false)
                ssh.linuxStopping()
                bootstrap.shutDown(proot::killAll)
                linuxApps.clear()
                setService(false)
                shuttingDown = false
            }
    }

    /** Waiting for pacman to finish, then ending Linux's processes; see [shutDownLinux]. */
    var shuttingDown by mutableStateOf(false)
        private set

    /** Starts Linux after [shutDownLinux], as the launcher does when it starts. */
    fun startLinux() {
        // Not while a snapshot is taken or restored: a restore swaps the system's folders under a Linux started from a
        // quick settings tile, and starts Linux again itself when it's done.
        if (bootstrap.state.value != LinuxState.Off || linuxJob?.isActive == true || snapshots.busy) return
        starting = true
        runLinux {
            bootstrap.turnOn()
            bootstrap.run()
            starting = false
        }
    }

    /** [startLinux] is preparing proot and the system; Linux is still [LinuxState.Off] meanwhile. */
    var starting by mutableStateOf(false)
        private set

    /**
     * Deletes Linux: its apps, agents, packages and home. Themes, widgets and
     * the home screen stay; widgets that need Linux turn back into placeholders.
     */
    fun removeLinux() {
        val state = bootstrap.state.value
        if ((state != LinuxState.Installed && state != LinuxState.Off) || linuxJob?.isActive == true) return
        linuxJob =
            scope.launch {
                linux = false
                launcherFont.forget()
                widgets.linuxChanged(false)
                audio.stop()
                notifications.stop()
                computerLink.linuxChanged(false)
                deviceSync.linuxChanged(false)
                ssh.linuxStopping(removed = true)
                withContext(Dispatchers.IO) { proot.killAll() }
                bootstrap.remove()
                snapshots.deleteAll()
                withContext(Dispatchers.IO) {
                    updates.forget()
                    agents.load()
                }
                gpu.turnOff()
                linuxApps.clear()
                setService(false)
            }
    }

    /**
     * Rolls Linux back to snapshot [id] ([Snapshots.restore]): shuts it down first, as "shut down" does, and starts
     * it again afterwards if it was running. [withHome] rolls /root and /home back too.
     */
    fun restoreSnapshot(
        id: String,
        withHome: Boolean,
    ) {
        val state = bootstrap.state.value
        if ((state != LinuxState.Installed && state != LinuxState.Off) || linuxJob?.isActive == true || snapshots.busy) return
        snapshots.waitForRestore()
        val running = linux
        if (running) shutDownLinux()
        val shutDown = linuxJob
        scope.launch {
            shutDown?.join()
            // Unless something else (an install, a removal) held Linux meanwhile: then nothing is restored.
            if (bootstrap.state.value == LinuxState.Off) pacman.lock.withLock { snapshots.restore(id, withHome) } else snapshots.waitForRestore(false)
            if (running) startLinux()
        }
    }

    /** The foreground service keeps the process, and with it Linux, alive; only while Linux is installed or installing. */
    private fun setService(on: Boolean) {
        // Android 12+ refuses a foreground service started from the background; the work then goes on without it.
        runCatching { LinuxService.set(context, on) }.onFailure { Log.w(TAG, "cannot start the service", it) }
    }

    /** Guest configs follow the theme and the installed agents; only while there is a guest. */
    private fun syncGuest() {
        if (linux) provisioner.sync()
        agentStatus.syncHooks()
    }

    /** Whether the bridges and the Wayland server are up; they run until the process ends, even if Linux is removed. */
    private var servicesStarted = false

    private suspend fun onLinuxReady() {
        if (linux) return
        if (!servicesStarted) {
            servicesStarted = true
            updateOutput()
            val clipboard = AndroidClipboard(context, guestImages, server::clipboardChanged)
            synchronized(server) { server.selection.system = clipboard }
            context.registerComponentCallbacks(
                object : ComponentCallbacks {
                    override fun onConfigurationChanged(newConfig: Configuration) = updateOutput()

                    @Deprecated("Deprecated in Java")
                    override fun onLowMemory() = Unit
                },
            )
            withContext(Dispatchers.IO) {
                server.start()
                proot.procShim.start()
                openBridge.start()
                phoneBridge.start()
                dns.start()
            }
        } else {
            // Linux installed again: its new home has no foot-font.ini yet.
            terminalFont.write()
        }
        linux = true
        // A font picked from Linux that wasn't remembered at start (or was installed since) loads now.
        scope.launch { launcherFont.apply() }
        // The recent apps strip on home lists Linux apps before the app list is ever opened.
        scope.launch { refreshApps() }
        // Themes picked without Linux are written into the guest now.
        themes.renderGuest()
        withContext(Dispatchers.IO) {
            provisioner.sync()
            audio.start()
            notifications.start()
            synchronized(server) { server.input.setKeymap(proot.keymap.path) }
            agents.load()
            mcp.register(agents.installed)
        }
        widgets.linuxChanged(true)
        agentStatus.start()
        computerLink.linuxChanged(true)
        deviceSync.linuxChanged(true)
        refreshApps()
        withContext(Dispatchers.IO) { updates.load() }
        scope.launch {
            // Update steps that need the network; the home screen doesn't wait for them.
            bootstrap.runBacklog()
            updates.check()
        }
        // Apps render in software until the GPU passed its check on this system build.
        scope.launch { gpu.recheck() }
        ssh.linuxStarted()
    }

    /** Turns GPU acceleration on (installing and checking the driver) or off, for Linux apps started from then on. */
    fun setGpu(on: Boolean) {
        if (!linux) return
        if (on) scope.launch { gpu.turnOn() } else gpu.turnOff()
    }

    /** Checks for updates now, on the runtime's scope: leaving settings doesn't cancel it. */
    fun checkUpdates() {
        if (linux) scope.launch { updates.check(force = true) }
        launcherUpdates.check(force = true)
    }

    /** Runs every pending update (packages and agents); the drawer then lists what changed. */
    fun updateSystem() {
        scope.launch {
            updates.updateAll()
            refreshApps()
        }
    }

    /**
     * Tells Wayland clients the screen's size and scale; they get it again on
     * rotation, a density change or a new Android font size, which also sizes
     * the terminal font.
     */
    private fun updateOutput() {
        val metrics = context.resources.displayMetrics
        val mmPerPx = 25.4f / metrics.xdpi
        val scale = outputScale()
        server.updateOutput(
            OutputInfo(
                metrics.widthPixels,
                metrics.heightPixels,
                scale,
                (metrics.widthPixels * mmPerPx).toInt(),
                (metrics.heightPixels * mmPerPx).toInt(),
            ),
        )
        terminalFont.update(metrics.density, context.resources.configuration.fontScale, scale, metrics.widthPixels)
    }

    /** wl_output scales are integers, so the density rounds down (2.625 -> 2); [TerminalFont] makes up the rest. */
    private fun outputScale() =
        context.resources.displayMetrics.density
            .toInt()
            .coerceIn(1, 4)

    /** Re-runs update steps that failed, e.g. offline; see [Bootstrap.updates]. */
    fun retryUpdates() {
        if (linux) scope.launch { bootstrap.runBacklog() }
    }

    /**
     * Launcher screens showing now: the home screen and Linux windows. Guest
     * helpers that only matter on screen (the /proc stand-ins) pause at zero.
     */
    private var screens = 0

    fun screenStarted() {
        if (screens++ == 0) proot.procShim.setActive(true)
        // Only checks when the last check is hours old; see SystemUpdates.
        if (linux) scope.launch { updates.check() }
    }

    fun screenStopped() {
        screens = (screens - 1).coerceAtLeast(0)
        if (screens == 0) proot.procShim.setActive(false)
    }

    /** Whether every kind of app has been listed once: Android's, Linux's and owl's. Before, a list of them would be missing some. */
    val appsListed get() = androidApps.listed && linuxApps.listed && widgets.loaded

    /** Rescans .desktop entries; see [LinuxAppCatalog.refresh]. */
    suspend fun refreshApps() {
        if (linux) linuxApps.refresh()
    }

    /** A pinned app's icon as the drawer shows it, or its silhouette; null until loaded, or if it has none. */
    fun shortcutIcon(
        shortcut: Shortcut,
        mono: Boolean,
    ): ImageBitmap? {
        androidKeyOf(shortcut)?.let { return if (mono) androidApps.masks[it] else androidApps.icons[it] }
        shortcut.owl?.let { file -> return widgets.specs.app(file)?.let { owlIcon(it, mono) } }
        val id = shortcut.linux?.id ?: return null
        return if (mono) linuxApps.masks[id] else linuxApps.icons[id]
    }

    /**
     * Owl apps' icons and silhouettes, by their SVG (or image) and the accent they were drawn in: a theme change draws
     * them anew, and drops the ones in the accent before once it has.
     */
    private val owlIcons = mutableStateMapOf<Pair<String, Int>, Pair<ImageBitmap, ImageBitmap>>()

    /** Icons drawn, or being drawn, into [owlIcons]; those with nothing to draw stay here and out of it. */
    private val owlIconsAsked = ConcurrentHashMap.newKeySet<Pair<String, Int>>()

    /**
     * An owl app's icon, or its silhouette; null if it has none. An SVG is drawn with `currentColor` in the theme's
     * accent, an asset's image (a PNG) as it is.
     */
    fun owlIcon(
        spec: WidgetSpec,
        mono: Boolean,
    ): ImageBitmap? {
        val program = spec.program ?: return null
        val key = program.iconKey ?: return null
        val accent = Palette.accent.toArgb()
        val drawn =
            owlIcons[key to accent] ?: run {
                // Drawn off the main thread, as Android's icons are: an SVG is slow to draw, and a theme change drew all of them in one frame.
                if (owlIconsAsked.add(key to accent)) {
                    scope.launch {
                        val icon = withContext(Dispatchers.Default) { drawOwlIcon(program, accent) } ?: return@launch
                        owlIcons[key to accent] = icon
                        owlIcons.keys.removeAll { it.first == key && it.second != accent }
                        owlIconsAsked.removeAll { it.first == key && it.second != accent }
                    }
                }
                // Until then, the one drawn in the accent before.
                owlIcons.entries.firstOrNull { it.key.first == key }?.value
            }
        return if (mono) drawn?.second else drawn?.first
    }

    /** Draws [specs]' icons in the accent now, all at once off the main thread: at start, so home and the recent apps have them from the first frame. */
    suspend fun drawOwlIcons(specs: List<WidgetSpec>) {
        val accent = Palette.accent.toArgb()
        val programs = specs.mapNotNull { it.program }.filter { p -> p.iconKey.let { it != null && owlIconsAsked.add(it to accent) } }
        val drawn = withContext(Dispatchers.Default) { programs.map { p -> async { p.iconKey!! to drawOwlIcon(p, accent) } }.awaitAll() }
        for ((key, icon) in drawn) if (icon != null) owlIcons[key to accent] = icon
    }

    private fun drawOwlIcon(
        program: Program,
        accent: Int,
    ): Pair<ImageBitmap, ImageBitmap>? {
        val size = (52 * context.resources.displayMetrics.density).toInt()
        val image = program.iconImage
        val bmp = if (image != null) decodeImageIcon(image, size) else decodeSvgIcon(program.icon!!, size, accent)
        return bmp?.let { it.asImageBitmap() to bitmapMask(it).asImageBitmap() }
    }

    /**
     * A pinned app's name as the drawer shows it, so it follows the phone's language and the app's updates; the name
     * it was pinned with while its app is gone or not listed yet, and for Linux apps. An owl app's follows its file's name.
     * A name apps.toml gives the app goes before any of these.
     */
    fun shortcutLabel(shortcut: Shortcut): String {
        val own =
            androidKeyOf(shortcut)?.let { androidApps.labels[it] }
                ?: shortcut.owl?.let { widgets.specs.app(it)?.name }
                ?: shortcut.label
        val key = shortcut.component?.let { "a:" + androidKeyOf(shortcut) } ?: AppTweaks.drawerKeyOfTile(shortcut.key)
        return key?.let { appTweaks.tweaks.label(it, own) } ?: own
    }

    /** Whether a pinned Android app or shortcut has a notification dot. */
    fun hasDot(shortcut: Shortcut) =
        shortcut.component?.let { NotificationDots.has(it.packageName, shortcut.profile) }
            ?: shortcut.androidShortcut?.let { NotificationDots.has(it.packageName, shortcut.profile, it.id) }
            ?: false

    /** A pinned Android app's or shortcut's key in [androidApps]; null for a Linux app. */
    private fun androidKeyOf(shortcut: Shortcut) =
        shortcut.component?.let { androidApps.pinned(it, shortcut.profile)?.key ?: androidAppKey(it, shortcut.profile) }
            ?: shortcut.androidShortcut?.let { androidShortcutKey(it, shortcut.profile) }

    /** Wayland app_id -> name for windows we started, so their Android tasks get a proper label. */
    private val launchedNames = ConcurrentHashMap<String, String>()

    /** Wayland app_id -> the agent running in it, for sessions not named after their agent ("New app"). */
    private val launchedAgents = ConcurrentHashMap<String, Agent>()

    /** Whether a window's foot takes its size from foot.ini, as its own terminals, plain foot and most tiles do. */
    private fun followsTerminalFont(appId: String) =
        when {
            appId == "foot" -> true
            launchedNames.containsKey(appId) -> !terminalFont.hasOwnSize(appId)
            appId.startsWith(TerminalTiles.APP_ID_PREFIX) -> !terminals.hasOwnFont(appId)
            else -> false
        }

    /**
     * Opens [command] (or a shell) in a terminal named [name]. Each gets its own
     * foot app_id, so Recents shows "Grok" or "btop" rather than one "foot" per window.
     * An [agent] session gets the agent's logo and Recents entry whatever it's named. With style.toml's
     * terminal.built-in it opens in the launcher's own terminal instead, where this build has it.
     */
    fun terminal(
        command: String?,
        name: String,
        agent: Agent? = null,
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            return
        }
        if (builtInTerminal) {
            // An agent's own app-list entry comes without its agent: found by name, as agentOf does for foot windows.
            val runs = agent ?: AGENTS.firstOrNull { it.name == name }
            val window = terminalWindows.add(command, name, runs, terminalFont.sizeOf(command))
            openWindowTask(name, runs, "omarchy://${TerminalWindows.HOST}/${window.id}")
            return
        }
        // Per agent, so a Claude and a Grok "New app" don't share an app_id.
        val slug = if (agent == null || agent.name == name) name else "${agent.bin} $name"
        val appId = "omarchy." + slug.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        launchedNames[appId] = name
        if (agent != null) launchedAgents[appId] = agent
        val args = command?.let { " -e bash -c " + shellQuote(it) }.orEmpty()
        launch("foot --app-id=$appId${terminalFont.optionFor(appId, command)}$args")
    }

    /** Whether new terminals open in the built-in terminal: picked in style.toml, and in this build. */
    private val builtInTerminal get() = style.style[Style.TERMINAL_BUILT_IN] && TerminalLibrary.available

    /** Opens a pinned app from the home screen. A Linux one runs its current desktop entry, which an update may have changed. */
    fun open(shortcut: Shortcut) {
        shortcut.linux?.let { pinned -> launch(linuxApps.apps.firstOrNull { it.id == pinned.id } ?: pinned) }
        shortcut.component?.let { c -> androidApps.pinned(c, shortcut.profile)?.let(androidApps::open) ?: androidApps.open(c, shortcut.profile) }
        shortcut.androidShortcut?.let { androidApps.open(it, shortcut.profile) }
        shortcut.owl?.let(::openOwlApp)
    }

    fun launch(app: LinuxApp) {
        // Our own Files app: open it directly rather than round-tripping through the guest.
        if (app.exec == FILES_COMMAND) return openFiles()
        if (app.exec == EDIT_COMMAND) return edit()
        if (app.exec == VOICE_COMMAND) return openVoice()
        if (app.terminal) return terminal(app.exec, app.name)
        // The Terminal entry runs foot itself (DefaultApps); with the built-in terminal picked it opens that.
        if (app.exec == TERMINAL_COMMAND && builtInTerminal) return terminal(null, app.name)
        // Like an Android icon: an app that already has a window comes back to it. Single-instance
        // apps would otherwise just exit on a second launch, showing nothing. Quickshell apps (App Finder)
        // all share the app_id org.quickshell, so their window title, which is their name, decides.
        wm.appWindows
            .firstOrNull { (it.appId.isNotEmpty() && app.matches(it.appId)) || it.title.equals(app.name, ignoreCase = true) }
            ?.let { if (bringToFront(it)) return }
        launchApp(app.exec)
    }

    /** A Linux notification was tapped: its app's window comes to the front, a terminal app's too, or the app opens. */
    private fun focusApp(app: LinuxApp) {
        wm.appWindows
            .firstOrNull { (it.appId.isNotEmpty() && app.matches(it.appId)) || displayName(it.appId, it.title) == app.name }
            ?.let { if (bringToFront(it)) return }
        launch(app)
    }

    /** Moves [window]'s Android task to the front; false if it has none (yet). */
    fun bringToFront(window: XdgToplevel): Boolean {
        val handle = wm.handleOf(window) ?: return false
        val task =
            context.getSystemService(ActivityManager::class.java).appTasks.firstOrNull {
                runCatching { it.taskInfo?.baseIntent?.data?.lastPathSegment }.getOrNull() == handle
            } ?: return false
        // The task may have gone since it was listed.
        return runCatching { task.moveToFront() }.isSuccess
    }

    /** The name to show for a Linux window: launch name, then .desktop entry, then its title. */
    fun displayName(
        appId: String,
        title: String,
    ): String {
        launchedNames[appId]?.let { return it }
        linuxApps.apps.firstOrNull { it.matches(appId) }?.let { return it.name }
        return title.ifEmpty { appId.ifEmpty { context.getString(R.string.home_linux_window) } }
    }

    /** A Linux window's Recents card label: [name] from [displayName], or the name apps.toml gives its app. */
    fun taskLabel(
        appId: String,
        name: String,
    ) = linuxApps.apps.firstOrNull { it.matches(appId) }?.let { appTweaks.tweaks.label("l:" + it.id, name) } ?: name

    /** The agent running in a Linux window: one started for it, or one named after it. */
    fun agentOf(
        appId: String,
        name: String?,
    ): Agent? = launchedAgents[appId] ?: AGENTS.firstOrNull { it.name == name }

    /** The drawer icon of the app called [name] (an agent's logo, say); null until loaded, or if it has none. */
    fun iconNamed(name: String): ImageBitmap? = linuxApps.apps.firstOrNull { it.name == name }?.let { linuxApps.icons[it.id] }

    /**
     * Opens the settings activity at [page]: settings itself comes back to where it was left, another screen
     * shows on its own (see [SettingsActivity]). [homePage] is where the store puts widgets.
     */
    fun openSettings(
        page: SettingsPage = SettingsPage.Settings,
        homePage: Int? = null,
    ) {
        InstantActivity.startInstantly(context, SettingsActivity.intent(context, page, homePage))
    }

    /** Opens the owl app in file [name] in its own task; nothing if it isn't running (removed, or broken). */
    fun openOwlApp(name: String) {
        if (widgets.isApp(name)) InstantActivity.startInstantly(context, OwlAppActivity.intent(context, name))
    }

    /** Opens the voice screen, a spoken conversation with a coding agent. */
    fun openVoice() {
        InstantActivity.startInstantly(context, Intent(context, VoiceActivity::class.java))
    }

    /** Opens the voice screen to change the owl file [spec]: the agent there hears about it with the first thing said. */
    fun editByVoice(spec: WidgetSpec) {
        InstantActivity.startInstantly(context, VoiceActivity.edit(context, spec.file.name))
    }

    /** Opens the Files app, at [path] (a guest path) if given. */
    fun openFiles(path: String? = null) {
        InstantActivity.startInstantly(context, Intent(context, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_PATH, path))
    }

    /**
     * Opens [path] (a guest path) in the editor, or its start page without one.
     * [done] is the host path of a FIFO that gets a reply once the file is closed (see OpenBridge's shim).
     */
    fun edit(
        path: String? = null,
        done: String? = null,
    ) {
        InstantActivity.startInstantly(context, EditorActivity.intent(context, path, done))
    }

    /**
     * Starts a command inside the guest. Returns at once; [onExit] runs on the launch thread. A debug build logs the
     * command line and its output; a release only the command's name and how many lines it printed, see [LogText].
     */
    fun launch(
        command: String,
        onExit: () -> Unit = {},
    ) = start(command, keepChildren = false, onExit)

    /**
     * Starts an app by its command, as its icon does. Unlike [launch], what the command leaves running when it
     * exits stays: some apps' commands only start the app (see [Proot.process]).
     */
    fun launchApp(command: String) = start(command, keepChildren = true) {}

    private fun start(
        command: String,
        keepChildren: Boolean,
        onExit: () -> Unit,
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            onExit()
            return
        }
        val name = LogText.command(command)
        Log.i(TAG, "launch: $name")
        thread(name = "guest-launch", isDaemon = true) {
            var lines = 0
            val code =
                runCatching {
                    proot.run("exec $command", keepChildren) {
                        lines++
                        if (BuildConfig.DEBUG) Log.i(TAG, "[${command.take(24)}] $it")
                    }
                }.getOrElse { -1 }
            Log.i(TAG, "exited $code: $name, $lines lines of output")
            onExit()
        }
    }

    // Last, after every property it reads: the quick settings tiles follow Linux's state from here on.
    init {
        QuickTiles.watch(context, this)
    }

    companion object {
        private const val TAG = "runtime"
        private const val SETUP_DONE = "setup_done"
    }
}

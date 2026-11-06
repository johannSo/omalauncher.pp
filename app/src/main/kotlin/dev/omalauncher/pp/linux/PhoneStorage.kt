package dev.omalauncher.pp.linux

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.system.Os
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.pp.LauncherData
import java.io.File

private const val TAG = "storage"

/**
 * The phone's own files in Linux (settings › linux › phone storage): its shared storage, where Downloads, DCIM and
 * the rest are, bound at /sdcard, with Termux's ~/storage/downloads, ~/storage/dcim and the like pointing into it.
 * So ffmpeg, yt-dlp, exiftool and the agents work on the photos and downloads that are really there.
 *
 * Off until the user turns it on, and then only while Android lets the launcher at those files: all files access
 * from Android 11 on, the storage permission on Android 10. Each guest command is a proot of its own, so commands
 * started from then on see it, and ones already running (an open terminal, the SSH server) keep what they had.
 */
class PhoneStorage(
    private val context: Context,
    private val proot: Proot,
) {
    private val prefs = LauncherData.prefs(context)

    /** The user turned it on; it only shows in Linux while [granted] too. */
    var wanted by mutableStateOf(prefs.getBoolean(WANTED, false))
        private set

    /** Android lets the launcher read and write the shared storage; checked again by [recheck]. */
    var granted by mutableStateOf(check())
        private set

    /** Linux sees the phone's files: commands started now get /sdcard. */
    val on get() = wanted && granted

    /** The shared storage on the Android side, /storage/emulated/0 for the phone's owner. */
    val root: File get() = Environment.getExternalStorageDirectory()

    init {
        apply()
    }

    /** Whether Android grants it, now: all files access from 11 on, the storage permission before. */
    private fun check(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** As the screen showing it comes back: the user may have allowed it in Android's settings meanwhile. */
    fun recheck() {
        val now = check()
        if (now == granted) return
        granted = now
        apply()
    }

    /** Turns it on; it shows once [granted] too, which [permissionPages] ask for. */
    fun turnOn() {
        wanted = true
        prefs.edit { putBoolean(WANTED, true) }
        granted = check()
        apply()
    }

    fun turnOff() {
        wanted = false
        prefs.edit { putBoolean(WANTED, false) }
        apply()
    }

    /**
     * Android's pages for all files access, to try in turn (11+): the launcher's own switch, then the list of apps,
     * for phones that lack the first. Empty on Android 10, where the storage permission's dialog asks instead.
     */
    fun permissionPages(): List<Intent> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
    }

    /** Binds the storage for the commands started from now on, or stops, and puts ~/storage in step. */
    fun apply() {
        val bound = on && root.isDirectory
        proot.sharedStorage = if (bound) root else null
        runCatching { if (bound) link() else unlink() }.onFailure { Log.w(TAG, "can't update ~/$LINKS", it) }
    }

    /**
     * ~/storage's links into /sdcard, and /sdcard's empty mount point, which proot needs to list it in /. The links
     * are relative (../../sdcard/Download), so on the Android side, where they're read when Linux is removed or a
     * snapshot is taken, they lead to the empty mount point in the rootfs rather than into the phone's files.
     * Something the user put in ~/storage under one of these names stays as it is.
     */
    private fun link() {
        if (!proot.rootfs.isDirectory) return
        File(proot.rootfs, GUEST_MOUNT.removePrefix("/")).mkdirs()
        val dir = File(proot.home, LINKS)
        dir.mkdirs()
        for ((name, target) in FOLDERS) {
            val link = File(dir, name)
            val wanted = linkTarget(target)
            val current = runCatching { Os.readlink(link.path) }.getOrNull()
            if (current == wanted) continue
            // Only a link of ours that pointed elsewhere is replaced; a file, folder or link of the user's isn't.
            if (current != null && !current.startsWith(LINK_PREFIX)) continue
            if (current == null && link.exists()) continue
            if (current != null) link.delete()
            runCatching { Os.symlink(wanted, link.path) }.onFailure { Log.w(TAG, "can't link ~/$LINKS/$name", it) }
        }
    }

    /** Takes ~/storage's links out again, and the folder once nothing else is in it. The mount point can stay. */
    private fun unlink() {
        val dir = File(proot.home, LINKS)
        if (!dir.isDirectory) return
        for ((name, _) in FOLDERS) {
            val link = File(dir, name)
            val current = runCatching { Os.readlink(link.path) }.getOrNull() ?: continue
            if (current.startsWith(LINK_PREFIX)) link.delete()
        }
        if (dir.list()?.isEmpty() == true) dir.delete()
    }

    companion object {
        private const val WANTED = "phone_storage_wanted"

        /** Where Linux sees the shared storage: a path in the guest, which Termux and scripts expect, not Android's. */
        @SuppressLint("SdCardPath")
        const val GUEST_MOUNT = "/sdcard"

        /** The folder of links in the guest's home, as Termux names it. */
        const val LINKS = "storage"

        /** From ~/storage up to /. */
        private const val LINK_PREFIX = "../..$GUEST_MOUNT"

        /** ~/storage's links: their names and the folders of the shared storage they lead to ("" for all of it). */
        val FOLDERS =
            listOf(
                "shared" to "",
                "downloads" to Environment.DIRECTORY_DOWNLOADS,
                "dcim" to Environment.DIRECTORY_DCIM,
                "pictures" to Environment.DIRECTORY_PICTURES,
                "music" to Environment.DIRECTORY_MUSIC,
                "movies" to Environment.DIRECTORY_MOVIES,
                "documents" to Environment.DIRECTORY_DOCUMENTS,
            )

        fun linkTarget(folder: String) = if (folder.isEmpty()) LINK_PREFIX else "$LINK_PREFIX/$folder"
    }
}

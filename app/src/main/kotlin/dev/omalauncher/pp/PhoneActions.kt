package dev.omalauncher.pp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import androidx.core.content.FileProvider
import dev.omalauncher.pp.ui.mimeOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Why a phone action couldn't be done, in words for whoever asked: the command's stderr, or the agent's tool result. */
class PhoneError(
    message: String,
) : Exception(message)

/**
 * What Linux can ask of the phone, for the `android` command ([dev.omalauncher.pp.linux.AndroidBridge]) and the MCP
 * server's phone tools ([dev.omalauncher.pp.mcp.LauncherTools]) alike: the clipboard, notifications, the battery,
 * vibration, the flashlight, speech, media keys, and handing a file or text to Android's apps. Nothing here reads
 * what the user hasn't given the launcher already (no location, contacts or messages). Called on a bridge's thread;
 * what has to be on the main thread goes there.
 */
class PhoneActions(
    private val context: Context,
    private val runtime: Runtime,
) {
    private fun <T> main(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.Main) { block() } }

    /**
     * The clipboard's text. Android lets only the app in front read it (from 10 on), so this works from a Linux window
     * or terminal tile, not from an SSH session while another app shows; and Android 12+ says it was read.
     */
    fun clipboard(): String =
        main {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            if (clip == null) throw PhoneError("Android didn't hand over the clipboard: only the app in front may read it")
            (0 until clip.itemCount).joinToString("\n") { clip.getItemAt(it).coerceToText(context).toString() }
        }

    fun setClipboard(text: String) =
        main { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Linux", text)) }

    /**
     * An Android notification from Linux; [tag] replaces the one posted with the same tag before, so a build can
     * update its own. A tap opens the launcher. Errors if the launcher's notifications are off.
     */
    fun notify(
        title: String?,
        text: String,
        tag: String?,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) throw PhoneError("notifications are off for OmaLauncher++ in Android's settings")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.android_command_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n =
            Notification
                .Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title?.takeIf(String::isNotBlank) ?: "Linux")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        nm.notify(tag?.let { "linux:$it" } ?: "linux:${nextId.getAndIncrement()}", 0, n)
    }

    fun toast(text: String) = main { android.widget.Toast.makeText(context, text.take(500), android.widget.Toast.LENGTH_LONG).show() }

    /** The battery, with Termux:API's termux-battery-status names, so scripts made for it read it too. */
    fun battery(): JSONObject {
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: throw PhoneError("Android didn't say")
        val bm = context.getSystemService(BatteryManager::class.java)
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return JSONObject()
            .put("percentage", if (level < 0) JSONObject.NULL else level * 100 / scale)
            .put("status", batteryStatus(sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)))
            .put("plugged", batteryPlug(sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)))
            .put("health", batteryHealth(sticky.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)))
            .put("temperature", sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
            // µA, negative while discharging on most phones; Integer.MIN_VALUE where it isn't known.
            .put("current", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeIf { it != Int.MIN_VALUE } ?: JSONObject.NULL)
    }

    /** Vibrates for [ms], 1 to [MAX_VIBRATE_MS]. */
    fun vibrate(ms: Long) {
        val vibrator =
            if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
        if (!vibrator.hasVibrator()) throw PhoneError("this phone can't vibrate")
        vibrator.vibrate(VibrationEffect.createOneShot(ms.coerceIn(1, MAX_VIBRATE_MS), VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** The flashlight's state as Android last said, per camera; read by [torch] to toggle it. */
    private val torches = mutableMapOf<String, Boolean>()
    private val torchWatch by lazy {
        context.getSystemService(CameraManager::class.java).registerTorchCallback(
            object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(
                    cameraId: String,
                    enabled: Boolean,
                ) {
                    synchronized(torches) { torches[cameraId] = enabled }
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    /** Turns the flashlight [on], off, or (null) over; returns whether it's on now. No permission needed. */
    fun torch(on: Boolean?): Boolean {
        torchWatch
        val cameras = context.getSystemService(CameraManager::class.java)
        val id =
            cameras.cameraIdList.firstOrNull {
                runCatching { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }.getOrDefault(false)
            } ?: throw PhoneError("this phone has no flashlight")
        // The callback answers right after it's registered; give it a moment the first time.
        if (on == null && synchronized(torches) { id !in torches }) Thread.sleep(150)
        val want = on ?: !synchronized(torches) { torches[id] ?: false }
        try {
            cameras.setTorchMode(id, want)
        } catch (e: Exception) {
            throw PhoneError("the flashlight is busy: ${e.message}")
        }
        synchronized(torches) { torches[id] = want }
        return want
    }

    /** Says [text] with the voice settings' text-to-speech. */
    fun speak(text: String) = main { runtime.speaker.speak(text) }

    /** Presses a media key for the app playing: play, pause, toggle, next, previous or stop. */
    fun media(action: String) {
        val code =
            MEDIA_KEYS[action.lowercase()]
                ?: throw PhoneError("$action: one of ${MEDIA_KEYS.keys.joinToString(", ")}")
        val audio = context.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    /**
     * Opens [target] on the phone: an http(s) URL in the browser, or a file (a guest path) in the app Android picks
     * for its type. Android lets the launcher open apps only while it's in front, so from a Linux window, not over
     * another app.
     */
    fun open(target: String) {
        if (target.startsWith("http://") || target.startsWith("https://")) {
            if (!main { context.openUrl(target) }) throw PhoneError("no browser on the phone")
            return
        }
        val (file, uri) = handOver(target)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(file.name) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(intent, file.name), file.name)
    }

    /** Android's share sheet for the files at [paths] (guest paths) and [text]; one of them at least. */
    fun share(
        paths: List<String>,
        text: String?,
    ) {
        val files = paths.map(::handOver)
        if (files.isEmpty() && text.isNullOrEmpty()) throw PhoneError("nothing to share: give files, or text")
        val intent =
            when (files.size) {
                0 -> Intent(Intent.ACTION_SEND).setType("text/plain")
                1 -> Intent(Intent.ACTION_SEND).setType(mimeOf(files[0].first.name) ?: "*/*").putExtra(Intent.EXTRA_STREAM, files[0].second)
                else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.second }))
            }
        if (!text.isNullOrEmpty()) intent.putExtra(Intent.EXTRA_TEXT, text)
        if (files.isNotEmpty()) {
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser hands the grant on to the app picked only through ClipData.
            intent.clipData = ClipData.newRawUri(null, files[0].second).apply { files.drop(1).forEach { addItem(ClipData.Item(it.second)) } }
        }
        start(Intent.createChooser(intent, null), "share")
    }

    /** The phone, for an agent to know what it's on. */
    fun info(): JSONObject {
        val metrics = context.resources.displayMetrics
        val config = context.resources.configuration
        return JSONObject()
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("android", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("launcher", BuildConfig.VERSION_NAME)
            .put("screen", JSONObject().put("width", metrics.widthPixels).put("height", metrics.heightPixels).put("density", metrics.density.toDouble()))
            .put("dark", (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
            .put("language", Locale.getDefault().toLanguageTag())
            .put("storage", runtime.storage.on)
    }

    /** The guest file at [path] as a content URI Android's apps can read. */
    private fun handOver(path: String): Pair<File, Uri> {
        if (!path.startsWith("/")) throw PhoneError("$path: give an absolute path")
        val file = runtime.proot.guestFile(path) ?: throw PhoneError("$path: not a file Linux can see")
        if (!file.isFile) throw PhoneError("$path: no such file")
        val uri =
            try {
                FileProvider.getUriForFile(context, context.packageName + ".files", file)
            } catch (e: IllegalArgumentException) {
                throw PhoneError("$path: Android's apps can't be handed this file")
            }
        return file to uri
    }

    private fun start(
        intent: Intent,
        what: String,
    ) = main {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            throw PhoneError("no app on the phone opens $what")
        }
    }

    companion object {
        private const val CHANNEL = "android_command"
        private val nextId = AtomicInteger(1)
        const val MAX_VIBRATE_MS = 5_000L

        private val MEDIA_KEYS =
            linkedMapOf(
                "play" to KeyEvent.KEYCODE_MEDIA_PLAY,
                "pause" to KeyEvent.KEYCODE_MEDIA_PAUSE,
                "toggle" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                "next" to KeyEvent.KEYCODE_MEDIA_NEXT,
                "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                "stop" to KeyEvent.KEYCODE_MEDIA_STOP,
            )

        val mediaActions: Set<String> get() = MEDIA_KEYS.keys

        fun batteryStatus(status: Int) =
            when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "CHARGING"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "DISCHARGING"
                BatteryManager.BATTERY_STATUS_FULL -> "FULL"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "NOT_CHARGING"
                else -> "UNKNOWN"
            }

        fun batteryPlug(plugged: Int) =
            when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "PLUGGED_AC"
                BatteryManager.BATTERY_PLUGGED_USB -> "PLUGGED_USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "PLUGGED_WIRELESS"
                // BATTERY_PLUGGED_DOCK, named from Android 14 on.
                8 -> "PLUGGED_DOCK"
                else -> "UNPLUGGED"
            }

        fun batteryHealth(health: Int) =
            when (health) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "GOOD"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "OVERHEAT"
                BatteryManager.BATTERY_HEALTH_DEAD -> "DEAD"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "OVER_VOLTAGE"
                BatteryManager.BATTERY_HEALTH_COLD -> "COLD"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "UNSPECIFIED_FAILURE"
                else -> "UNKNOWN"
            }
    }
}

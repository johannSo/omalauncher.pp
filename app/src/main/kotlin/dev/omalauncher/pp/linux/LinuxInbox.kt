package dev.omalauncher.pp.linux

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "inbox"

/**
 * What another app shared to Linux ([dev.omalauncher.pp.ShareToLinuxActivity]): files as content URIs, and text, a
 * link say, with the subject some apps send along (a page's title).
 */
data class Shared(
    val uris: List<Uri>,
    val text: String?,
    val subject: String?,
)

/**
 * ~/Inbox in Linux, where what's shared from Android lands: copies of the files under the names their apps gave
 * them, a long text as a file of its own. Written from the Android side, so it works while Linux is shut down.
 */
class LinuxInbox(
    private val context: Context,
    private val proot: Proot,
) {
    val dir: File get() = File(proot.home, DIR)

    /**
     * Copies [shared]'s files into the inbox, and its text too when [textToo] (or when it's long, [MAX_INLINE_TEXT]),
     * and returns their guest paths. A file it can't read is left out; IOException when none could be saved.
     * IO thread; a big video takes as long as copying it does.
     */
    fun save(
        shared: Shared,
        textToo: Boolean,
    ): List<String> {
        dir.mkdirs()
        val saved = mutableListOf<String>()
        var failed: Exception? = null
        for (uri in shared.uris) {
            runCatching {
                val (display, mime) = describe(uri)
                val target = File(dir, inboxName(display, extensionOf(mime), stamp()) { File(dir, it).exists() })
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("no stream for $uri")
                try {
                    input.use { from -> target.outputStream().use { from.copyTo(it) } }
                } catch (e: Exception) {
                    target.delete()
                    throw e
                }
                saved += "${Proot.GUEST_HOME}/$DIR/${target.name}"
            }.onFailure {
                Log.w(TAG, "can't save $uri", it)
                failed = it as? Exception
            }
        }
        val text = shared.text?.takeIf(String::isNotBlank)
        if (text != null && (textToo || text.length > MAX_INLINE_TEXT)) {
            val body = listOfNotNull(shared.subject?.takeIf { it.isNotBlank() && !text.contains(it) }, text).joinToString("\n\n")
            val target = File(dir, inboxName(null, "txt", stamp()) { File(dir, it).exists() })
            target.writeText(if (body.endsWith("\n")) body else "$body\n")
            saved += "${Proot.GUEST_HOME}/$DIR/${target.name}"
        }
        if (saved.isEmpty() && failed != null) throw IOException("nothing could be saved", failed)
        return saved
    }

    /** A content URI's file name and type, as the app sharing it gives them; either may be null. */
    private fun describe(uri: Uri): Pair<String?, String?> = displayName(uri) to runCatching { context.contentResolver.getType(uri) }.getOrNull()

    /** The name the sharing app gives [uri]'s file; null if it gives none. IO thread. */
    fun displayName(uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.takeIf { uri.scheme == "file" }

    private fun extensionOf(mime: String?) = mime?.let { if (it == "text/plain") "txt" else MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }

    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())

    companion object {
        /** The inbox in the guest's home. */
        const val DIR = "Inbox"

        /** Shared text up to this long goes in the agent's prompt; longer goes in a file it's pointed at. */
        const val MAX_INLINE_TEXT = 4000

        /**
         * The name a shared file gets in the inbox: [display] as its app named it, made safe (no folders, no dot in
         * front, not too long), or "shared-[stamp]" with [ext], the extension for its type, when it has none; " (2)"
         * and on before the extension when [taken].
         */
        fun inboxName(
            display: String?,
            ext: String?,
            stamp: String,
            taken: (String) -> Boolean,
        ): String {
            val clean =
                display
                    ?.substringAfterLast('/')
                    // Control characters go; what other systems can't have in a name (the file may be copied on) is _.
                    ?.replace(Regex("[\\u0000-\\u001f\\u007f]"), "")
                    ?.replace(Regex("[\\\\:*?\"<>|]"), "_")
                    ?.trim()
                    ?.trimStart('.')
                    ?.takeIf { it.isNotEmpty() }
            val base = clean ?: "shared-$stamp" + (ext?.let { ".$it" } ?: "")
            val dot = base.lastIndexOf('.').takeIf { it > 0 } ?: base.length
            val stem = base.substring(0, dot).take(MAX_NAME)
            val suffix = base.substring(dot).take(16)
            var name = stem + suffix
            var n = 2
            while (taken(name)) name = "$stem ($n)$suffix".also { n++ }
            return name
        }

        private const val MAX_NAME = 120

        /**
         * The prompt for an agent asked about what was shared: what the user asked ([request], or a plain "have a look"
         * without), the guest paths of the files saved, and short text as it is.
         */
        fun prompt(
            request: String,
            files: List<String>,
            text: String?,
        ): String =
            buildString {
                append(request.trim().ifEmpty { "Have a look at what I shared from my phone." })
                if (files.isNotEmpty()) {
                    append("\n\nShared from Android, saved in Linux:")
                    for (file in files) append("\n- ").append(file)
                }
                val inline = text?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_INLINE_TEXT }
                if (inline != null) append("\n\nShared text:\n").append(inline)
            }

        /**
         * The share target is in the share sheet only while Linux is installed, so phones without it aren't offered
         * a place that isn't there.
         */
        fun shareTarget(
            context: Context,
            on: Boolean,
        ) {
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    ComponentName(context, "dev.omalauncher.pp.ShareToLinuxActivity"),
                    if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP,
                )
            }.onFailure { Log.w(TAG, "can't switch the share target", it) }
        }
    }
}

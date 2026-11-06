package dev.omalauncher.pp.linux

import android.system.Os
import android.system.OsConstants
import android.util.Log
import dev.omalauncher.pp.PhoneActions
import dev.omalauncher.pp.PhoneError
import dev.omalauncher.pp.upgrade.Managed
import dev.omalauncher.pp.upgrade.Policy
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

private const val TAG = "android-cmd"

/**
 * `android` in Linux: the phone from the shell, as Termux:API gives it — `android clipboard`, `android notify`,
 * `android battery`, `android open photo.jpg`, `android share`, `android torch` and the rest ([AndroidCommand]),
 * done by [PhoneActions]. Termux:API's simplest commands (termux-clipboard-get, termux-battery-status, …) come along
 * as shims, so scripts made for Termux run here too.
 *
 * Like `omalauncher-mcp` ([dev.omalauncher.pp.mcp.McpBridge]): the shim makes a folder in the runtime dir with the
 * arguments (and the text piped in, when a command takes text and got none) and a FIFO, names the folder on
 * xdg-open's FIFO ([OpenBridge]), and prints what comes back on the FIFO: the exit code, then the output.
 */
class AndroidBridge(
    private val proot: Proot,
    private val actions: () -> PhoneActions,
) {
    /** Answers the request in [dir] (a host path), on a thread of its own; see the shim in [managed]. */
    fun serve(dir: File) {
        // Only the shim's folders: the guest names the path, and it may name anything.
        if (dir.canonicalFile.parentFile != proot.runtimeDir.canonicalFile || !dir.name.startsWith(DIR_PREFIX)) {
            Log.w(TAG, "ignoring request in $dir")
            return
        }
        thread(name = "android-command", isDaemon = true) {
            val out = File(dir, "out")
            if (!runCatching { OsConstants.S_ISFIFO(Os.lstat(out.path).st_mode) }.getOrDefault(false)) {
                Log.w(TAG, "no FIFO in $dir")
                return@thread
            }
            val answer =
                runCatching {
                    val fields = File(dir, "args").readBytes().decodeToString().split('\u0000').dropLast(1)
                    val stdin = File(dir, "stdin").takeIf { it.isFile && it.length() <= MAX_STDIN }?.readText()
                    AndroidCommand.run(actions(), fields.firstOrNull() ?: "/", fields.drop(1), stdin)
                }.getOrElse {
                    Log.w(TAG, "request in $dir failed", it)
                    AndroidCommand.Answer(1, "android: ${it.message ?: it.javaClass.simpleName}")
                }
            runCatching {
                FileOutputStream(out).use { it.write("${answer.code}\n${answer.text.let { t -> if (t.isEmpty() || t.endsWith("\n")) t else "$t\n" }}".toByteArray()) }
            }.onFailure { Log.w(TAG, "can't answer in $dir", it) }
        }
    }

    /** `android` and the Termux:API shims, in /usr/local/bin. */
    fun managed(guestFifo: String): List<Managed> {
        val bin = File(proot.rootfs, "usr/local/bin")
        return listOf(
            Managed.text(File(bin, COMMAND), Policy.Owned, executable = true) { shim(guestFifo) },
        ) + TERMUX.map { (name, body) -> Managed.text(File(bin, name), Policy.Owned, executable = true) { termux(name, body) } }
    }

    private fun shim(guestFifo: String) =
        """
        #!/bin/bash
        # omalauncher: $COMMAND, the phone from Linux (clipboard, notifications, battery, open, share…). The launcher
        # answers through a folder it's told about on xdg-open's FIFO (see AndroidBridge.kt). `$COMMAND help` lists it.
        set -u
        # Whether words follow the options: text to use rather than stdin.
        has_text() {
          while [ ${'$'}# -gt 0 ]; do
            case ${'$'}1 in
              -t | --title | --id) shift 2 ;;
              --) shift; [ ${'$'}# -gt 0 ]; return ;;
              -*) shift ;;
              *) return 0 ;;
            esac
          done
          return 1
        }
        piped=
        case ${'$'}{1:-} in
          notify | toast | say) has_text "${'$'}{@:2}" || piped=1 ;;
          clipboard) [ "${'$'}{2:-}" = set ] && { has_text "${'$'}{@:3}" || piped=1; } ;;
        esac
        dir=${'$'}(mktemp -d ${Proot.GUEST_RUNTIME_DIR}/${DIR_PREFIX}XXXXXX) || exit 1
        trap 'rm -rf "${'$'}dir"' EXIT
        trap 'exit 143' INT TERM HUP
        printf '%s\0' "${'$'}PWD" "${'$'}@" > "${'$'}dir/args" || exit 1
        if [ -n "${'$'}piped" ] && [ ! -t 0 ]; then head -c $MAX_STDIN > "${'$'}dir/stdin"; fi
        mkfifo -m 600 "${'$'}dir/out" || exit 1
        # No FIFO there: the write would make a file of it and the launcher would never answer.
        if [ ! -p $guestFifo ] || ! timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "$PREFIX${'$'}dir"; then
          echo "$COMMAND: the launcher didn't answer; is it running?" >&2
          exit 1
        fi
        {
          read -r code || code=1
          if [ "${'$'}code" = 0 ]; then cat; else cat >&2; fi
        } < "${'$'}dir/out"
        exit "${'$'}{code:-1}"
        """.trimIndent() + "\n"

    private fun termux(
        name: String,
        body: String,
    ) = "#!/bin/bash\n# omalauncher: $name, as Termux:API has it, done by `$COMMAND` (see AndroidBridge.kt)\n$body\n"

    companion object {
        const val COMMAND = "android"

        /** What the shim writes on xdg-open's FIFO, before its folder's guest path. */
        const val PREFIX = "omalauncher-android:"
        private const val DIR_PREFIX = "android."

        /** Text piped in past this is cut off: it's for a clipboard or a notification. */
        private const val MAX_STDIN = 1 shl 20

        /** Termux:API's commands that map onto ours, with their options as far as they mean something here. */
        private val TERMUX =
            listOf(
                "termux-clipboard-get" to "exec $COMMAND clipboard",
                "termux-clipboard-set" to "exec $COMMAND clipboard set \"$@\"",
                "termux-battery-status" to "exec $COMMAND battery",
                "termux-torch" to "exec $COMMAND torch \"$@\"",
                "termux-open-url" to "exec $COMMAND open \"$1\"",
                "termux-open" to
                    """
                    send=; file=
                    while [ $# -gt 0 ]; do
                      case $1 in
                        --send) send=1 ;;
                        --view | --chooser) ;;
                        --content-type) shift ;;
                        *) file=$1 ;;
                      esac
                      shift
                    done
                    [ -n "${'$'}file" ] || { echo "usage: termux-open [--send] file|url" >&2; exit 2; }
                    case ${'$'}file in http://* | https://*) exec $COMMAND open "${'$'}file" ;; esac
                    file=${'$'}(realpath -- "${'$'}file") || exit 1
                    if [ -n "${'$'}send" ]; then exec $COMMAND share "${'$'}file"; else exec $COMMAND open "${'$'}file"; fi
                    """.trimIndent(),
                "termux-vibrate" to
                    """
                    ms=1000
                    while getopts d:f opt; do case ${'$'}opt in d) ms=${'$'}OPTARG ;; esac; done
                    exec $COMMAND vibrate "${'$'}ms"
                    """.trimIndent(),
                "termux-toast" to
                    """
                    while getopts b:c:g:sh opt; do :; done
                    shift $((OPTIND - 1))
                    exec $COMMAND toast "$@"
                    """.trimIndent(),
                "termux-tts-speak" to
                    """
                    while getopts e:l:n:p:r:s:h opt; do :; done
                    shift $((OPTIND - 1))
                    exec $COMMAND say "$@"
                    """.trimIndent(),
            )
    }
}

/** The `android` command's words, read and done ([run]); pure but for [PhoneActions], so [parse] is tested on its own. */
object AndroidCommand {
    /** What the shim prints: [text] on stdout with code 0, on stderr otherwise. */
    data class Answer(
        val code: Int,
        val text: String,
    )

    /** A request, read from the command's words. */
    sealed interface Request {
        data object Help : Request

        data object Clipboard : Request

        data class SetClipboard(
            val text: String,
        ) : Request

        data class Notify(
            val title: String?,
            val text: String,
            val id: String?,
        ) : Request

        data class Toast(
            val text: String,
        ) : Request

        data class Say(
            val text: String,
        ) : Request

        data object Battery : Request

        data object Info : Request

        data class Vibrate(
            val ms: Long,
        ) : Request

        data class Torch(
            val on: Boolean?,
        ) : Request

        data class Media(
            val action: String,
        ) : Request

        data class Open(
            val target: String,
        ) : Request

        data class Share(
            val paths: List<String>,
            val text: String?,
        ) : Request
    }

    /** A request that can't be read: [message] goes to stderr, with exit code 2 as for usage errors. */
    class Usage(
        message: String,
    ) : Exception(message)

    val HELP =
        """
        usage: android COMMAND [ARGS]  (the phone, from Linux; OmaLauncher++)

          clipboard                    print the clipboard's text (Android lets only the app in front read it)
          clipboard set [TEXT]         copy TEXT, or what's piped in
          notify [-t TITLE] [--id ID] [TEXT]
                                       post a notification; the same ID replaces the last one
          toast [TEXT]                 a short message at the bottom of the screen
          say [TEXT]                   speak TEXT with the phone's text-to-speech
          battery                      the battery, as JSON (Termux:API's names)
          info                         the phone: model, Android version, screen, language, as JSON
          vibrate [MS]                 vibrate for MS milliseconds (300; at most ${PhoneActions.MAX_VIBRATE_MS})
          torch [on|off]               the flashlight; without on or off, turns it over
          media ACTION                 ${PhoneActions.mediaActions.joinToString(" | ")} for what's playing
          open FILE|URL                open a file in the phone's app for it, or a link in its browser
          share [--text TEXT] [FILE...]
                                       Android's share sheet for files and text

        termux-clipboard-get, -set, termux-battery-status, termux-open, termux-open-url, termux-torch,
        termux-toast, termux-tts-speak and termux-vibrate work too.
        """.trimIndent()

    /** Reads [args] (after `android`); relative paths are from [cwd], text missing from the words comes from [stdin]. */
    fun parse(
        cwd: String,
        args: List<String>,
        stdin: String?,
    ): Request {
        val command = args.firstOrNull() ?: return Request.Help
        val rest = args.drop(1)
        fun text(words: List<String>): String =
            words.joinToString(" ").ifEmpty { stdin?.trimEnd('\n') ?: "" }.ifEmpty { throw Usage("$command: give the text, or pipe it in") }
        return when (command) {
            "help", "-h", "--help" -> Request.Help
            "clipboard" ->
                when (rest.firstOrNull()) {
                    null, "get" -> Request.Clipboard
                    // echo's newline isn't part of what was meant.
                    "set" -> Request.SetClipboard(rest.drop(1).joinToString(" ").ifEmpty { stdin?.removeSuffix("\n") ?: throw Usage("clipboard set: give the text, or pipe it in") })
                    else -> throw Usage("clipboard: get or set")
                }
            "notify" -> {
                var title: String? = null
                var id: String? = null
                val words = mutableListOf<String>()
                var i = 0
                while (i < rest.size) {
                    val word = rest[i]
                    when {
                        words.isNotEmpty() -> words += word
                        word == "-t" || word == "--title" -> title = rest.getOrNull(++i) ?: throw Usage("notify: $word needs a title")
                        word == "--id" -> id = rest.getOrNull(++i) ?: throw Usage("notify: --id needs an id")
                        word == "--" -> words += rest.drop(i + 1).also { i = rest.size }
                        word.startsWith("-") && word.length > 1 -> throw Usage("notify: unknown option $word")
                        else -> words += word
                    }
                    i++
                }
                Request.Notify(title, text(words), id)
            }
            "toast" -> Request.Toast(text(rest))
            "say", "tts", "speak" -> Request.Say(text(rest))
            "battery" -> Request.Battery
            "info" -> Request.Info
            "vibrate" -> Request.Vibrate(rest.firstOrNull()?.let { it.toLongOrNull()?.takeIf { ms -> ms > 0 } ?: throw Usage("vibrate: milliseconds, like 300") } ?: 300)
            "torch", "flashlight" ->
                Request.Torch(
                    when (rest.firstOrNull()) {
                        null, "toggle" -> null
                        "on" -> true
                        "off" -> false
                        else -> throw Usage("torch: on, off, or nothing to turn it over")
                    },
                )
            "media" -> Request.Media(rest.firstOrNull() ?: throw Usage("media: ${PhoneActions.mediaActions.joinToString(", ")}"))
            "open" -> {
                val target = rest.singleOrNull() ?: throw Usage("open: one file or URL")
                Request.Open(if (target.startsWith("http://") || target.startsWith("https://")) target else absolute(cwd, target))
            }
            "share" -> {
                var text: String? = null
                val paths = mutableListOf<String>()
                var i = 0
                while (i < rest.size) {
                    if (rest[i] == "--text") text = rest.getOrNull(++i) ?: throw Usage("share: --text needs the text") else paths += absolute(cwd, rest[i])
                    i++
                }
                if (paths.isEmpty() && text == null) throw Usage("share: give files, or --text")
                Request.Share(paths, text)
            }
            else -> throw Usage("$command: no such command; android help lists them")
        }
    }

    /** [path] from [cwd], with `.` and `..` taken out as the shell would; the guest's links are followed later. */
    fun absolute(
        cwd: String,
        path: String,
    ): String {
        val parts = ArrayDeque<String>()
        for (part in (if (path.startsWith("/")) path else "$cwd/$path").split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts += part
            }
        }
        return "/" + parts.joinToString("/")
    }

    fun run(
        actions: PhoneActions,
        cwd: String,
        args: List<String>,
        stdin: String?,
    ): Answer {
        val request =
            try {
                parse(cwd, args, stdin)
            } catch (e: Usage) {
                return Answer(2, "android ${e.message}")
            }
        return try {
            Answer(0, perform(actions, request))
        } catch (e: PhoneError) {
            Answer(1, "android: ${e.message}")
        }
    }

    private fun perform(
        actions: PhoneActions,
        request: Request,
    ): String =
        when (request) {
            Request.Help -> HELP
            Request.Clipboard -> actions.clipboard()
            is Request.SetClipboard -> "".also { actions.setClipboard(request.text) }
            is Request.Notify -> "".also { actions.notify(request.title, request.text, request.id) }
            is Request.Toast -> "".also { actions.toast(request.text) }
            is Request.Say -> "".also { actions.speak(request.text) }
            Request.Battery -> actions.battery().toString(2)
            Request.Info -> actions.info().toString(2)
            is Request.Vibrate -> "".also { actions.vibrate(request.ms) }
            is Request.Torch -> if (actions.torch(request.on)) "on" else "off"
            is Request.Media -> "".also { actions.media(request.action) }
            is Request.Open -> "".also { actions.open(request.target) }
            is Request.Share -> "".also { actions.share(request.paths, request.text) }
        }
}

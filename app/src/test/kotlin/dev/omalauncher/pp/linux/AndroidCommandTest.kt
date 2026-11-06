package dev.omalauncher.pp.linux

import dev.omalauncher.pp.linux.AndroidCommand.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidCommandTest {
    private fun parse(
        vararg args: String,
        stdin: String? = null,
        cwd: String = "/root/src",
    ) = AndroidCommand.parse(cwd, args.toList(), stdin)

    @Test fun noWordsIsHelp() {
        assertEquals(Request.Help, parse())
        assertEquals(Request.Help, parse("--help"))
    }

    @Test fun clipboard() {
        assertEquals(Request.Clipboard, parse("clipboard"))
        assertEquals(Request.Clipboard, parse("clipboard", "get"))
        assertEquals(Request.SetClipboard("two words"), parse("clipboard", "set", "two", "words"))
        // echo's newline isn't copied, other whitespace is.
        assertEquals(Request.SetClipboard("  piped\n"), parse("clipboard", "set", stdin = "  piped\n\n"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("clipboard", "set") }
        assertThrows(AndroidCommand.Usage::class.java) { parse("clipboard", "paste") }
    }

    @Test fun notifyTakesTitleAndIdBeforeTheText() {
        assertEquals(Request.Notify("Build", "done in 3 s", "make"), parse("notify", "-t", "Build", "--id", "make", "done", "in", "3", "s"))
        assertEquals(Request.Notify(null, "from stdin", null), parse("notify", stdin = "from stdin\n"))
        // After the text, words that look like options are text.
        assertEquals(Request.Notify(null, "x -t y", null), parse("notify", "x", "-t", "y"))
        assertEquals(Request.Notify(null, "-starts with a dash", null), parse("notify", "--", "-starts", "with", "a", "dash"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("notify", "-t") }
        assertThrows(AndroidCommand.Usage::class.java) { parse("notify", "-x", "hi") }
        assertThrows(AndroidCommand.Usage::class.java) { parse("notify", "-t", "only a title") }
    }

    @Test fun vibrateAndTorch() {
        assertEquals(Request.Vibrate(300), parse("vibrate"))
        assertEquals(Request.Vibrate(50), parse("vibrate", "50"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("vibrate", "-5") }
        assertEquals(Request.Torch(null), parse("torch"))
        assertEquals(Request.Torch(true), parse("torch", "on"))
        assertEquals(Request.Torch(false), parse("flashlight", "off"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("torch", "bright") }
    }

    @Test fun pathsAreMadeAbsoluteFromTheShellsFolder() {
        assertEquals(Request.Open("/root/src/out/report.pdf"), parse("open", "out/report.pdf"))
        assertEquals(Request.Open("/root/report.pdf"), parse("open", "../report.pdf"))
        assertEquals(Request.Open("/etc/hosts"), parse("open", "/etc/./hosts"))
        assertEquals(Request.Open("https://example.com/a b"), parse("open", "https://example.com/a b"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("open", "a", "b") }
        assertEquals(Request.Share(listOf("/root/src/a.png", "/b.txt"), "look"), parse("share", "a.png", "--text", "look", "/b.txt"))
        assertThrows(AndroidCommand.Usage::class.java) { parse("share") }
    }

    @Test fun absoluteStopsAtTheRoot() {
        assertEquals("/", AndroidCommand.absolute("/", "../.."))
        assertEquals("/a", AndroidCommand.absolute("/root", "../../a"))
    }

    @Test fun unknownCommandIsAUsageError() {
        assertThrows(AndroidCommand.Usage::class.java) { parse("sms", "send") }
    }
}

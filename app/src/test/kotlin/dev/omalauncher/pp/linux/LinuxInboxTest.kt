package dev.omalauncher.pp.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxInboxTest {
    private fun name(
        display: String?,
        ext: String? = null,
        taken: Set<String> = emptySet(),
    ) = LinuxInbox.inboxName(display, ext, "20261107-120000") { it in taken }

    @Test fun keepsTheNameTheAppGave() {
        assertEquals("IMG_2041.jpg", name("IMG_2041.jpg", "jpg"))
    }

    @Test fun noNameGetsAStampAndTheTypesExtension() {
        assertEquals("shared-20261107-120000.png", name(null, "png"))
        assertEquals("shared-20261107-120000", name(null))
        assertEquals("shared-20261107-120000.txt", name("   ", "txt"))
    }

    @Test fun unsafeNamesAreMadeSafe() {
        assertEquals("passwd", name("../../etc/passwd"))
        assertEquals("bashrc", name(".bashrc"))
        assertEquals("a_b_.txt", name("a:b?.txt"))
        assertEquals("x.png", name("x.png\u0000"))
    }

    @Test fun takenNamesGetANumberBeforeTheExtension() {
        assertEquals("scan (2).pdf", name("scan.pdf", taken = setOf("scan.pdf")))
        assertEquals("scan (3).pdf", name("scan.pdf", taken = setOf("scan.pdf", "scan (2).pdf")))
        assertEquals("notes (2)", name("notes", taken = setOf("notes")))
    }

    @Test fun longNamesAreCut() {
        val long = name("a".repeat(500) + ".mp4")
        assertTrue(long.length <= 140)
        assertTrue(long.endsWith(".mp4"))
    }

    @Test fun promptListsFilesAndShortText() {
        val p = LinuxInbox.prompt("make this smaller", listOf("/root/Inbox/a.png"), "https://example.com")
        assertEquals("make this smaller\n\nShared from Android, saved in Linux:\n- /root/Inbox/a.png\n\nShared text:\nhttps://example.com", p)
    }

    @Test fun promptWithoutARequestStillAsks() {
        assertTrue(LinuxInbox.prompt("  ", emptyList(), "hi").startsWith("Have a look"))
    }

    @Test fun longTextIsLeftToItsFile() {
        val p = LinuxInbox.prompt("sum up", listOf("/root/Inbox/shared.txt"), "x".repeat(LinuxInbox.MAX_INLINE_TEXT + 1))
        assertFalse(p.contains("Shared text"))
    }
}

package dev.omalauncher.upgrade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

class ManagedFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val base get() = tmp.root
    private val files get() = ManagedFiles(base, File(base, "managed.json"))

    private fun seeded(
        name: String,
        text: String,
    ) = Managed.text(File(base, name), Policy.Seeded) { text }

    private fun owned(
        name: String,
        text: String,
    ) = Managed.text(File(base, name), Policy.Owned) { text }

    private fun read(name: String) = File(base, name).readText()

    @Test fun writesNewFiles() {
        files.sync(listOf(seeded("a.conf", "v1"), owned("bin/shim", "#!/bin/sh")))
        assertEquals("v1", read("a.conf"))
        assertEquals("#!/bin/sh", read("bin/shim"))
    }

    @Test fun updatesUneditedDefaults() {
        files.sync(listOf(seeded("a.conf", "v1")))
        files.sync(listOf(seeded("a.conf", "v2")))
        assertEquals("v2", read("a.conf"))
    }

    @Test fun keepsEditedDefaults() {
        files.sync(listOf(seeded("a.conf", "v1")))
        File(base, "a.conf").writeText("mine")
        files.sync(listOf(seeded("a.conf", "v2")))
        assertEquals("mine", read("a.conf"))
        files.sync(listOf(seeded("a.conf", "v3")))
        assertEquals("mine", read("a.conf"))
    }

    @Test fun neverAdoptsFilesThatWereThereFirst() {
        File(base, "a.conf").writeText("theirs")
        files.sync(listOf(seeded("a.conf", "v1")))
        files.sync(listOf(seeded("a.conf", "v2")))
        assertEquals("theirs", read("a.conf"))
    }

    @Test fun doesNotBringBackDeletedDefaults() {
        files.sync(listOf(seeded("a.conf", "v1")))
        File(base, "a.conf").delete()
        files.sync(listOf(seeded("a.conf", "v2")))
        assertFalse(File(base, "a.conf").exists())
    }

    @Test fun alwaysRewritesOwnedFiles() {
        files.sync(listOf(owned("shim", "v1")))
        File(base, "shim").writeText("broken")
        files.sync(listOf(owned("shim", "v2")))
        assertEquals("v2", read("shim"))
    }

    @Test fun removesDroppedFilesUnlessEdited() {
        files.sync(listOf(seeded("old.desktop", "x"), seeded("edited.desktop", "y"), seeded("kept.desktop", "z")))
        File(base, "edited.desktop").writeText("mine")
        files.sync(listOf(seeded("kept.desktop", "z")))
        assertFalse(File(base, "old.desktop").exists())
        assertEquals("mine", read("edited.desktop"))
        assertEquals("z", read("kept.desktop"))
    }

    @Test fun forgetAllStartsOver() {
        files.sync(listOf(seeded("a.conf", "v1")))
        files.forgetAll()
        File(base, "a.conf").delete()
        files.sync(listOf(seeded("a.conf", "v2")))
        assertEquals("v2", read("a.conf"))
    }

    @Test fun executableFlag() {
        files.sync(listOf(Managed.text(File(base, "run"), Policy.Owned, executable = true) { "#!/bin/sh" }))
        assertTrue(File(base, "run").canExecute())
    }

    @Test fun worldReadableAndExecutablePermissions() {
        val script = File(base, "usr/local/lib/aur/bin/yay")
        files.sync(listOf(Managed.text(script, Policy.Owned, executable = true) { "#!/bin/sh\n" }))
        val dirPerms = Files.getPosixFilePermissions(File(base, "usr/local/lib/aur").toPath())
        val binPerms = Files.getPosixFilePermissions(File(base, "usr/local/lib/aur/bin").toPath())
        val scriptPerms = Files.getPosixFilePermissions(script.toPath())
        assertTrue(PosixFilePermission.OTHERS_READ in dirPerms)
        assertTrue(PosixFilePermission.OTHERS_EXECUTE in dirPerms)
        assertTrue(PosixFilePermission.OTHERS_READ in binPerms)
        assertTrue(PosixFilePermission.OTHERS_EXECUTE in binPerms)
        assertTrue(PosixFilePermission.OTHERS_READ in scriptPerms)
        assertTrue(PosixFilePermission.OTHERS_EXECUTE in scriptPerms)

        Files.setPosixFilePermissions(File(base, "usr/local/lib/aur").toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))
        Files.setPosixFilePermissions(script.toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))
        files.sync(listOf(Managed.text(script, Policy.Owned, executable = true) { "#!/bin/sh\n" }))
        assertTrue(PosixFilePermission.OTHERS_READ in Files.getPosixFilePermissions(File(base, "usr/local/lib/aur").toPath()))
        assertTrue(PosixFilePermission.OTHERS_READ in Files.getPosixFilePermissions(script.toPath()))

        val resolv = File(base, "etc/resolv.conf")
        writeAtomically(resolv, "nameserver 8.8.8.8\n".toByteArray(), worldReadable = true)
        val resolvPerms = Files.getPosixFilePermissions(resolv.toPath())
        assertTrue(PosixFilePermission.OTHERS_READ in resolvPerms)
        assertFalse(PosixFilePermission.OTHERS_EXECUTE in resolvPerms)
    }

    @Test fun aFailedWriteRemovesNothingAndRetries() {
        files.sync(listOf(seeded("a.conf", "v1"), seeded("b.conf", "x")))
        val broken = Managed(File(base, "a.conf"), Policy.Seeded) { error("asset missing") }
        files.sync(listOf(broken))
        assertEquals("x", read("b.conf"))
        files.sync(listOf(seeded("a.conf", "v2")))
        assertEquals("v2", read("a.conf"))
        assertFalse(File(base, "b.conf").exists())
    }

    @Test fun retriesOnceViaFixAccessOnAccessDenied() {
        val fixed = mutableListOf<File>()
        val targetA = File(base, "root/.config/mise/config.toml")
        val targetB = File(base, "etc/pacman.conf")
        val targetC = File(base, "etc/broken.conf")
        var attemptA = 0
        var attemptB = 0
        val retried = ManagedFiles(base, File(base, "managed-retry.json")) { file ->
            fixed.add(file)
            true
        }
        retried.sync(
            listOf(
                Managed.text(targetA, Policy.Owned) {
                    attemptA++
                    if (attemptA == 1) throw AccessDeniedException(targetA.path)
                    "fixed-a"
                },
                Managed.text(targetB, Policy.Owned) {
                    attemptB++
                    if (attemptB == 1) throw FileNotFoundException("${targetB.path}: open failed: EACCES (Permission denied)")
                    "fixed-b"
                },
                Managed.text(targetC, Policy.Owned) {
                    error("unrelated failure")
                },
            ),
        )
        assertEquals(listOf(targetA, targetB), fixed)
        assertEquals("fixed-a", targetA.readText())
        assertEquals("fixed-b", targetB.readText())
        assertFalse(targetC.exists())
    }
}

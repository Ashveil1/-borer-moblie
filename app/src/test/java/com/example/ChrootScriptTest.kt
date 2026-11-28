package com.example

import com.example.data.BorerSettings
import com.example.data.ShellBackend
import com.example.runtime.UbuntuProotRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ChrootScriptTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("borer-chroot-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun setupScript_hasValidShellSyntaxAndQuoting() {
        val defaultSetup = UbuntuProotRuntime.setupScript("ubuntu")
        assertFalse(defaultSetup.contains("proot-distro"))
        assertTrue(defaultSetup.contains("/data/local/chroot/ubuntu"))

        val quotedSetup = UbuntuProotRuntime.setupScript("ubuntu", "/data/local/o'neil chroot")
        val check = ProcessBuilder("/bin/bash", "-n", "-c", "$defaultSetup\n$quotedSetup")
            .redirectErrorStream(true)
            .start()
        val out = check.inputStream.bufferedReader().readText()
        assertEquals("Bash syntax check failed:\n$out", 0, check.waitFor())
    }

    @Test
    fun chrootOuterScript_executesWithMockSuAndChroot_includingQuotesAndNullStdin() {
        val fakeBin = File(tempDir, "fake-bin").apply { mkdirs() }
        val fakeTmp = File(tempDir, "termux-tmp").apply { mkdirs() }
        val fakeRootfs = File(tempDir, "o'neil rootfs").apply {
            mkdirs()
            File(this, "bin").mkdirs()
            File(this, "usr/bin").mkdirs()
            File(this, "tmp").mkdirs()
            File(this, "root").mkdirs()
            File(this, "bin/bash").apply {
                writeText("#!/bin/sh\nexec /bin/sh \"\$@\"\n")
                setExecutable(true)
            }
            File(this, "usr/bin/env").apply {
                writeText("#!/bin/sh\nfor a in \"\$@\"; do case \"\$a\" in -i|*=*) shift ;; *) break ;; esac; done\nexec \"\$@\"\n")
                setExecutable(true)
            }
        }
        val mockSu = File(fakeBin, "su").apply {
            writeText(
                """
                #!/bin/sh
                while [ ${'$'}# -gt 0 ]; do
                  case "${'$'}1" in
                    -mm) shift ;;
                    -c) shift; exec /bin/sh -c "${'$'}1" ;;
                    *) shift ;;
                  esac
                done
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }
        File(fakeBin, "chroot").apply {
            writeText(
                """
                #!/bin/sh
                ROOT="${'$'}1"; shift
                ENV_BIN="${'$'}1"; shift
                echo "CHROOT_ROOT:${'$'}ROOT"
                while [ ${'$'}# -gt 0 ]; do
                  case "${'$'}1" in
                    -i|*=*) shift ;;
                    *) break ;;
                  esac
                done
                SH_REL="${'$'}1"; shift
                CMD_REL="${'$'}1"; shift
                exec "${'$'}ROOT${'$'}SH_REL" "${'$'}ROOT${'$'}CMD_REL"
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }

        val settings = BorerSettings(
            shellBackend = ShellBackend.TERMUX_PROOT,
            prootDistro = "ubuntu",
            prootRootfsPath = fakeRootfs.absolutePath,
            suBinaryPath = mockSu.absolutePath,
            suMountMaster = true
        )

        // 1) Tricky command + env + stdin
        val outerWithStdin = UbuntuProotRuntime.buildTermuxChrootOuterScript(
            command = "echo \"BRACES:{a,b} 'single' \\\"double\\\"\" && echo \"VAR:\$CUSTOM_VAR\" && cat",
            env = mapOf("CUSTOM_VAR" to "ok {chroot} 'q'"),
            stdin = "hello-chroot-stdin",
            settings = settings
        )
        val pb1 = ProcessBuilder("/bin/bash", "-lc", outerWithStdin).redirectErrorStream(true)
        pb1.environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
        pb1.environment()["TMPDIR"] = fakeTmp.absolutePath
        pb1.environment()["HOME"] = tempDir.absolutePath
        val p1 = pb1.start()
        val out1 = p1.inputStream.bufferedReader().readText()
        assertEquals("Outer script (stdin) failed:\n$out1", 0, p1.waitFor())
        assertTrue(out1, out1.contains("CHROOT_ROOT:${fakeRootfs.canonicalPath}"))
        assertTrue(out1, out1.contains("BRACES:{a,b} 'single' \"double\""))
        assertTrue(out1, out1.contains("VAR:ok {chroot} 'q'"))
        assertTrue(out1, out1.contains("hello-chroot-stdin"))
        assertTrue("Expected Termux temp files cleaned up", fakeTmp.listFiles().orEmpty().isEmpty())
        assertTrue("Expected chroot /tmp cleaned up", File(fakeRootfs, "tmp").listFiles().orEmpty().isEmpty())

        // 2) Null stdin + single-quoted/spaced rootfs path
        val outerNoStdin = UbuntuProotRuntime.buildTermuxChrootOuterScript(
            command = "echo 'QUOTED_NO_STDIN_OK'",
            env = emptyMap(),
            stdin = null,
            settings = settings
        )
        val pb2 = ProcessBuilder("/bin/bash", "-lc", outerNoStdin).redirectErrorStream(true)
        pb2.environment()["PATH"] = "${fakeBin.absolutePath}:${System.getenv("PATH")}"
        pb2.environment()["TMPDIR"] = fakeTmp.absolutePath
        pb2.environment()["HOME"] = tempDir.absolutePath
        val p2 = pb2.start()
        val out2 = p2.inputStream.bufferedReader().readText()
        assertEquals("Outer script (null stdin) failed:\n$out2", 0, p2.waitFor())
        assertTrue(out2, out2.contains("CHROOT_ROOT:${fakeRootfs.canonicalPath}"))
        assertTrue(out2, out2.contains("QUOTED_NO_STDIN_OK"))
        assertFalse("Should not emit rm error on empty IN_SRC", out2.contains("cannot remove"))
        assertTrue("Expected Termux temp files cleaned up", fakeTmp.listFiles().orEmpty().isEmpty())
        assertTrue("Expected chroot /tmp cleaned up", File(fakeRootfs, "tmp").listFiles().orEmpty().isEmpty())
    }
}

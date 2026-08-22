package com.rockmary.armlab

import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.ui.AsmViewModel.Companion.EXAMPLES
import com.rockmary.armlab.ui.AsmViewModel.Companion.stripComments
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `stripComments` backs the editor's destructive "Remove comments" action, so the
 * cases that matter are the ones where a `//`, `@` or `/* */` must *survive*:
 * inside a `.ascii` string, or as ARM64's `@function` symbol type.
 */
class StripCommentsTest {

    private fun arm64(source: String) = stripComments(source, ArchMode.ARM64)
    private fun arm32(source: String) = stripComments(source, ArchMode.ARM32)

    @Test
    fun `strips line comments and drops comment-only lines`() {
        val source = """
            _start:
                mov x0, #1  // fd = stdout
            // a whole-line comment
                svc #0
        """.trimIndent()

        assertEquals(
            """
            _start:
                mov x0, #1
                svc #0
            """.trimIndent(),
            arm64(source),
        )
    }

    @Test
    fun `keeps blank lines but removes emptied ones`() {
        assertEquals("a:\n\nb:", arm64("a:\n\n// gone\nb:"))
    }

    @Test
    fun `at-sign is a comment on arm32 only`() {
        val source = "    mov r0, #1  @ fd"

        assertEquals("    mov r0, #1", arm32(source))
        assertEquals(source, arm64(source))
    }

    @Test
    fun `arm64 keeps at-sign symbol types`() {
        val source = "    .type _start, @function"

        assertEquals(source, arm64(source))
    }

    @Test
    fun `arm32 accepts slash-slash as well`() {
        assertEquals("    mov r0, #1", arm32("    mov r0, #1  // fd"))
    }

    @Test
    fun `block comments are stripped within a line`() {
        assertEquals("    mov x0, #1", arm64("    mov x0, #1 /* fd = stdout */"))
    }

    @Test
    fun `block comments spanning lines remove the lines they consume`() {
        val source = """
            _start:
            /* a banner
               across lines */
                svc #0
        """.trimIndent()

        assertEquals("_start:\n    svc #0", arm64(source))
    }

    /** Line structure is preserved: code either side of the block stays put. */
    @Test
    fun `code after a closing block comment survives`() {
        assertEquals("a:\n b", arm64("a: /* x\ny */ b"))
    }

    @Test
    fun `comment tokens inside strings are preserved`() {
        val source = """
                .ascii "// not a comment"
                .ascii "@ not a comment"
                .ascii "/* not a comment */"
        """.trimIndent()

        assertEquals(source, arm32(source))
    }

    @Test
    fun `escaped quote does not end the string`() {
        val source = """    .ascii "a \" // still in the string""""

        assertEquals(source, arm64(source))
    }

    @Test
    fun `hash immediates are untouched`() {
        assertEquals("    mov x0, #64", arm64("    mov x0, #64"))
    }

    @Test
    fun `seeded examples keep every instruction`() {
        for (arch in ArchMode.entries) {
            val stripped = stripComments(EXAMPLES.getValue(arch), arch)

            assertEquals(
                "$arch should have no comment markers left",
                emptyList<String>(),
                stripped.lines().filter { "//" in it || (arch == ArchMode.ARM32 && "@" in it) },
            )
            assertEquals(
                "$arch should keep its .ascii payload",
                1,
                stripped.lines().count { it.contains("Hello, ") },
            )
            assertEquals(
                "$arch should still issue two syscalls",
                2,
                stripped.lines().count { it.trim() == "svc     #0" },
            )
        }
    }

    @Test
    fun `stripping is idempotent`() {
        val once = arm64(EXAMPLES.getValue(ArchMode.ARM64))

        assertEquals(once, arm64(once))
    }
}

package com.rockmary.armlab

import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.BlockProgram
import com.rockmary.armlab.ui.AsmViewModel.Companion.EXAMPLES
import com.rockmary.armlab.ui.AsmViewModel.Companion.format
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The formatter only moves whitespace, so the properties that matter are that it
 * leaves already-correct code alone and never damages strings or comments.
 */
class FormatTest {

    private fun arm64(source: String) = format(source, ArchMode.ARM64)
    private fun arm32(source: String) = format(source, ArchMode.ARM32)

    @Test
    fun `seeded examples are already canonical`() {
        for (arch in ArchMode.entries) {
            val example = EXAMPLES.getValue(arch)

            assertEquals("$arch example should format to itself", example.trimEnd(), format(example, arch).trimEnd())
        }
    }

    @Test
    fun `is idempotent`() {
        val messy = "  .global   _start\n_start:\n  mov x0,#1\n     svc  #0\n"

        val once = arm64(messy)

        assertEquals(once, arm64(once))
    }

    @Test
    fun `indents instructions and aligns operands`() {
        assertEquals(
            "    mov     x0, #1",
            arm64("mov x0,#1"),
        )
    }

    @Test
    fun `labels go to column zero`() {
        assertEquals("_start:\n    svc     #0", arm64("   _start:\n        svc #0"))
    }

    @Test
    fun `file level directives stay at column zero`() {
        assertEquals(".global _start\n.text", arm64("    .global   _start\n      .text"))
    }

    @Test
    fun `data directives are indented`() {
        assertEquals("    .ascii  \"hi\"", arm64(".ascii \"hi\""))
    }

    @Test
    fun `blank lines survive`() {
        assertEquals("_start:\n\n    svc     #0", arm64("_start:\n\n svc #0"))
    }

    @Test
    fun `commas and spacing inside strings are untouched`() {
        assertEquals(
            "    .ascii  \"a,  b   c\"",
            arm64(".ascii    \"a,  b   c\""),
        )
    }

    @Test
    fun `trailing comments are kept`() {
        assertEquals("    mov     x0, #1 // fd", arm64("mov x0,#1 // fd"))
        assertEquals("    mov     r0, #1 @ fd", arm32("mov r0,#1 @ fd"))
    }

    @Test
    fun `comment only lines are left alone`() {
        assertEquals("// a note\n    svc     #0", arm64("// a note\n svc #0"))
    }

    @Test
    fun `block comment bodies are not reindented`() {
        val source = "/* banner\n   inner line */\n mov x0,#1"

        assertEquals("/* banner\n   inner line */\n    mov     x0, #1", arm64(source))
    }

    @Test
    fun `label sharing a line with code keeps both`() {
        assertEquals("loop: mov     x0, #1", arm64("loop:   mov x0,#1"))
    }

    @Test
    fun `block generator output formats to the canonical example`() {
        for (arch in ArchMode.entries) {
            val generated = BlockProgram.generate(BlockProgram.helloWorld(arch), arch)

            assertEquals(
                "$arch blocks, once formatted, should match the seeded example",
                EXAMPLES.getValue(arch).trimEnd(),
                format(generated, arch).trimEnd(),
            )
        }
    }
}

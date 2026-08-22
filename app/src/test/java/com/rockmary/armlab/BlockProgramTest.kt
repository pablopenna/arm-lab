package com.rockmary.armlab

import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.AsmBlock
import com.rockmary.armlab.engine.BlockProgram
import com.rockmary.armlab.engine.Operand
import com.rockmary.armlab.ui.AsmViewModel.Companion.EXAMPLES
import com.rockmary.armlab.ui.AsmViewModel.Companion.stripComments
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the generator against the seeded text examples: the blocks must assemble to
 * the same program a user would have typed by hand.
 */
class BlockProgramTest {

    private val expectedArm64 =
        ".global _start\n.text\n_start:\n" +
            "    mov x0, #1\n    adr x1, msg\n    mov x2, #13\n    mov x8, #64\n" +
            "    svc #0\n    mov x0, #0\n    mov x8, #93\n    svc #0\n" +
            "msg:\n    .ascii \"Hello, ARM64\\n\"\n"

    private val expectedArm32 =
        ".global _start\n.text\n_start:\n" +
            "    mov r0, #1\n    ldr r1, =msg\n    mov r2, #13\n    mov r7, #4\n" +
            "    svc #0\n    mov r0, #0\n    mov r7, #1\n    svc #0\n" +
            "msg:\n    .ascii \"Hello, ARM32\\n\"\n"

    /** Comments stripped, indentation collapsed — what the assembler actually sees. */
    private fun normalize(source: String, arch: ArchMode): List<String> =
        stripComments(source, arch)
            .lines()
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }

    @Test
    fun `generates the expected hello world for both arches`() {
        assertEquals(
            expectedArm64,
            BlockProgram.generate(BlockProgram.helloWorld(ArchMode.ARM64), ArchMode.ARM64),
        )
        assertEquals(
            expectedArm32,
            BlockProgram.generate(BlockProgram.helloWorld(ArchMode.ARM32), ArchMode.ARM32),
        )
    }

    @Test
    fun `matches the seeded text examples semantically`() {
        for (arch in ArchMode.entries) {
            val generated = BlockProgram.generate(BlockProgram.helloWorld(arch), arch)

            assertEquals(
                "$arch blocks should assemble to the same program as the text example",
                normalize(EXAMPLES.getValue(arch), arch),
                normalize(generated, arch),
            )
        }
    }

    @Test
    fun `load address is arch aware`() {
        val blocks = listOf(AsmBlock.LoadAddr(0, "x1", "msg"))

        assertEquals("    adr x1, msg", BlockProgram.generate(blocks, ArchMode.ARM64).trim().lines().last())
        assertEquals(
            "    ldr r1, =msg",
            BlockProgram.generate(BlockProgram.remap(blocks, ArchMode.ARM32), ArchMode.ARM32)
                .trim().lines().last(),
        )
    }

    @Test
    fun `remap keeps the register number where it exists`() {
        assertEquals("r5", BlockProgram.remapRegister("x5", ArchMode.ARM32))
        assertEquals("x5", BlockProgram.remapRegister("r5", ArchMode.ARM64))
        assertEquals("sp", BlockProgram.remapRegister("sp", ArchMode.ARM32))
    }

    @Test
    fun `remap clamps a register with no counterpart`() {
        assertEquals("r0", BlockProgram.remapRegister("x20", ArchMode.ARM32))
    }

    @Test
    fun `arch round trip is stable`() {
        val original = BlockProgram.helloWorld(ArchMode.ARM64)
        val there = BlockProgram.remap(original, ArchMode.ARM32)
        val back = BlockProgram.remap(there, ArchMode.ARM64)

        assertEquals(original, back)
    }

    @Test
    fun `operand slots render registers and immediates`() {
        val blocks = listOf(
            AsmBlock.BinOp(0, "sub", "x0", "x0", Operand.Imm(1)),
            AsmBlock.Cmp(1, "x0", Operand.Reg("x3")),
            AsmBlock.Mem(2, "ldr", "x4", "sp", 8),
            AsmBlock.Branch(3, "bne", "loop"),
            AsmBlock.Label(4, "loop"),
            AsmBlock.MovReg(5, "x3", "x0"),
        )

        assertEquals(
            listOf(
                ".global _start", ".text", "_start:",
                "    sub x0, x0, #1",
                "    cmp x0, x3",
                "    ldr x4, [sp, #8]",
                "    bne loop",
                "loop:",
                "    mov x3, x0",
            ),
            BlockProgram.generate(blocks, ArchMode.ARM64).trimEnd().lines(),
        )
    }

    /**
     * Remapping is not a translator: the syscall number lives in x8 on ARM64 and
     * r7 on ARM32, with different values, so a remapped ARM64 example is NOT a
     * working ARM32 program. The view model swaps the example instead.
     */
    @Test
    fun `remapping alone does not fix the syscall convention`() {
        val remapped = BlockProgram.remap(BlockProgram.helloWorld(ArchMode.ARM64), ArchMode.ARM32)

        val generated = BlockProgram.generate(remapped, ArchMode.ARM32)
        assertEquals(
            "remap leaves the ARM64 syscall register and numbers in place",
            listOf("    mov r8, #64", "    mov r8, #93"),
            generated.lines().filter { it.contains("r8") },
        )
        assertEquals(
            "the arch-native example is the correct ARM32 program",
            listOf("    mov r7, #4", "    mov r7, #1"),
            BlockProgram.generate(BlockProgram.helloWorld(ArchMode.ARM32), ArchMode.ARM32)
                .lines().filter { it.contains("r7") },
        )
    }

    @Test
    fun `empty program generates nothing`() {
        assertEquals("", BlockProgram.generate(emptyList(), ArchMode.ARM64))
    }
}

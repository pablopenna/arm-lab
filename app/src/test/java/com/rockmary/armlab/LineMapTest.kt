package com.rockmary.armlab

import com.rockmary.armlab.engine.LineMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Parses a verbatim GNU `as -aln` listing + `ld -Map` fixture (generated with
 * binutils from the seeded ARM32 example, which covers continuation lines from
 * a literal pool and a label-only line).
 */
class LineMapTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val listing = """
   1              ${'\t'}.global _start
   2              ${'\t'}.text
   3              ${'\t'}_start:
   4 0000 0100A0E3 ${'\t'}    mov     r0, #1          @ fd = stdout
   5 0004 24109FE5 ${'\t'}    ldr     r1, =msg        @ buf
   6 0008 0D20A0E3 ${'\t'}    mov     r2, #13         @ len
   7 000c 0470A0E3 ${'\t'}    mov     r7, #4          @ syscall: write
   8 0010 000000EF ${'\t'}    svc     #0
   9 0014 0000A0E3 ${'\t'}    mov     r0, #0          @ status
  10 0018 0170A0E3 ${'\t'}    mov     r7, #1          @ syscall: exit
  11 001c 000000EF ${'\t'}    svc     #0
  12              ${'\t'}msg:
  13 0020 48656C6C ${'\t'}    .ascii  "Hello, ARM32\n"
  13      6F2C2041
  13      524D3332
  13      0A000000
  13      20000000
""".trimStart('\n')

    // Only the lines the parser cares about; the real map is ~400 lines.
    private val map = """
Linker script and memory map

.text           0x00010054       0x34
 .text          0x00010054       0x34 prog.o
                0x00010054                _start

.data           0x00011088        0x0
"""

    private fun parse(lst: String = listing, mapText: String = map): LineMap {
        val lstFile = tmp.newFile().apply { writeText(lst) }
        val mapFile = tmp.newFile().apply { writeText(mapText) }
        return LineMap.parse(lstFile, mapFile)
    }

    @Test
    fun mapsInstructionLinesToRuntimeAddresses() {
        val m = parse()
        assertEquals(0x10054L, m.addrForLine(4))
        assertEquals(0x10058L, m.addrForLine(5))
        assertEquals(0x10070L, m.addrForLine(11))
        assertEquals(4, m.lineForAddr(0x10054L))
        assertEquals(11, m.lineForAddr(0x10070L))
    }

    @Test
    fun skipsNonCodeAndDirectiveLines() {
        val m = parse()
        assertNull(m.addrForLine(1)) // .global
        assertNull(m.addrForLine(3)) // label only
        assertNull(m.addrForLine(12)) // label only
        assertNull(m.addrForLine(13)) // .ascii data, not an instruction
        assertNull(m.lineForAddr(0x10074L)) // the .ascii bytes
    }

    @Test
    fun tracksSectionSwitches() {
        val lst = """
   1              ${'\t'}.data
   2 0000 2A000000 ${'\t'}val: .word 42
   3              ${'\t'}.text
   4 0000 0100A0E3 ${'\t'}    mov     r0, #1
   5 0004 0100A0E3 ${'\t'}label: mov     r1, #1
"""
        val m = parse(lst = lst)
        assertNull(m.addrForLine(2)) // .data line never mapped
        assertEquals(0x10054L, m.addrForLine(4))
        assertEquals(0x10058L, m.addrForLine(5)) // label-prefixed instruction
    }

    @Test
    fun emptyOnMissingOrBrokenInputs() {
        assertTrue(parse(mapText = "no text section here").isEmpty)
        assertTrue(LineMap.parse(tmp.newFile("absent.lst"), tmp.newFile("absent.map")).isEmpty)
        assertNull(parse(mapText = "garbage").addrForLine(4))
    }
}

package com.rockmary.armlab.engine

import java.io.File

/**
 * Maps 1-based editor source lines to runtime addresses of the linked program
 * (and back), so the debugger can set a breakpoint by tapping a source line
 * and highlight the line the pc is on.
 *
 * Built from two byproducts of the assemble/link pipeline:
 *  - the GNU `as` listing (`-aln=prog.lst`): which source lines emitted code,
 *    and at which `.text` offset;
 *  - the `ld -Map=prog.map` file: the runtime base address of `.text`.
 *
 * The program is a static non-PIE ELF, so link-time addresses are runtime
 * addresses. Only instruction lines in `.text` are mapped: section directives
 * are tracked via the listing's source column, and directive lines (`.ascii`,
 * `.word`, …) are skipped so taps can't land breakpoints on data. Anything
 * unparseable yields [EMPTY] — the debugger then runs without line-level
 * breakpoints rather than failing the session.
 */
class LineMap private constructor(
    private val lineToAddr: Map<Int, Long>,
    private val addrToLine: Map<Long, Int>,
) {
    val isEmpty: Boolean get() = lineToAddr.isEmpty()

    /** Runtime address of the instruction emitted by 1-based [line], if any. */
    fun addrForLine(line: Int): Long? = lineToAddr[line]

    /** 1-based source line of the instruction at runtime address [addr], if known. */
    fun lineForAddr(addr: Long): Int? = addrToLine[addr]

    companion object {
        val EMPTY = LineMap(emptyMap(), emptyMap())

        // "   4 0000 0100A0E3 \t    mov r0, #1" — line number, lowercase .text
        // offset, opcode hex, tab, source. Continuation lines of multi-word
        // emissions print no offset and no tab+source, so they don't match.
        private val CODE_LINE = Regex("""^\s*(\d+)\s+([0-9a-f]{4,})\s+[0-9A-Fa-f]+\s*\t(.*)$""")

        // "   2              \t.text" — a line that emitted no bytes; only the
        // source column matters (to track the current section).
        private val SOURCE_ONLY = Regex("""^\s*\d+\s+\t(.*)$""")

        // ".text           0x00010054       0x34" — the output section line.
        private val MAP_TEXT = Regex("""^\.text\s+0x([0-9a-fA-F]+)\s""")

        // A leading "label:" on a statement, e.g. "loop: mov r0, #1".
        private val LABEL = Regex("""^[A-Za-z_.$][\w.$]*:\s*""")

        /** True/false if [src] switches the current section, null otherwise. */
        private fun sectionSwitch(src: String): Boolean? {
            val t = src.trim()
            return when {
                t.startsWith(".text") -> true
                t.startsWith(".data") || t.startsWith(".bss") ||
                    t.startsWith(".rodata") -> false
                t.startsWith(".section") || t.startsWith(".pushsection") -> ".text" in t
                else -> null
            }
        }

        fun parse(listingFile: File, mapFile: File): LineMap {
            try {
                val textBase = mapFile.useLines { lines ->
                    lines.firstNotNullOfOrNull { MAP_TEXT.find(it)?.groupValues?.get(1) }
                }?.toULongOrNull(16)?.toLong() ?: return EMPTY

                val lineToAddr = LinkedHashMap<Int, Long>()
                var inText = true // GNU as starts in .text
                listingFile.useLines { lines ->
                    for (raw in lines) {
                        val code = CODE_LINE.find(raw)
                        if (code == null) {
                            SOURCE_ONLY.find(raw)?.let { m ->
                                sectionSwitch(m.groupValues[1])?.let { inText = it }
                            }
                            continue
                        }
                        val (numStr, offStr, src) = code.destructured
                        val stmt = src.trim().replaceFirst(LABEL, "")
                        if (inText && stmt.isNotEmpty() && !stmt.startsWith('.')) {
                            val line = numStr.toIntOrNull() ?: continue
                            val off = offStr.toULongOrNull(16)?.toLong() ?: continue
                            if (line !in lineToAddr) lineToAddr[line] = textBase + off
                        }
                    }
                }
                val addrToLine = lineToAddr.entries.associate { (line, addr) -> addr to line }
                return LineMap(lineToAddr, addrToLine)
            } catch (_: Exception) {
                return EMPTY
            }
        }
    }
}

package com.rockmary.armlab.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.AsmBlock
import com.rockmary.armlab.engine.AsmEngine
import com.rockmary.armlab.engine.BlockProgram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class EditorMode(val label: String) { Text("Text"), Blocks("Blocks") }

class AsmViewModel : ViewModel() {

    var source by mutableStateOf(EXAMPLES.getValue(ArchMode.ARM64))
        private set
    var editorMode by mutableStateOf(EditorMode.Text)
        private set
    var blocks by mutableStateOf(BlockProgram.helloWorld(ArchMode.ARM64))
        private set
    var arch by mutableStateOf(ArchMode.ARM64)
        private set
    var console by mutableStateOf("")
        private set
    var isRunning by mutableStateOf(false)
        private set

    fun onSourceChange(text: String) {
        source = text
    }

    /** Blocks generate assembly one-way; this is what they produce. */
    val blockAsm: String
        get() = BlockProgram.generate(blocks, arch)

    /** What Run and Debug actually assemble. */
    val effectiveSource: String
        get() = if (editorMode == EditorMode.Blocks) blockAsm else source

    /**
     * Switch arch; swap in the matching example only if the user hasn't edited.
     * In block mode the text buffer is the generator's output, so leave it alone —
     * the blocks re-emit it for the new arch.
     */
    fun onArchChange(newArch: ArchMode) {
        if (newArch == arch) return
        val showingUneditedExample = editorMode == EditorMode.Text &&
            (source.isBlank() || source == EXAMPLES.getValue(arch))
        if (showingUneditedExample) source = EXAMPLES.getValue(newArch)
        // Remapping only renames registers; it cannot translate the syscall
        // convention (ARM64 x8/64/93 vs ARM32 r7/4/1). An untouched example is
        // therefore swapped wholesale, exactly as the text buffer is above.
        blocks = if (blocks == BlockProgram.helloWorld(arch)) {
            BlockProgram.helloWorld(newArch)
        } else {
            BlockProgram.remap(blocks, newArch)
        }
        arch = newArch
    }

    /** Blocks generate text one-way, so leaving block mode carries the code over. */
    fun onModeChange(mode: EditorMode) {
        if (mode == editorMode) return
        if (mode == EditorMode.Text && blockAsm.isNotBlank()) source = blockAsm
        editorMode = mode
    }

    fun onBlocksChange(updated: List<AsmBlock>) {
        blocks = updated
    }

    /** Strips all comments from the editor. Destructive; the UI confirms first. */
    fun removeComments() {
        source = stripComments(source, arch)
    }

    /** Re-indents the editor. Whitespace only, so nothing is lost. */
    fun formatSource() {
        source = format(source, arch)
    }

    fun run(context: Context) {
        if (isRunning) return
        val program = effectiveSource
        if (program.isBlank()) {
            console = "[error] Nothing to assemble."
            return
        }
        isRunning = true
        console = "Assembling ${arch.label}…\n"
        val appContext = context.applicationContext
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                AsmEngine.assembleAndRun(appContext, program, arch)
            }
            console = buildString {
                if (result.stdout.isNotEmpty()) append(result.stdout)
                if (result.stderr.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append("[stderr]\n").append(result.stderr)
                }
                result.exitCode?.let { append("\n[exit code: $it]") }
                result.error?.let {
                    if (isNotEmpty()) append('\n')
                    append("[error] ").append(it)
                }
            }
            isRunning = false
        }
    }

    companion object {
        /**
         * Strips comments using GNU `as` syntax for [arch]: `//` line comments
         * (ARM64; also accepted on ARM32), `@` line comments (ARM32 only —
         * never on ARM64), and `/* */` block comments on both. Content inside
         * double-quoted strings (`.ascii "…"`) is left untouched, as are `#`
         * immediates. Lines that contained only a comment are removed; lines
         * that were already blank are kept.
         */
        fun stripComments(source: String, arch: ArchMode): String {
            val lineTokens = when (arch) {
                ArchMode.ARM64 -> listOf("//")
                ArchMode.ARM32 -> listOf("@", "//")
            }
            var inBlock = false
            val kept = mutableListOf<String>()
            for (line in source.lines()) {
                val sb = StringBuilder()
                var inString = false
                var i = 0
                while (i < line.length) {
                    val c = line[i]
                    when {
                        inBlock -> {
                            if (c == '*' && line.getOrNull(i + 1) == '/') {
                                inBlock = false
                                i += 2
                            } else {
                                i++
                            }
                        }
                        inString -> {
                            sb.append(c)
                            if (c == '\\' && i + 1 < line.length) {
                                sb.append(line[i + 1])
                                i += 2
                            } else {
                                if (c == '"') inString = false
                                i++
                            }
                        }
                        c == '"' -> {
                            inString = true
                            sb.append(c)
                            i++
                        }
                        c == '/' && line.getOrNull(i + 1) == '*' -> {
                            inBlock = true
                            sb.append(' ')
                            i += 2
                        }
                        lineTokens.any { line.startsWith(it, i) } -> i = line.length
                        else -> {
                            sb.append(c)
                            i++
                        }
                    }
                }
                val stripped = sb.toString().trimEnd()
                if (stripped.isNotEmpty() || line.isBlank()) kept += stripped
            }
            return kept.joinToString("\n")
        }

        private const val MNEMONIC_WIDTH = 8
        private const val INDENT = "    "

        /** Directives that describe the file rather than emit code; kept at column 0. */
        private val COLUMN_ZERO_DIRECTIVES = setOf(
            ".global", ".globl", ".text", ".data", ".bss", ".section", ".arch",
            ".syntax", ".thumb", ".arm", ".cpu", ".fpu", ".extern", ".end",
        )

        private val LABEL = Regex("""^([A-Za-z_.\$][A-Za-z0-9_.\$]*:)\s*(.*)$""")

        /**
         * Re-indents assembly: labels and file-level directives at column 0,
         * everything else indented with the mnemonic padded to a fixed column.
         * Only whitespace changes — comments, strings and blank lines survive, and
         * lines inside a block comment are left exactly as they are.
         *
         * Formatting the seeded [EXAMPLES] reproduces them unchanged, and running
         * it twice is the same as running it once.
         */
        fun format(source: String, arch: ArchMode): String {
            val lineTokens = when (arch) {
                ArchMode.ARM64 -> listOf("//")
                ArchMode.ARM32 -> listOf("@", "//")
            }
            var inBlock = false
            val out = mutableListOf<String>()

            for (line in source.lines()) {
                if (inBlock) {
                    out += line.trimEnd()
                    if (line.contains("*/")) inBlock = false
                    continue
                }
                val split = splitComment(line, lineTokens)
                if (split.opensBlock) inBlock = true

                val code = split.code.trim()
                val comment = split.comment
                if (code.isEmpty()) {
                    out += line.trimEnd()
                    continue
                }

                val formatted = LABEL.matchEntire(code)?.let { match ->
                    val (label, rest) = match.destructured
                    if (rest.isEmpty()) label else "$label " + layout(rest).trimStart()
                } ?: layout(code)

                out += if (comment.isEmpty()) formatted else "$formatted $comment".trimEnd()
            }
            return out.joinToString("\n")
        }

        private fun layout(code: String): String {
            val mnemonic = code.substringBefore(' ').substringBefore('\t')
            val operands = normalizeOperands(code.removePrefix(mnemonic).trim())
            val atColumnZero = mnemonic.lowercase() in COLUMN_ZERO_DIRECTIVES
            val prefix = if (atColumnZero) "" else INDENT
            if (operands.isEmpty()) return (prefix + mnemonic).trimEnd()
            val padded = mnemonic.padEnd(maxOf(MNEMONIC_WIDTH, mnemonic.length + 1))
            return prefix + padded + operands
        }

        /** Collapses whitespace and comma spacing, leaving quoted text alone. */
        private fun normalizeOperands(operands: String): String {
            val sb = StringBuilder()
            var inString = false
            var i = 0
            while (i < operands.length) {
                val c = operands[i]
                when {
                    inString -> {
                        sb.append(c)
                        if (c == '\\' && i + 1 < operands.length) {
                            sb.append(operands[i + 1]); i++
                        } else if (c == '"') inString = false
                        i++
                    }
                    c == '"' -> { inString = true; sb.append(c); i++ }
                    c.isWhitespace() -> {
                        while (i < operands.length && operands[i].isWhitespace()) i++
                        if (sb.isNotEmpty() && i < operands.length && operands[i] != ',') sb.append(' ')
                    }
                    c == ',' -> {
                        while (sb.isNotEmpty() && sb.last() == ' ') sb.deleteCharAt(sb.length - 1)
                        sb.append(", ")
                        i++
                        while (i < operands.length && operands[i].isWhitespace()) i++
                    }
                    else -> { sb.append(c); i++ }
                }
            }
            return sb.toString().trim()
        }

        private class Split(val code: String, val comment: String, val opensBlock: Boolean)

        /** Splits code from a trailing comment without being fooled by strings. */
        private fun splitComment(line: String, lineTokens: List<String>): Split {
            var inString = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    inString -> {
                        if (c == '\\' && i + 1 < line.length) i++
                        else if (c == '"') inString = false
                        i++
                    }
                    c == '"' -> { inString = true; i++ }
                    c == '/' && line.getOrNull(i + 1) == '*' ->
                        return Split(line.substring(0, i), line.substring(i), line.indexOf("*/", i) < 0)
                    lineTokens.any { line.startsWith(it, i) } ->
                        return Split(line.substring(0, i), line.substring(i).trimEnd(), false)
                    else -> i++
                }
            }
            return Split(line, "", false)
        }

        val EXAMPLES: Map<ArchMode, String> = mapOf(
            ArchMode.ARM64 to """
                .global _start
                .text
                _start:
                    mov     x0, #1
                    adr     x1, msg
                    mov     x2, #13
                    mov     x8, #64
                    svc     #0
                    mov     x0, #0
                    mov     x8, #93
                    svc     #0
                msg:
                    .ascii  "Hello, ARM64\n"
            """.trimIndent() + "\n",
            ArchMode.ARM32 to """
                .global _start
                .text
                _start:
                    mov     r0, #1
                    ldr     r1, =msg
                    mov     r2, #13
                    mov     r7, #4
                    svc     #0
                    mov     r0, #0
                    mov     r7, #1
                    svc     #0
                msg:
                    .ascii  "Hello, ARM32\n"
            """.trimIndent() + "\n",
        )
    }
}

package com.rockmary.armlab.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.AsmEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AsmViewModel : ViewModel() {

    var source by mutableStateOf(EXAMPLES.getValue(ArchMode.ARM64))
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

    /** Switch arch; swap in the matching example only if the user hasn't edited. */
    fun onArchChange(newArch: ArchMode) {
        if (newArch == arch) return
        if (source.isBlank() || source == EXAMPLES.getValue(arch)) {
            source = EXAMPLES.getValue(newArch)
        }
        arch = newArch
    }

    /** Strips all comments from the editor. Destructive; the UI confirms first. */
    fun removeComments() {
        source = stripComments(source, arch)
    }

    fun run(context: Context) {
        if (isRunning) return
        isRunning = true
        console = "Assembling ${arch.label}…\n"
        val appContext = context.applicationContext
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                AsmEngine.assembleAndRun(appContext, source, arch)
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

        val EXAMPLES: Map<ArchMode, String> = mapOf(
            ArchMode.ARM64 to """
                .global _start
                .text
                _start:
                    mov     x0, #1          // fd = stdout
                    adr     x1, msg         // buf
                    mov     x2, #13         // len
                    mov     x8, #64         // syscall: write
                    svc     #0
                    mov     x0, #0          // status
                    mov     x8, #93         // syscall: exit
                    svc     #0
                msg:
                    .ascii  "Hello, ARM64\n"
            """.trimIndent() + "\n",
            ArchMode.ARM32 to """
                .global _start
                .text
                _start:
                    mov     r0, #1          @ fd = stdout
                    ldr     r1, =msg        @ buf
                    mov     r2, #13         @ len
                    mov     r7, #4          @ syscall: write
                    svc     #0
                    mov     r0, #0          @ status
                    mov     r7, #1          @ syscall: exit
                    svc     #0
                msg:
                    .ascii  "Hello, ARM32\n"
            """.trimIndent() + "\n",
        )
    }
}

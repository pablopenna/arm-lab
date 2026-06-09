package com.rockmary.armlab.engine

import android.content.Context
import java.io.File

/** Outcome of assembling, linking and running a program. */
data class RunResult(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    /** Non-null when the pipeline could not complete (assemble/link/exec failure). */
    val error: String? = null,
)

/**
 * Assemble -> link -> execute pipeline, using the bundled GNU binutils
 * (Termux build) shipped in assets and extracted to filesDir on first use.
 *
 * Pipeline: source -> `as` -> prog.o -> `ld.bfd -static -e _start` -> prog ->
 * execve(prog). The linked program is a freestanding static ELF that issues raw
 * Linux syscalls, so it needs no libc or dynamic linker.
 *
 * arm32 is not yet bundled (Termux's native binutils targets aarch64 only); see
 * task #6.
 */
object AsmEngine {

    /** Bump when the bundled toolchain changes so stale copies are refreshed. */
    private const val TOOLCHAIN_VERSION = "binutils-2.46.0-1"

    private val TOOLCHAIN_FILES = listOf(
        "as", "ld.bfd",
        "libbfd-2.46.0.so", "libopcodes-2.46.0.so", "libctf.so.0",
        "libsframe.so.3", "libz.so.1", "libzstd.so.1",
    )

    fun assembleAndRun(context: Context, source: String, arch: ArchMode): RunResult {
        if (arch != ArchMode.ARM64) {
            return RunResult(error = "arm32 toolchain is not bundled yet (coming next).")
        }
        return try {
            val tc = ensureToolchain(context)
            val work = File(context.filesDir, "work").apply { mkdirs() }
            val src = File(work, "prog.s").apply { writeText(source) }
            val obj = File(work, "prog.o").apply { delete() }
            val out = File(work, "prog").apply { delete() }
            val env = arrayOf("LD_LIBRARY_PATH=${tc.absolutePath}")

            val asm = parse(
                NativeBridge.runProcess(
                    File(tc, "as").absolutePath,
                    arrayOf(src.absolutePath, "-o", obj.absolutePath),
                    work.absolutePath, env,
                )
            )
            if (asm.exitCode != 0) return stageError("Assembler (as)", asm)

            val link = parse(
                NativeBridge.runProcess(
                    File(tc, "ld.bfd").absolutePath,
                    arrayOf("-static", "-e", "_start", obj.absolutePath, "-o", out.absolutePath),
                    work.absolutePath, env,
                )
            )
            if (link.exitCode != 0) return stageError("Linker (ld)", link)

            out.setExecutable(true, /* ownerOnly = */ true)
            parse(NativeBridge.runProcess(out.absolutePath, emptyArray(), work.absolutePath, emptyArray()))
        } catch (t: Throwable) {
            RunResult(error = "pipeline failed: ${t.message}")
        }
    }

    /** Extracts the toolchain to filesDir/toolchain/arm64 once per [TOOLCHAIN_VERSION]. */
    private fun ensureToolchain(context: Context): File {
        val dir = File(context.filesDir, "toolchain/arm64")
        val stamp = File(dir, ".version")
        if (stamp.takeIf { it.exists() }?.readText() != TOOLCHAIN_VERSION) {
            dir.deleteRecursively()
            dir.mkdirs()
            for (name in TOOLCHAIN_FILES) {
                context.assets.open("toolchain/arm64/$name").use { input ->
                    File(dir, name).outputStream().use { input.copyTo(it) }
                }
            }
            stamp.writeText(TOOLCHAIN_VERSION)
        }
        File(dir, "as").setExecutable(true, true)
        File(dir, "ld.bfd").setExecutable(true, true)
        return dir
    }

    private fun stageError(stage: String, r: RunResult): RunResult = RunResult(
        error = buildString {
            append(stage).append(" failed")
            r.exitCode?.let { append(" (exit ").append(it).append(')') }
            val detail = listOf(r.stdout, r.error ?: "").joinToString("\n").trim()
            if (detail.isNotEmpty()) append(":\n").append(detail)
        }
    )

    /** Splits the native "header\noutput" payload into a [RunResult]. */
    private fun parse(raw: String): RunResult {
        val nl = raw.indexOf('\n')
        val header = if (nl >= 0) raw.substring(0, nl) else raw
        val body = if (nl >= 0) raw.substring(nl + 1) else ""
        val parts = header.split(' ', limit = 2)
        return when (parts.firstOrNull()) {
            "exit" -> RunResult(stdout = body, exitCode = parts.getOrNull(1)?.toIntOrNull())
            "signal" -> RunResult(stdout = body, error = "terminated by signal ${parts.getOrNull(1)}")
            else -> RunResult(stdout = body, error = header.removePrefix("error ").ifEmpty { header })
        }
    }
}

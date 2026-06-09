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
 * Assemble -> link -> execute pipeline.
 *
 * PHASE 1 (current): validates the make-or-break assumption — that the app can
 * `execve()` a binary from its own filesDir under targetSdk 28 — by running a
 * prebuilt static ELF (assets/smoke/hello_arm64) rather than [source]. The real
 * on-device `as`/`ld` pipeline that consumes [source] lands in Phase 2.
 */
object AsmEngine {

    fun assembleAndRun(context: Context, source: String, arch: ArchMode): RunResult {
        if (arch != ArchMode.ARM64) {
            return RunResult(error = "Phase 1 validates ARM64 only; arm32 pipeline lands next.")
        }
        return try {
            val prog = File(context.filesDir, "prog").apply {
                context.assets.open("smoke/hello_arm64").use { input ->
                    outputStream().use { input.copyTo(it) }
                }
                setExecutable(true, /* ownerOnly = */ true)
            }
            parse(
                NativeBridge.runProcess(
                    exePath = prog.absolutePath,
                    args = emptyArray(),
                    cwd = context.filesDir.absolutePath,
                )
            )
        } catch (t: Throwable) {
            RunResult(error = "exec setup failed: ${t.message}")
        }
    }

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

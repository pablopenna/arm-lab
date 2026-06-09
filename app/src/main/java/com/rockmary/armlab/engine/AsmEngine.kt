package com.rockmary.armlab.engine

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
 * Boundary to the native assemble -> link -> execute pipeline.
 *
 * Currently a stub. The JNI implementation that drives the bundled `as`/`ld`
 * (from [nativeLibDir]) and `execve()`s the linked binary out of [filesDir] is
 * wired in a later build step — see PLAN.md, build step 2.
 */
object AsmEngine {

    fun assembleAndRun(
        source: String,
        arch: ArchMode,
        filesDir: File,
        nativeLibDir: File,
    ): RunResult {
        // TODO(build step 2+): call into native-bridge.cpp via JNI.
        return RunResult(
            error = "Native compile/execute pipeline not wired yet.\n" +
                "Would assemble ${source.length} chars of ${arch.label} using " +
                "$nativeLibDir/libas*.so + libld.so, then run $filesDir/prog.",
        )
    }
}

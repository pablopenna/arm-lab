package com.rockmary.armlab.engine

import android.content.Context
import java.io.File

/** A successfully assembled program: the linked ELF plus its line⇄address map. */
data class AsmOutput(val prog: File, val lineMap: LineMap)

/** Outcome of assembling, linking and running a program. */
data class RunResult(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    /** Non-null when the pipeline could not complete (assemble/link/exec failure). */
    val error: String? = null,
)

/**
 * Assemble -> link -> execute pipeline, using bundled GNU binutils (Termux build)
 * shipped in assets and extracted to filesDir on first use.
 *
 * Pipeline: source -> `as` -> prog.o -> `ld.bfd -static -e _start` -> prog ->
 * execve(prog). The linked program is a freestanding static ELF that issues raw
 * Linux syscalls, so it needs no libc or dynamic linker.
 *
 * The arm32 toolchain is a 32-bit (armeabi-v7a) build: it runs on devices that
 * still support AArch32, and is expected to fail to even exec on 64-bit-only CPUs
 * — reported as a clear message rather than a crash.
 */
object AsmEngine {

    private data class Toolchain(
        val assetDir: String,
        /** Bump when the bundled files change so stale copies are refreshed. */
        val version: String,
        val files: List<String>,
    )

    private val TOOLCHAINS = mapOf(
        ArchMode.ARM64 to Toolchain(
            assetDir = "toolchain/arm64",
            version = "binutils-2.46.0-arm64-1",
            files = listOf(
                "as", "ld.bfd",
                "libbfd-2.46.0.so", "libopcodes-2.46.0.so", "libctf.so.0",
                "libsframe.so.3", "libz.so.1", "libzstd.so.1",
            ),
        ),
        ArchMode.ARM32 to Toolchain(
            assetDir = "toolchain/arm32",
            version = "binutils-2.46.0-arm32-1",
            files = listOf(
                "as", "ld.bfd",
                "libbfd-2.46.0.so", "libctf.so.0",
                "libsframe.so.3", "libz.so.1", "libzstd.so.1",
            ),
        ),
    )

    /** An assemble/link failure, with the user-facing message from [stageError]. */
    class AsmError(message: String) : Exception(message)

    fun assembleAndRun(context: Context, source: String, arch: ArchMode): RunResult =
        assemble(context, source, arch).fold(
            onSuccess = { (prog, _) ->
                parse(
                    NativeBridge.runProcess(
                        prog.absolutePath, emptyArray(), prog.parentFile!!.absolutePath, emptyArray(),
                    )
                )
            },
            onFailure = { RunResult(error = it.message) },
        )

    /**
     * Assemble + link only; returns the linked static ELF (`work/<arch>/prog`,
     * already marked executable) plus the source-line⇄address map built from
     * the `as` listing and `ld` map files. Used by both [assembleAndRun] and
     * the debugger.
     */
    fun assemble(context: Context, source: String, arch: ArchMode): Result<AsmOutput> {
        val def = TOOLCHAINS[arch]
            ?: return Result.failure(AsmError("Unsupported architecture: $arch"))
        return try {
            val tc = ensureToolchain(context, def)
            val work = File(context.filesDir, "work/${arch.name.lowercase()}").apply { mkdirs() }
            val src = File(work, "prog.s").apply { writeText(source) }
            val obj = File(work, "prog.o").apply { delete() }
            val out = File(work, "prog").apply { delete() }
            val lst = File(work, "prog.lst").apply { delete() }
            val map = File(work, "prog.map").apply { delete() }
            val env = arrayOf("LD_LIBRARY_PATH=${tc.absolutePath}")

            val asm = parse(
                NativeBridge.runProcess(
                    File(tc, "as").absolutePath,
                    arrayOf("-aln=${lst.absolutePath}", src.absolutePath, "-o", obj.absolutePath),
                    work.absolutePath, env,
                )
            )
            if (asm.exitCode != 0) return failure("Assembler (as)", asm, arch)

            val link = parse(
                NativeBridge.runProcess(
                    File(tc, "ld.bfd").absolutePath,
                    arrayOf(
                        "-static", "-e", "_start", "-Map=${map.absolutePath}",
                        obj.absolutePath, "-o", out.absolutePath,
                    ),
                    work.absolutePath, env,
                )
            )
            if (link.exitCode != 0) return failure("Linker (ld)", link, arch)

            out.setExecutable(true, /* ownerOnly = */ true)
            Result.success(AsmOutput(out, LineMap.parse(lst, map)))
        } catch (t: Throwable) {
            Result.failure(AsmError("pipeline failed: ${t.message}"))
        }
    }

    private fun failure(stage: String, r: RunResult, arch: ArchMode): Result<AsmOutput> =
        Result.failure(AsmError(stageError(stage, r, arch).error ?: "$stage failed"))

    /** Extracts the toolchain to filesDir/<assetDir> once per [Toolchain.version]. */
    private fun ensureToolchain(context: Context, def: Toolchain): File {
        val dir = File(context.filesDir, def.assetDir)
        val stamp = File(dir, ".version")
        if (stamp.takeIf { it.exists() }?.readText() != def.version) {
            dir.deleteRecursively()
            dir.mkdirs()
            for (name in def.files) {
                context.assets.open("${def.assetDir}/$name").use { input ->
                    File(dir, name).outputStream().use { input.copyTo(it) }
                }
            }
            stamp.writeText(def.version)
        }
        File(dir, "as").setExecutable(true, true)
        File(dir, "ld.bfd").setExecutable(true, true)
        return dir
    }

    private fun stageError(stage: String, r: RunResult, arch: ArchMode): RunResult {
        // A failure to even launch the 32-bit toolchain almost always means the CPU
        // is 64-bit-only (no AArch32 support) — surface that rather than a raw error.
        val cpuHint = arch == ArchMode.ARM32 &&
            (r.exitCode == null || r.exitCode == 127 || r.error?.contains("execv") == true)
        return RunResult(
            error = buildString {
                if (cpuHint) {
                    append("This device's CPU appears to be 64-bit-only and cannot run ")
                    append("32-bit (AArch32) code. Try ARM64 mode.\n\n")
                }
                append(stage).append(" failed")
                r.exitCode?.let { append(" (exit ").append(it).append(')') }
                val detail = listOf(r.stdout, r.error ?: "").joinToString("\n").trim()
                if (detail.isNotEmpty()) append(":\n").append(detail)
            }
        )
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

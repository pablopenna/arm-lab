package com.rockmary.armlab.engine

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

/**
 * One live ptrace debug session over an assembled program.
 *
 * Ptrace only accepts requests from the thread that forked the tracee, and
 * Dispatchers.IO hops threads — so each session owns a dedicated
 * single-threaded executor ("armlab-tracer") and funnels every native call
 * through it. This class is the sole caller of [DebugBridge].
 */
class DebugSession private constructor(
    private val tracerExecutor: ExecutorService,
    private val tracerDispatcher: CoroutineDispatcher,
    handle: Long,
    /** State of the initial entry-point stop (pc = _start). */
    val initialState: DebugState,
    /** Source-line⇄address map of the traced program (may be [LineMap.EMPTY]). */
    val lineMap: LineMap,
) {
    @Volatile
    private var handle: Long = handle

    /** Execute one instruction; returns the resulting stop/exit state. */
    suspend fun step(): DebugState = op { DebugBridge.debugStep(it) }

    /** Run until the next breakpoint/signal stop or the program ends. */
    suspend fun continueToEnd(): DebugState = op { DebugBridge.debugResume(it) }

    /** Set a breakpoint at [addr]; null on success, else an error message. */
    suspend fun setBreakpoint(addr: Long): String? = bpCall { DebugBridge.debugSetBreakpoint(it, addr) }

    /** Remove the breakpoint at [addr]; null on success, else an error message. */
    suspend fun clearBreakpoint(addr: Long): String? = bpCall { DebugBridge.debugClearBreakpoint(it, addr) }

    /**
     * Watch [len] bytes at [addr] — every later stop's [DebugState.memory]
     * refreshes automatically — and return a fresh frame carrying the bytes.
     * The tracee must be stopped (the UI gates on that).
     */
    suspend fun watchMemory(addr: Long, len: Int): DebugState = op {
        DebugBridge.debugSetMemWatch(it, addr, len)
        DebugBridge.debugStatus(it)
    }

    /**
     * Tear down: SIGKILL the tracee (breaks a continue blocked in the tracer
     * thread), free the native session, retire the thread. Idempotent; safe
     * from any thread, so callable from ViewModel.onCleared().
     */
    fun destroy() {
        val h = synchronized(this) { handle.also { handle = 0 } }
        if (h == 0L) return
        DebugBridge.debugInterrupt(h)
        tracerExecutor.execute { DebugBridge.debugStop(h) }
        tracerExecutor.shutdown()
    }

    private suspend fun op(call: (Long) -> String): DebugState =
        onTracer(DESTROYED) { parseFrame(call(it)) }

    /** Maps the native "ok" / "error …" reply to null / message. */
    private suspend fun bpCall(call: (Long) -> String): String? =
        onTracer<String?>("session destroyed") { call(it).removePrefix("error ").takeIf { r -> r != "ok" } }

    private suspend fun <T> onTracer(ifDestroyed: T, call: (Long) -> T): T {
        if (handle == 0L) return ifDestroyed
        return try {
            withContext(tracerDispatcher) {
                // Re-read under the tracer thread: destroy() zeroes the handle
                // before queueing the native free, and the executor is single-
                // threaded, so a non-zero handle here is still valid.
                val h = handle
                if (h == 0L) ifDestroyed else call(h)
            }
        } catch (e: CancellationException) {
            coroutineContext.ensureActive() // rethrows if the caller was cancelled
            ifDestroyed                     // else: dispatcher closed under us
        }
    }

    companion object {
        private val DESTROYED = DebugState(DebugStatus.ERROR, message = "session destroyed")

        /**
         * Assemble + link [source], then launch it under ptrace, stopped at
         * `_start`. Fails on assembler/linker errors or non-ARM64 [arch];
         * an exec that dies instantly still succeeds, with the exit reported
         * in [DebugSession.initialState].
         */
        suspend fun start(context: Context, source: String, arch: ArchMode): Result<DebugSession> {
            // Both arches are debuggable on an arm64 device (the arm32 prog runs
            // as a compat tracee). debugStart auto-detects the tracee's arch.
            val (prog, lineMap) = withContext(Dispatchers.IO) { AsmEngine.assemble(context, source, arch) }
                .getOrElse { return Result.failure(it) }

            val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "armlab-tracer") }
            val dispatcher = executor.asCoroutineDispatcher()
            val (handle, initial) = withContext(dispatcher) {
                val h = DebugBridge.debugStart(
                    prog.absolutePath, emptyArray(), prog.parentFile!!.absolutePath, emptyArray(),
                )
                h to if (h == 0L) {
                    DebugState(DebugStatus.ERROR, message = "debugging requires an ARM64 device")
                } else {
                    parseFrame(DebugBridge.debugStatus(h))
                }
            }
            if (handle == 0L || initial.status == DebugStatus.ERROR) {
                if (handle != 0L) executor.execute { DebugBridge.debugStop(handle) }
                executor.shutdown()
                return Result.failure(
                    IllegalStateException(initial.message ?: "failed to start debug session")
                )
            }
            return Result.success(DebugSession(executor, dispatcher, handle, initial, lineMap))
        }

        /** Parses one native protocol frame (see [DebugBridge]) into a [DebugState]. */
        private fun parseFrame(raw: String): DebugState {
            var rest = raw
            fun takeLine(): String {
                val nl = rest.indexOf('\n')
                return if (nl >= 0) rest.substring(0, nl).also { rest = rest.substring(nl + 1) }
                else rest.also { rest = "" }
            }

            val header = takeLine()
            var bpHit: Long? = null
            if (rest.startsWith("breakpoint ")) {
                bpHit = takeLine().removePrefix("breakpoint ").trim()
                    .toULongOrNull(16)?.toLong()
            }
            var regs: Registers? = null
            if (rest.startsWith("REGS ")) {
                // "REGS name=hex name=hex …" — self-describing, arch-agnostic.
                val names = mutableListOf<String>()
                val values = mutableListOf<Long>()
                for (tok in takeLine().removePrefix("REGS ").trim().split(' ')) {
                    val eq = tok.indexOf('=')
                    val v = if (eq >= 0) tok.substring(eq + 1).toULongOrNull(16) else null
                    if (eq >= 0 && v != null) {
                        names += tok.substring(0, eq)
                        values += v.toLong()
                    }
                }
                if (names.isNotEmpty()) regs = Registers(names, values.toLongArray())
            }
            var mem: MemSnapshot? = null
            if (rest.startsWith("MEM ")) {
                val addr = takeLine().removePrefix("MEM ").trim().toULongOrNull(16)?.toLong()
                val hex = takeLine().trim()
                if (addr != null && hex.length % 2 == 0 &&
                    hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                ) {
                    mem = MemSnapshot(addr, ByteArray(hex.length / 2) {
                        hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
                    })
                }
            }
            val out = if (rest.startsWith("OUT\n")) rest.substring(4) else ""

            val parts = header.split(' ', limit = 2)
            val arg = parts.getOrNull(1)
            return when (parts.firstOrNull()) {
                "stopped" -> DebugState(
                    DebugStatus.STOPPED, arg?.toIntOrNull() ?: 0, regs, out,
                    breakpointHit = bpHit, memory = mem,
                )
                "signalled" -> DebugState(
                    DebugStatus.SIGNALLED, arg?.toIntOrNull() ?: 0, regs, out, memory = mem,
                )
                "stepunsupported" -> DebugState(DebugStatus.STEP_UNSUPPORTED, outputDelta = out)
                "exited" -> DebugState(DebugStatus.EXITED, arg?.toIntOrNull() ?: 0, outputDelta = out)
                "killed" -> DebugState(DebugStatus.KILLED, arg?.toIntOrNull() ?: 0, outputDelta = out)
                else -> DebugState(
                    DebugStatus.ERROR,
                    outputDelta = out,
                    message = header.removePrefix("error ").ifEmpty { "unknown debugger reply" },
                )
            }
        }
    }
}

package com.rockmary.armlab.engine

/**
 * JNI entry points implemented in app/src/main/cpp/ptrace_debugger.cpp.
 *
 * Thread affinity: ptrace requires every request to come from the thread that
 * forked the tracee. [DebugSession] is the only caller and pins everything but
 * [debugInterrupt] onto one dedicated thread — do not call these directly.
 *
 * debugStatus/debugStep/debugResume return one protocol frame:
 *   line 1 : "stopped <sig>" | "signalled <n>" | "exited <code>" |
 *            "killed <n>" | "stepunsupported" | "error <message>"
 *   then   : "breakpoint <hexaddr>"            (SIGTRAP stop at a breakpoint)
 *   then   : "REGS name=hex name=hex …"        (stopped/signalled)
 *   then   : "MEM <hexaddr>\n<hex bytes>"      (a memory watch is set; empty
 *            hex line when the address is unreadable)
 *   then   : "OUT\n<captured stdout+stderr>"   (when non-empty)
 */
internal object DebugBridge {
    init {
        // Same libarmlab.so as NativeBridge; loading twice is a harmless no-op,
        // but this keeps DebugBridge usable on its own.
        System.loadLibrary("armlab")
    }

    /**
     * Fork + PTRACE_TRACEME + execv; waits for the entry-point stop. Returns an
     * opaque native session handle, or 0 only on a non-ARM64 ABI (unsupported).
     * Start failures are stored in the session and reported by [debugStatus].
     */
    external fun debugStart(
        exePath: String,
        args: Array<String>,
        cwd: String,
        env: Array<String>,
    ): Long

    /** Frame for the current stop (used right after [debugStart]). */
    external fun debugStatus(handle: Long): String

    /** One PTRACE_SINGLESTEP, then wait for the next stop/exit. */
    external fun debugStep(handle: Long): String

    /** PTRACE_CONT until the next stop (breakpoint/signal) or exit. */
    external fun debugResume(handle: Long): String

    /**
     * Patch a trap opcode (arm64 `brk #0` / arm32 `bkpt #0`) over the
     * instruction at [addr] via PTRACE_POKETEXT, remembering the original.
     * Returns "ok" or "error <message>". Idempotent. Tracee must be stopped.
     */
    external fun debugSetBreakpoint(handle: Long, addr: Long): String

    /** Restore the original instruction at [addr]. Returns "ok" or "error …". */
    external fun debugClearBreakpoint(handle: Long, addr: Long): String

    /**
     * Watch [len] bytes at [addr] (clamped to 256; len <= 0 clears the watch):
     * every subsequent stop frame carries a MEM section with the bytes, read
     * from /proc/<pid>/mem. Call [debugStatus] for an immediate refresh.
     */
    external fun debugSetMemWatch(handle: Long, addr: Long, len: Int)

    /**
     * SIGKILL the tracee without freeing the session. Unlike everything else
     * this is safe from any thread — it is how a blocked continue is broken.
     */
    external fun debugInterrupt(handle: Long)

    /** Kill + reap the tracee and free the native session. Idempotent via [DebugSession]. */
    external fun debugStop(handle: Long)
}

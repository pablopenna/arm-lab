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
 *            "killed <n>" | "error <message>"
 *   line 2 : "REGS <34 hex values: x0..x30 sp pc pstate>"  (stopped/signalled)
 *   then   : "OUT\n<captured stdout+stderr>"               (when non-empty)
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

    /** PTRACE_CONT until the next stop/exit (continue-to-end for now). */
    external fun debugResume(handle: Long): String

    /**
     * SIGKILL the tracee without freeing the session. Unlike everything else
     * this is safe from any thread — it is how a blocked continue is broken.
     */
    external fun debugInterrupt(handle: Long)

    /** Kill + reap the tracee and free the native session. Idempotent via [DebugSession]. */
    external fun debugStop(handle: Long)
}

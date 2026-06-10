package com.rockmary.armlab.engine

/** Why the tracee is (or stopped) where it is after a debugger operation. */
enum class DebugStatus {
    /** Ptrace-stopped (entry point or after a single step); registers available. */
    STOPPED,

    /** Stopped by a real signal (e.g. SIGSEGV from bad asm); registers show the faulting state. */
    SIGNALLED,

    /** Exited normally; [DebugState.signal] carries the exit code. */
    EXITED,

    /** Terminated by a signal. */
    KILLED,

    /** Session error (failed to start, ended, or unsupported); see [DebugState.message]. */
    ERROR,
}

/**
 * AArch64 general-purpose register snapshot: x0..x30, sp, pc, pstate —
 * the fixed 34-value order of the native REGS protocol line.
 */
class Registers(val values: LongArray) {
    init {
        require(values.size == COUNT) { "expected $COUNT registers, got ${values.size}" }
    }

    val sp: Long get() = values[31]
    val pc: Long get() = values[32]
    val pstate: Long get() = values[33]

    /** Display name for index [i], matching the order of [values]. */
    fun name(i: Int): String = when (i) {
        31 -> "sp"
        32 -> "pc"
        33 -> "pstate"
        else -> "x$i"
    }

    companion object {
        const val COUNT = 34
    }
}

/** Parsed result of one debugger operation (start/step/continue). */
data class DebugState(
    val status: DebugStatus,
    /** Stop signal, termination signal, or exit code, depending on [status]. */
    val signal: Int = 0,
    /** Present when [status] is [DebugStatus.STOPPED] or [DebugStatus.SIGNALLED]. */
    val regs: Registers? = null,
    /** Tracee stdout/stderr captured since the previous operation. */
    val outputDelta: String = "",
    /** Human-readable detail for [DebugStatus.ERROR]. */
    val message: String? = null,
)

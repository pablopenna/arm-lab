package com.rockmary.armlab.engine

/** Why the tracee is (or stopped) where it is after a debugger operation. */
enum class DebugStatus {
    /** Ptrace-stopped (entry point or after a single step); registers available. */
    STOPPED,

    /** Stopped by a real signal (e.g. SIGSEGV from bad asm); registers show the faulting state. */
    SIGNALLED,

    /**
     * Single-step is unavailable on this kernel for the tracee's arch (the arm32
     * compat tracee returned EIO). The tracee is untouched and still stopped —
     * the UI disables Step but keeps Continue.
     */
    STEP_UNSUPPORTED,

    /** Exited normally; [DebugState.signal] carries the exit code. */
    EXITED,

    /** Terminated by a signal. */
    KILLED,

    /** Session error (failed to start, ended, or unsupported); see [DebugState.message]. */
    ERROR,
}

/**
 * A register snapshot, parsed from the self-describing native REGS line.
 * Arch-agnostic: ARM64 carries x0..x30/sp/pc/pstate, ARM32 r0..r15/cpsr.
 * [names] and [values] are parallel; ordering matches the native emission.
 */
class Registers(val names: List<String>, val values: LongArray) {
    init {
        require(names.size == values.size) { "names/values length mismatch" }
    }

    val count: Int get() = values.size

    /** True for the 64-bit register set (has a `pstate`); false for ARM32. */
    val is64: Boolean get() = names.contains("pstate")

    fun name(i: Int): String = names[i]
    operator fun get(i: Int): Long = values[i]

    /** Value of the named register, or null if absent. */
    fun byName(n: String): Long? = names.indexOf(n).takeIf { it >= 0 }?.let { values[it] }
}

/**
 * Bytes read from the tracee's memory watch at a stop. An empty [bytes] means
 * the watched address was unreadable (e.g. unmapped).
 */
class MemSnapshot(val addr: Long, val bytes: ByteArray)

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
    /** Address of the breakpoint this stop landed on, when it was one. */
    val breakpointHit: Long? = null,
    /** Contents of the active memory watch at this stop, when one is set. */
    val memory: MemSnapshot? = null,
)

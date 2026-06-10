package com.rockmary.armlab.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.DebugSession
import com.rockmary.armlab.engine.DebugState
import com.rockmary.armlab.engine.DebugStatus
import com.rockmary.armlab.engine.LineMap
import com.rockmary.armlab.engine.MemSnapshot
import com.rockmary.armlab.engine.Registers
import kotlinx.coroutines.launch

/** Drives one [DebugSession] and exposes its state to [DebuggerScreen]. */
class DebugViewModel : ViewModel() {

    var archLabel by mutableStateOf("")
        private set
    var statusText by mutableStateOf("")
        private set
    var regs by mutableStateOf<Registers?>(null)
        private set

    /** Indices into [Registers.values] that changed on the last stop. */
    var changed by mutableStateOf<Set<Int>>(emptySet())
        private set
    var console by mutableStateOf("")
        private set
    var isBusy by mutableStateOf(false)
        private set

    /** True while the tracee is stopped and alive (gates Continue and Stop). */
    var isStopped by mutableStateOf(false)
        private set

    /** False once the kernel reports single-step unavailable (gates Step). */
    var stepSupported by mutableStateOf(true)
        private set

    /** Caption shown when [stepSupported] is false. */
    var stepNote by mutableStateOf<String?>(null)
        private set

    /** Non-null when debugging cannot run at all (e.g. a 32-bit-only device). */
    var unsupported by mutableStateOf<String?>(null)
        private set

    /** The debugged program's source, split into lines for the source pane. */
    var sourceLines by mutableStateOf<List<String>>(emptyList())
        private set

    /** 1-based source lines with an active breakpoint. */
    var breakpoints by mutableStateOf<Set<Int>>(emptySet())
        private set

    /** 1-based source line the pc is on at the current stop, if known. */
    var currentLine by mutableStateOf<Int?>(null)
        private set

    /** Memory-inspector address input (hex, or the shortcuts "sp"/"pc"). */
    var memInput by mutableStateOf("sp")

    /** Last memory read; auto-refreshes on every stop while a watch is set. */
    var memory by mutableStateOf<MemSnapshot?>(null)
        private set
    var memError by mutableStateOf<String?>(null)
        private set

    private var session: DebugSession? = null
    private var lineMap by mutableStateOf(LineMap.EMPTY)
    private var stepCount = 0

    /** True when [line] holds an instruction a breakpoint can be set on. */
    fun lineHasAddr(line: Int): Boolean = lineMap.addrForLine(line) != null

    /** Assembles [source] and launches it under ptrace, stopped at `_start`. */
    fun start(context: Context, source: String, arch: ArchMode) {
        stop(quiet = true)
        archLabel = arch.label
        regs = null
        changed = emptySet()
        console = ""
        stepCount = 0
        isStopped = false
        stepSupported = true
        stepNote = null
        unsupported = null
        sourceLines = source.lines()
        breakpoints = emptySet()
        currentLine = null
        lineMap = LineMap.EMPTY
        memory = null
        memError = null
        statusText = "Assembling…"
        isBusy = true
        val appContext = context.applicationContext
        viewModelScope.launch {
            DebugSession.start(appContext, source, arch).fold(
                onSuccess = { s ->
                    session = s
                    lineMap = s.lineMap
                    apply(s.initialState)
                },
                onFailure = { e ->
                    val msg = e.message ?: "unknown error"
                    // Whole-device incapability (e.g. a 32-bit-only phone) → full
                    // message; assemble/link errors → console.
                    if ("ARM64" in msg) {
                        unsupported = msg
                    } else {
                        statusText = "Failed to start"
                        console = msg
                    }
                },
            )
            isBusy = false
        }
    }

    /** Execute exactly one instruction. */
    fun step() {
        if (!stepSupported) return
        doOp { it.step() }
    }

    /** Run until the next breakpoint/signal or the end of the program. */
    fun continueToEnd() = doOp { it.continueToEnd() }

    /** Set/remove a breakpoint on a tapped 1-based source [line]. */
    fun toggleBreakpoint(line: Int) {
        val s = session ?: return
        val addr = lineMap.addrForLine(line) ?: return
        if (isBusy || !isStopped) return // ptrace pokes need a stopped tracee
        isBusy = true
        viewModelScope.launch {
            val removing = line in breakpoints
            val err = if (removing) s.clearBreakpoint(addr) else s.setBreakpoint(addr)
            if (err == null) {
                breakpoints = if (removing) breakpoints - line else breakpoints + line
            } else {
                statusText = "Breakpoint failed: $err"
            }
            isBusy = false
        }
    }

    /** Read [memInput] as an address (hex or "sp"/"pc") and watch 128 bytes there. */
    fun readMemory() {
        val s = session ?: return
        if (isBusy || !isStopped) return
        val addr = parseAddr(memInput.trim()) ?: run {
            memError = "Bad address: \"${memInput.trim()}\" (hex, sp or pc)"
            return
        }
        isBusy = true
        viewModelScope.launch {
            val state = s.watchMemory(addr, 128)
            // Consume only the memory part: this frame is a re-read of the same
            // stop, not a new one (don't touch step count or reg highlights).
            if (state.memory != null) {
                memory = state.memory
                memError = null
            } else {
                memError = state.message ?: "memory read failed"
            }
            isBusy = false
        }
    }

    private fun parseAddr(text: String): Long? = when (text.lowercase()) {
        "sp", "pc" -> regs?.byName(text.lowercase())
        else -> text.lowercase().removePrefix("0x").toULongOrNull(16)?.toLong()
    }

    /** Kill the tracee and end the session. Safe to call at any time. */
    fun stop(quiet: Boolean = false) {
        val s = session ?: return
        session = null
        s.destroy()
        if (!quiet) {
            statusText = "Session stopped"
            isStopped = false
            currentLine = null
        }
    }

    override fun onCleared() {
        session?.destroy()
        session = null
    }

    private fun doOp(op: suspend (DebugSession) -> DebugState) {
        val s = session ?: return
        if (isBusy || !isStopped) return
        isBusy = true
        viewModelScope.launch {
            apply(op(s))
            isBusy = false
        }
    }

    private fun apply(state: DebugState) {
        console += state.outputDelta
        state.regs?.let { new ->
            changed = regs?.let { old ->
                val n = minOf(old.count, new.count)
                (0 until n).filter { old.values[it] != new.values[it] }.toSet()
            } ?: emptySet()
            regs = new
        }
        state.memory?.let { memory = it }
        currentLine = when (state.status) {
            DebugStatus.STOPPED, DebugStatus.SIGNALLED, DebugStatus.STEP_UNSUPPORTED ->
                state.regs?.byName("pc")?.let { lineMap.lineForAddr(it) } ?: currentLine
            else -> null
        }
        when (state.status) {
            DebugStatus.STOPPED -> {
                statusText = if (state.breakpointHit != null) {
                    "Breakpoint @ ${hex(state.breakpointHit)}"
                } else {
                    "Stopped @ ${hex(state.regs?.byName("pc"))} (step $stepCount)"
                }
                stepCount++
                isStopped = true
            }
            DebugStatus.SIGNALLED -> {
                statusText = "${sigName(state.signal)} @ ${hex(state.regs?.byName("pc"))}"
                isStopped = true // stepping delivers the signal (usually fatal)
            }
            DebugStatus.STEP_UNSUPPORTED -> {
                // Tracee untouched; keep it stopped but turn Step off.
                stepSupported = false
                stepNote = "Single-step isn't available for ARM32 on this " +
                    "device's kernel — use Continue to run."
                isStopped = true
            }
            DebugStatus.EXITED -> {
                statusText = "Exited with code ${state.signal}"
                isStopped = false
            }
            DebugStatus.KILLED -> {
                statusText = "Killed by ${sigName(state.signal)}"
                isStopped = false
            }
            DebugStatus.ERROR -> {
                statusText = state.message ?: "debugger error"
                isStopped = false
            }
        }
    }

    private fun hex(v: Long?) = if (v == null) "?" else "0x%x".format(v)

    private fun sigName(n: Int) = when (n) {
        4 -> "SIGILL"
        5 -> "SIGTRAP"
        6 -> "SIGABRT"
        7 -> "SIGBUS"
        8 -> "SIGFPE"
        9 -> "SIGKILL"
        11 -> "SIGSEGV"
        else -> "signal $n"
    }
}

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

    private var session: DebugSession? = null
    private var stepCount = 0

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
        statusText = "Assembling…"
        isBusy = true
        val appContext = context.applicationContext
        viewModelScope.launch {
            DebugSession.start(appContext, source, arch).fold(
                onSuccess = { s ->
                    session = s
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

    /** Run until the program stops or ends. */
    fun continueToEnd() = doOp { it.continueToEnd() }

    /** Kill the tracee and end the session. Safe to call at any time. */
    fun stop(quiet: Boolean = false) {
        val s = session ?: return
        session = null
        s.destroy()
        if (!quiet) {
            statusText = "Session stopped"
            isStopped = false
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
        when (state.status) {
            DebugStatus.STOPPED -> {
                statusText = "Stopped @ ${hex(state.regs?.byName("pc"))} (step $stepCount)"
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

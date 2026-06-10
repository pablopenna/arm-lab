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

    /** True while the tracee is stopped and can be stepped/continued. */
    var canStep by mutableStateOf(false)
        private set

    /** Non-null when debugging is unavailable for the chosen arch (ARM32). */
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
        canStep = false
        unsupported = null
        if (arch != ArchMode.ARM64) {
            // ARM32 kernels have no PTRACE_SINGLESTEP; software stepping is a
            // future task. Never start a session — show the message instead.
            unsupported = "Debugging is not yet supported for ${arch.label}.\n" +
                "Switch to ARM64 to step through code."
            statusText = ""
            return
        }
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
                    statusText = "Failed to start"
                    console = e.message ?: "unknown error"
                },
            )
            isBusy = false
        }
    }

    /** Execute exactly one instruction. */
    fun step() = doOp { it.step() }

    /** Run until the program stops or ends. */
    fun continueToEnd() = doOp { it.continueToEnd() }

    /** Kill the tracee and end the session. Safe to call at any time. */
    fun stop(quiet: Boolean = false) {
        val s = session ?: return
        session = null
        s.destroy()
        if (!quiet) {
            statusText = "Session stopped"
            canStep = false
        }
    }

    override fun onCleared() {
        session?.destroy()
        session = null
    }

    private fun doOp(op: suspend (DebugSession) -> DebugState) {
        val s = session ?: return
        if (isBusy || !canStep) return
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
                (0 until Registers.COUNT).filter { old.values[it] != new.values[it] }.toSet()
            } ?: emptySet()
            regs = new
        }
        when (state.status) {
            DebugStatus.STOPPED -> {
                statusText = "Stopped @ ${hex(state.regs?.pc)} (step $stepCount)"
                stepCount++
                canStep = true
            }
            DebugStatus.SIGNALLED -> {
                statusText = "${sigName(state.signal)} @ ${hex(state.regs?.pc)}"
                canStep = true // stepping delivers the signal (usually fatal)
            }
            DebugStatus.EXITED -> {
                statusText = "Exited with code ${state.signal}"
                canStep = false
            }
            DebugStatus.KILLED -> {
                statusText = "Killed by ${sigName(state.signal)}"
                canStep = false
            }
            DebugStatus.ERROR -> {
                statusText = state.message ?: "debugger error"
                canStep = false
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

package com.rockmary.armlab

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rockmary.armlab.ui.AsmViewModel
import com.rockmary.armlab.ui.DebugViewModel
import com.rockmary.armlab.ui.DebuggerScreen
import com.rockmary.armlab.ui.EditorScreen
import com.rockmary.armlab.ui.theme.ARMLabTheme

private enum class Screen { Editor, Debugger }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ARMLabTheme {
                val asmVm: AsmViewModel = viewModel()
                val debugVm: DebugViewModel = viewModel()
                var screen by rememberSaveable { mutableStateOf(Screen.Editor) }
                when (screen) {
                    Screen.Editor -> EditorScreen(
                        vm = asmVm,
                        onDebug = { source, arch ->
                            debugVm.start(applicationContext, source, arch)
                            screen = Screen.Debugger
                        },
                    )
                    Screen.Debugger -> DebuggerScreen(
                        vm = debugVm,
                        onBack = {
                            debugVm.stop(quiet = true)
                            screen = Screen.Editor
                        },
                    )
                }
            }
        }
    }
}

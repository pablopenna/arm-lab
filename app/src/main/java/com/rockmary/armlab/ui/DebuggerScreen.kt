package com.rockmary.armlab.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rockmary.armlab.engine.Registers

/**
 * Single-step debugger: step/continue/stop controls, live register grid with
 * changed-since-last-step highlighting, and the tracee's console output.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebuggerScreen(vm: DebugViewModel = viewModel(), onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Debug — ${vm.archLabel}") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        val unsupported = vm.unsupported
        if (unsupported != null) {
            Box(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    unsupported,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = vm::step,
                    enabled = vm.isStopped && vm.stepSupported && !vm.isBusy,
                ) {
                    Text("Step")
                }
                OutlinedButton(onClick = vm::continueToEnd, enabled = vm.isStopped && !vm.isBusy) {
                    Text("Continue")
                }
                OutlinedButton(onClick = { vm.stop() }, enabled = vm.isStopped) {
                    Text("Stop")
                }
                if (vm.isBusy) {
                    Spacer(Modifier.width(4.dp))
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(18.dp)
                            .align(Alignment.CenterVertically),
                        strokeWidth = 2.dp,
                    )
                }
            }

            Text(
                vm.statusText,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
            )

            vm.stepNote?.let { note ->
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text("Registers", style = MaterialTheme.typography.labelMedium)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1.4f),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                val regs = vm.regs
                if (regs == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("— no registers yet —", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    RegisterGrid(regs, vm.changed)
                }
            }

            Text("Console", style = MaterialTheme.typography.labelMedium)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                SelectionContainer {
                    Text(
                        text = vm.console.ifEmpty { "— no output yet —" },
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun RegisterGrid(regs: Registers, changed: Set<Int>) {
    // 10sp keeps a full 16-digit value on one line in a half-width cell.
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        lineHeight = 16.sp,
    )
    val digits = if (regs.is64) 16 else 8
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items((0 until regs.count).toList()) { i ->
            val highlight = i in changed
            val color = if (highlight) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
            val weight = if (highlight) FontWeight.Bold else FontWeight.Normal
            Row {
                Text(
                    regs.name(i),
                    modifier = Modifier.width(44.dp),
                    style = style,
                    color = color,
                    fontWeight = weight,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    "%0${digits}x".format(regs[i]),
                    style = style,
                    color = color,
                    fontWeight = weight,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

package com.rockmary.armlab.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rockmary.armlab.engine.MemSnapshot
import com.rockmary.armlab.engine.Registers

/**
 * Single-step debugger: a source pane with tap-to-toggle breakpoints and a
 * pc-line highlight, step/continue/stop controls, and a tabbed panel with the
 * live register grid (changed-since-last-step highlighting), a memory
 * inspector, and the tracee's console output.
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1.2f),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                SourcePane(vm)
            }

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

            var tab by rememberSaveable { mutableStateOf(0) }
            TabRow(selectedTabIndex = tab) {
                listOf("Registers", "Memory", "Console").forEachIndexed { i, title ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = { Text(title, style = MaterialTheme.typography.labelMedium) },
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                when (tab) {
                    0 -> {
                        val regs = vm.regs
                        if (regs == null) {
                            CenteredHint("— no registers yet —")
                        } else {
                            RegisterGrid(regs, vm.changed)
                        }
                    }
                    1 -> MemoryPanel(vm)
                    else -> SelectionContainer {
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
}

/**
 * The debugged source with a breakpoint gutter: tap an instruction line to
 * toggle its breakpoint; the line the pc is on is highlighted and kept
 * scrolled into view.
 */
@Composable
private fun SourcePane(vm: DebugViewModel) {
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 17.sp,
    )
    val listState = rememberLazyListState()
    LaunchedEffect(vm.currentLine) {
        val idx = (vm.currentLine ?: return@LaunchedEffect) - 1
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == idx }) {
            listState.animateScrollToItem(maxOf(0, idx - 3))
        }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(vertical = 6.dp)) {
        itemsIndexed(vm.sourceLines) { i, text ->
            val line = i + 1
            val isCurrent = line == vm.currentLine
            val hasBp = line in vm.breakpoints
            val canToggle = vm.isStopped && !vm.isBusy && vm.lineHasAddr(line)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .clickable(enabled = canToggle) { vm.toggleBreakpoint(line) }
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    if (hasBp) "●" else " ",
                    modifier = Modifier.width(14.dp),
                    style = style,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    "%3d".format(line),
                    modifier = Modifier.width(28.dp),
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    (if (isCurrent) "▶ " else "  ") + text,
                    style = style,
                    color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** Hex/ASCII dump of the watched memory range, with an address input. */
@Composable
private fun MemoryPanel(vm: DebugViewModel) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = vm.memInput,
                onValueChange = { vm.memInput = it },
                modifier = Modifier.weight(1f),
                label = { Text("Address (hex, sp or pc)") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
            Button(onClick = vm::readMemory, enabled = vm.isStopped && !vm.isBusy) {
                Text("Read")
            }
        }
        vm.memError?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        val mem = vm.memory
        if (mem == null) {
            CenteredHint("— no memory read yet —")
        } else {
            SelectionContainer {
                Text(
                    text = hexDump(mem),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 8.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    lineHeight = 16.sp,
                    maxLines = Int.MAX_VALUE,
                    softWrap = false,
                )
            }
        }
    }
}

/** 8 bytes per row: "00010054  01 00 a0 e3 24 10 9f e5  |....$...|". */
private fun hexDump(mem: MemSnapshot): String {
    if (mem.bytes.isEmpty()) return "<address 0x%x is not readable>".format(mem.addr)
    return buildString {
        for (rowStart in mem.bytes.indices step 8) {
            val row = mem.bytes.copyOfRange(rowStart, minOf(rowStart + 8, mem.bytes.size))
            append("%08x  ".format(mem.addr + rowStart))
            for (i in 0 until 8) {
                append(if (i < row.size) "%02x ".format(row[i]) else "   ")
            }
            append(" |")
            for (b in row) {
                val c = b.toInt().toChar()
                append(if (c.code in 0x20..0x7e) c else '.')
            }
            append("|\n")
        }
    }
}

@Composable
private fun CenteredHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodySmall)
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

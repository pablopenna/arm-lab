package com.rockmary.armlab.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rockmary.armlab.engine.ArchMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    vm: AsmViewModel = viewModel(),
    onDebug: (source: String, arch: ArchMode) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = { if (!fullscreen) TopAppBar(title = { Text("ARM Lab") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!fullscreen) SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ArchMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = vm.arch == mode,
                        onClick = { vm.onArchChange(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, ArchMode.entries.size),
                        enabled = !vm.isRunning,
                    ) { Text(mode.label) }
                }
            }

            if (!fullscreen) SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                EditorMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = vm.editorMode == mode,
                        onClick = { vm.onModeChange(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, EditorMode.entries.size),
                        enabled = !vm.isRunning,
                    ) { Text(mode.label) }
                }
            }

            EditorHeader(
                title = if (vm.editorMode == EditorMode.Text) "Assembly" else "Blocks",
                fullscreen = fullscreen,
                onToggle = { fullscreen = !fullscreen },
            )

            when (vm.editorMode) {
                EditorMode.Text -> OutlinedTextField(
                    value = vm.source,
                    onValueChange = vm::onSourceChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                )

                EditorMode.Blocks -> BlockEditor(
                    arch = vm.arch,
                    blocks = vm.blocks,
                    onBlocksChange = vm::onBlocksChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }

            var menuOpen by remember { mutableStateOf(false) }
            var confirmRemoveComments by remember { mutableStateOf(false) }
            if (!fullscreen) Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = !vm.isRunning && vm.editorMode == EditorMode.Text,
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Editor menu")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Format") },
                            onClick = {
                                menuOpen = false
                                vm.formatSource()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Remove comments") },
                            onClick = {
                                menuOpen = false
                                confirmRemoveComments = true
                            },
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { onDebug(vm.effectiveSource, vm.arch) },
                    enabled = !vm.isRunning,
                ) {
                    Text("Debug")
                }
                Button(
                    onClick = { vm.run(context) },
                    enabled = !vm.isRunning,
                ) {
                    if (vm.isRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Run")
                }
            }

            if (confirmRemoveComments) {
                AlertDialog(
                    onDismissRequest = { confirmRemoveComments = false },
                    title = { Text("Remove comments?") },
                    text = {
                        Text(
                            "All comments will be removed from the code. " +
                                "This action cannot be undone."
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                vm.removeComments()
                                confirmRemoveComments = false
                            },
                        ) { Text("Remove") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmRemoveComments = false }) { Text("Cancel") }
                    },
                )
            }

            if (!fullscreen) Text("Output", style = MaterialTheme.typography.labelMedium)
            if (!fullscreen) Surface(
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
private fun EditorHeader(title: String, fullscreen: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onToggle) {
            Text(if (fullscreen) "Exit full screen" else "Full screen")
        }
    }
}

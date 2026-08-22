package com.rockmary.armlab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.rockmary.armlab.engine.ArchMode
import com.rockmary.armlab.engine.AsmBlock
import com.rockmary.armlab.engine.BlockProgram
import com.rockmary.armlab.engine.Operand
import kotlin.math.roundToInt

private val SETUP = Color(0xFFB08D2F)
private val MOVE = Color(0xFF4A7FB5)
private val DATA = Color(0xFF3F9E86)
private val CONTROL = Color(0xFFB0752F)

private fun accent(block: AsmBlock): Color = when (block) {
    is AsmBlock.Label, is AsmBlock.Branch, is AsmBlock.Svc -> CONTROL
    is AsmBlock.Ascii -> DATA
    is AsmBlock.MovImm, is AsmBlock.MovReg, is AsmBlock.LoadAddr -> MOVE
    is AsmBlock.BinOp, is AsmBlock.Cmp, is AsmBlock.Mem -> SETUP
}

@Composable
fun BlockEditor(
    arch: ArchMode,
    blocks: List<AsmBlock>,
    onBlocksChange: (List<AsmBlock>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val currentBlocks by rememberUpdatedState(blocks)
    val currentOnChange by rememberUpdatedState(onBlocksChange)
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    val spacing = 6.dp
    val spacingPx = with(LocalDensity.current) { spacing.toPx() }

    Column(modifier = modifier) {
        PaletteBar(arch = arch, blocks = blocks, onBlocksChange = onBlocksChange)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) {
            itemsIndexed(blocks, key = { _, block -> block.id }) { index, block ->
                val dragging = draggingId == block.id
                BlockRow(
                    arch = arch,
                    block = block,
                    dragging = dragging,
                    offsetY = if (dragging) dragOffset else 0f,
                    onChange = { updated ->
                        currentOnChange(currentBlocks.toMutableList().also { it[index] = updated })
                    },
                    onDelete = {
                        currentOnChange(currentBlocks.filter { it.id != block.id })
                    },
                    // Keyed by id, not index: reordering changes the index, and a
                    // changed pointerInput key restarts the detector and cancels
                    // the drag after a single move.
                    dragModifier = Modifier.pointerInput(block.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingId = block.id
                                dragOffset = 0f
                            },
                            onDragEnd = { draggingId = null; dragOffset = 0f },
                            onDragCancel = { draggingId = null; dragOffset = 0f },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                val list = currentBlocks
                                val from = list.indexOfFirst { it.id == block.id }
                                val pitch = listState.layoutInfo.visibleItemsInfo
                                    .firstOrNull { it.index == from }
                                    ?.size?.toFloat()?.plus(spacingPx)
                                if (from >= 0 && pitch != null && pitch > 0f) {
                                    val steps = (dragOffset / pitch).roundToInt()
                                    val to = (from + steps).coerceIn(0, list.lastIndex)
                                    if (to != from) {
                                        currentOnChange(list.move(from, to))
                                        dragOffset -= (to - from) * pitch
                                    }
                                }
                            },
                        )
                    },
                )
            }
        }
    }
}

private fun <T> List<T>.move(from: Int, to: Int): List<T> =
    toMutableList().apply { add(to, removeAt(from)) }

@Composable
private fun PaletteBar(
    arch: ArchMode,
    blocks: List<AsmBlock>,
    onBlocksChange: (List<AsmBlock>) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val nextId = (blocks.maxOfOrNull { it.id } ?: 0L) + 1
    val regs = BlockProgram.registers(arch)

    val palette: List<Pair<String, AsmBlock>> = listOf(
        "mov reg, #imm" to AsmBlock.MovImm(nextId, regs[0], 0),
        "mov reg, reg" to AsmBlock.MovReg(nextId, regs[0], regs[1]),
        "add / sub" to AsmBlock.BinOp(nextId, "add", regs[0], regs[0], Operand.Imm(1)),
        "cmp" to AsmBlock.Cmp(nextId, regs[0], Operand.Imm(0)),
        "address of label" to AsmBlock.LoadAddr(nextId, regs[0], "msg"),
        "ldr / str [reg, #off]" to AsmBlock.Mem(nextId, "ldr", regs[0], "sp", 0),
        "branch" to AsmBlock.Branch(nextId, "b", "loop"),
        "svc #0" to AsmBlock.Svc(nextId),
        "label" to AsmBlock.Label(nextId, "loop"),
        ".ascii string" to AsmBlock.Ascii(nextId, "msg", "Hello", true),
    )

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            OutlinedButton(onClick = { open = true }) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Add block")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                palette.forEach { (label, block) ->
                    DropdownMenuItem(
                        text = { Text(label, fontFamily = FontFamily.Monospace) },
                        onClick = {
                            open = false
                            onBlocksChange(blocks + block)
                        },
                    )
                }
            }
        }
        if (blocks.isNotEmpty()) {
            OutlinedButton(onClick = { onBlocksChange(emptyList()) }) { Text("Clear") }
        }
        OutlinedButton(onClick = { onBlocksChange(BlockProgram.helloWorld(arch)) }) {
            Text("Hello world")
        }
    }
}

@Composable
private fun BlockRow(
    arch: ArchMode,
    block: AsmBlock,
    dragging: Boolean,
    offsetY: Float,
    onChange: (AsmBlock) -> Unit,
    onDelete: () -> Unit,
    dragModifier: Modifier,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 1f else 0f)
            .offset { IntOffset(0, offsetY.roundToInt()) },
        shape = RoundedCornerShape(8.dp),
        tonalElevation = if (dragging) 8.dp else 1.dp,
        shadowElevation = if (dragging) 8.dp else 0.dp,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(6.dp)
                    .size(width = 6.dp, height = 44.dp)
                    .background(accent(block)),
            )
            Icon(
                Icons.Default.Menu,
                contentDescription = "Reorder",
                modifier = dragModifier.padding(horizontal = 8.dp).size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BlockFields(arch, block, onChange)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Close, contentDescription = "Delete block",
                    modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun BlockFields(arch: ArchMode, block: AsmBlock, onChange: (AsmBlock) -> Unit) {
    val regs = BlockProgram.registers(arch)
    when (block) {
        is AsmBlock.Label -> {
            TextSlot(block.name) { onChange(block.copy(name = it)) }
            Mono(":")
        }
        is AsmBlock.MovImm -> {
            Mono("mov ")
            Picker(block.reg, regs) { onChange(block.copy(reg = it)) }
            Mono(", #")
            NumberSlot(block.value) { onChange(block.copy(value = it)) }
        }
        is AsmBlock.MovReg -> {
            Mono("mov ")
            Picker(block.dst, regs) { onChange(block.copy(dst = it)) }
            Mono(", ")
            Picker(block.src, regs) { onChange(block.copy(src = it)) }
        }
        is AsmBlock.BinOp -> {
            Picker(block.op, BlockProgram.BINOPS) { onChange(block.copy(op = it)) }
            Mono(" ")
            Picker(block.dst, regs) { onChange(block.copy(dst = it)) }
            Mono(", ")
            Picker(block.lhs, regs) { onChange(block.copy(lhs = it)) }
            Mono(", ")
            OperandSlot(block.rhs, regs) { onChange(block.copy(rhs = it)) }
        }
        is AsmBlock.Cmp -> {
            Mono("cmp ")
            Picker(block.lhs, regs) { onChange(block.copy(lhs = it)) }
            Mono(", ")
            OperandSlot(block.rhs, regs) { onChange(block.copy(rhs = it)) }
        }
        is AsmBlock.LoadAddr -> {
            Mono(if (arch == ArchMode.ARM64) "adr " else "ldr ")
            Picker(block.reg, regs) { onChange(block.copy(reg = it)) }
            Mono(if (arch == ArchMode.ARM64) ", " else ", =")
            TextSlot(block.label) { onChange(block.copy(label = it)) }
        }
        is AsmBlock.Mem -> {
            Picker(block.op, BlockProgram.MEMOPS) { onChange(block.copy(op = it)) }
            Mono(" ")
            Picker(block.reg, regs) { onChange(block.copy(reg = it)) }
            Mono(", [")
            Picker(block.base, regs) { onChange(block.copy(base = it)) }
            Mono(", #")
            NumberSlot(block.offset) { onChange(block.copy(offset = it)) }
            Mono("]")
        }
        is AsmBlock.Branch -> {
            Picker(block.op, BlockProgram.BRANCHES) { onChange(block.copy(op = it)) }
            Mono(" ")
            TextSlot(block.label) { onChange(block.copy(label = it)) }
        }
        is AsmBlock.Svc -> Mono("svc #0")
        is AsmBlock.Ascii -> {
            TextSlot(block.label) { onChange(block.copy(label = it)) }
            Mono(": .ascii \"")
            TextSlot(block.text) { onChange(block.copy(text = it)) }
            Mono("\"")
            Checkbox(
                checked = block.newline,
                onCheckedChange = { onChange(block.copy(newline = it)) },
                modifier = Modifier.size(28.dp),
            )
            Mono("\\n")
        }
    }
}

@Composable
private fun Mono(text: String) = Text(
    text = text,
    fontFamily = FontFamily.Monospace,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun Picker(value: String, options: List<String>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clickable { open = true }
                .background(
                    MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mono(value)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null,
                modifier = Modifier.size(14.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option, fontFamily = FontFamily.Monospace) },
                    onClick = { open = false; onPick(option) },
                )
            }
        }
    }
}

@Composable
private fun TextSlot(value: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp)
            .width((value.length.coerceAtLeast(3) * 9).dp),
    )
}

@Composable
private fun NumberSlot(value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    BasicTextField(
        value = text,
        onValueChange = { entered ->
            text = entered.filter { it.isDigit() || it == '-' }
            onChange(text.toIntOrNull() ?: 0)
        },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp)
            .width((text.length.coerceAtLeast(2) * 9).dp),
    )
}

@Composable
private fun OperandSlot(operand: Operand, regs: List<String>, onChange: (Operand) -> Unit) {
    when (operand) {
        is Operand.Imm -> {
            Mono("#")
            NumberSlot(operand.value) { onChange(Operand.Imm(it)) }
            SwapOperand("reg") { onChange(Operand.Reg(regs.first())) }
        }
        is Operand.Reg -> {
            Picker(operand.name, regs) { onChange(Operand.Reg(it)) }
            SwapOperand("imm") { onChange(Operand.Imm(0)) }
        }
    }
}

@Composable
private fun SwapOperand(label: String, onClick: () -> Unit) {
    Text(
        text = " ($label)",
        style = MaterialTheme.typography.labelSmall.copy(
            textDecoration = TextDecoration.Underline,
        ),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 2.dp),
    )
}

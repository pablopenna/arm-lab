package com.rockmary.armlab.engine

/**
 * The block model behind the visual block editor.
 *
 * Deliberately narrower than a general block language: a program is one flat list
 * of statements inside `_start`, and the only nesting is a single operand slot on
 * [AsmBlock.BinOp] and [AsmBlock.Cmp]. That is what makes a plain list UI enough.
 *
 * Generation is one-way: blocks produce assembly text, never the reverse.
 */
sealed interface Operand {
    data class Reg(val name: String) : Operand
    data class Imm(val value: Int) : Operand

    fun render(): String = when (this) {
        is Reg -> name
        is Imm -> "#$value"
    }
}

sealed class AsmBlock {
    abstract val id: Long

    data class Label(override val id: Long, val name: String = "loop") : AsmBlock()

    data class MovImm(
        override val id: Long,
        val reg: String,
        val value: Int = 0,
    ) : AsmBlock()

    data class MovReg(override val id: Long, val dst: String, val src: String) : AsmBlock()

    data class BinOp(
        override val id: Long,
        val op: String = "add",
        val dst: String,
        val lhs: String,
        val rhs: Operand = Operand.Imm(1),
    ) : AsmBlock()

    data class Cmp(
        override val id: Long,
        val lhs: String,
        val rhs: Operand = Operand.Imm(0),
    ) : AsmBlock()

    data class LoadAddr(
        override val id: Long,
        val reg: String,
        val label: String = "msg",
    ) : AsmBlock()

    data class Mem(
        override val id: Long,
        val op: String = "ldr",
        val reg: String,
        val base: String,
        val offset: Int = 0,
    ) : AsmBlock()

    data class Branch(
        override val id: Long,
        val op: String = "b",
        val label: String = "loop",
    ) : AsmBlock()

    data class Svc(override val id: Long) : AsmBlock()

    data class Ascii(
        override val id: Long,
        val label: String = "msg",
        val text: String = "Hello",
        val newline: Boolean = true,
    ) : AsmBlock()
}

object BlockProgram {

    private const val INDENT = "    "

    val BINOPS = listOf("add", "sub")
    val MEMOPS = listOf("ldr", "str")
    val BRANCHES = listOf("b", "bl", "beq", "bne", "blt", "bgt")

    fun registers(arch: ArchMode): List<String> = when (arch) {
        ArchMode.ARM64 -> (0..30).map { "x$it" } + "sp"
        ArchMode.ARM32 -> (0..15).map { "r$it" } + "sp"
    }

    /** x5 becomes r5; a register with no counterpart falls back to the first. */
    fun remapRegister(name: String, arch: ArchMode): String {
        val available = registers(arch)
        if (name in available) return name
        val digits = name.dropWhile { !it.isDigit() }
        val renamed = available.first().first() + digits
        return if (digits.isNotEmpty() && renamed in available) renamed else available.first()
    }

    fun remap(blocks: List<AsmBlock>, arch: ArchMode): List<AsmBlock> =
        blocks.map { block ->
            fun r(name: String) = remapRegister(name, arch)
            fun o(operand: Operand) = when (operand) {
                is Operand.Reg -> Operand.Reg(r(operand.name))
                is Operand.Imm -> operand
            }
            when (block) {
                is AsmBlock.MovImm -> block.copy(reg = r(block.reg))
                is AsmBlock.MovReg -> block.copy(dst = r(block.dst), src = r(block.src))
                is AsmBlock.BinOp ->
                    block.copy(dst = r(block.dst), lhs = r(block.lhs), rhs = o(block.rhs))
                is AsmBlock.Cmp -> block.copy(lhs = r(block.lhs), rhs = o(block.rhs))
                is AsmBlock.LoadAddr -> block.copy(reg = r(block.reg))
                is AsmBlock.Mem -> block.copy(reg = r(block.reg), base = r(block.base))
                is AsmBlock.Label, is AsmBlock.Branch, is AsmBlock.Svc, is AsmBlock.Ascii -> block
            }
        }

    fun generate(blocks: List<AsmBlock>, arch: ArchMode): String {
        if (blocks.isEmpty()) return ""
        val body = blocks.joinToString("\n") { render(it, arch) }
        return ".global _start\n.text\n_start:\n$body\n"
    }

    private fun render(block: AsmBlock, arch: ArchMode): String = when (block) {
        is AsmBlock.Label -> "${block.name}:"
        is AsmBlock.MovImm -> "${INDENT}mov ${block.reg}, #${block.value}"
        is AsmBlock.MovReg -> "${INDENT}mov ${block.dst}, ${block.src}"
        is AsmBlock.BinOp ->
            "$INDENT${block.op} ${block.dst}, ${block.lhs}, ${block.rhs.render()}"
        is AsmBlock.Cmp -> "${INDENT}cmp ${block.lhs}, ${block.rhs.render()}"
        is AsmBlock.LoadAddr -> INDENT + when (arch) {
            ArchMode.ARM64 -> "adr ${block.reg}, ${block.label}"
            ArchMode.ARM32 -> "ldr ${block.reg}, =${block.label}"
        }
        is AsmBlock.Mem ->
            "$INDENT${block.op} ${block.reg}, [${block.base}, #${block.offset}]"
        is AsmBlock.Branch -> "$INDENT${block.op} ${block.label}"
        is AsmBlock.Svc -> "${INDENT}svc #0"
        is AsmBlock.Ascii -> {
            val text = if (block.newline) block.text + "\\n" else block.text
            "${block.label}:\n$INDENT.ascii \"$text\""
        }
    }

    /** The seeded hello-world, as blocks — the palette's starting point. */
    fun helloWorld(arch: ArchMode): List<AsmBlock> {
        var next = 0L
        fun id() = next++
        val r = registers(arch)
        val sys = if (arch == ArchMode.ARM64) "x8" else "r7"
        val write = if (arch == ArchMode.ARM64) 64 else 4
        val exit = if (arch == ArchMode.ARM64) 93 else 1
        val text = if (arch == ArchMode.ARM64) "Hello, ARM64" else "Hello, ARM32"
        return listOf(
            AsmBlock.MovImm(id(), r[0], 1),
            AsmBlock.LoadAddr(id(), r[1], "msg"),
            AsmBlock.MovImm(id(), r[2], 13),
            AsmBlock.MovImm(id(), sys, write),
            AsmBlock.Svc(id()),
            AsmBlock.MovImm(id(), r[0], 0),
            AsmBlock.MovImm(id(), sys, exit),
            AsmBlock.Svc(id()),
            AsmBlock.Ascii(id(), "msg", text, newline = true),
        )
    }
}

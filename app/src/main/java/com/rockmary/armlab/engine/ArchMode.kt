package com.rockmary.armlab.engine

/**
 * Target instruction set for the guest program.
 *
 * arm32 will not run on 64-bit-only phones (which lack the AArch32 execution
 * state); that is expected and handled with a clear error, not a crash.
 */
enum class ArchMode(val label: String, val asmTriple: String) {
    ARM64("ARM64 (AArch64)", "aarch64"),
    ARM32("ARM32 (ARMv7)", "arm"),
}

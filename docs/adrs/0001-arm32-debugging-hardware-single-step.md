# 1. ARM32 debugging via hardware single-step (with EIO fallback)

Date: 2026-06-10

## Status

Accepted

## Context

ARM Lab's debugger (PLAN.md task #4) drives the user's assembled program with
`ptrace`: `fork` → `PTRACE_TRACEME` → `execv`, then `PTRACE_SINGLESTEP` to advance
one instruction at a time and `PTRACE_GETREGSET`/`NT_PRSTATUS` to read registers.
This shipped for ARM64 first.

The original assumption was that ARM32 could not be single-stepped this way:
**native 32-bit ARM kernels do not implement `PTRACE_SINGLESTEP`** (the request
returns `EIO`), because ARM has no x86-style trap flag and the kernel left
single-stepping to userspace. That is why GDB carries its own software
single-stepper for ARM. On that basis the debugger initially showed a "not yet
supported" screen for ARM32 and deferred a GDB-style software stepper.

That assumption is, however, wrong for our actual hardware. Our target devices
(Redmi Note 8T, Zebra TC51) run **arm64 kernels** and execute ARM32 programs as
**compat (AArch32) processes**. The arm64 single-step state machine
(`MDSCR_EL1.SS`) governs EL0 execution regardless of whether EL0 is in 32-bit or
64-bit state, so `PTRACE_SINGLESTEP` on a compat tracee can work natively — no
software stepper required. The app process itself is the arm64 build, so the
existing `#if __aarch64__` tracer can trace both arm64 and arm32 children; it only
needs to read the correct (compat) register layout.

Options considered:
1. **Try hardware single-step on the compat tracee.** Cheap; possibly complete.
2. **Build a GDB-style software single-stepper** (ARM/Thumb decoder, condition
   codes, IT-blocks, temporary breakpoints). Large, error-prone — only justified
   if option 1 fails.
3. **Registers + run-to-end only for ARM32**, Step disabled. Modest fallback.

## Decision

Implement **option 1, with option 3 as an automatic runtime fallback**:

- Allow ARM32 to start a real ptrace session (the arm32 `prog` runs as a compat
  tracee on the arm64 app process).
- Read registers arch-aware: detect the tracee's layout from the `NT_PRSTATUS`
  regset size and emit a **self-describing, named** register line
  (`REGS r0=… pc=… cpsr=…` for ARM32, `REGS x0=… pstate=…` for ARM64), so neither
  the wire protocol nor the UI hardcodes an architecture.
- Attempt the real `PTRACE_SINGLESTEP` when the user taps Step. **If it returns
  `EIO`**, surface a distinct `stepunsupported` reply; the UI disables Step with a
  note and keeps Continue + the register view working. `EIO` does not advance the
  tracee, so the session stays valid — no instruction is consumed by the probe.

No software single-stepper is built unless a device is found where hardware
stepping returns `EIO`.

## Consequences

- **Verified on the Zebra TC51 (Android 8.1, arm64 kernel):** hardware
  single-step works on the ARM32 compat tracee — pc advances exactly one
  instruction per step, output appears after the write `svc`, and the program
  exits 0. The `EIO` fallback was not triggered; it remains as a safety net for
  other vendor kernels. (Re-verify on the Redmi Note 8T when available.)
- Genuinely 32-bit-only devices remain unsupported for *any* debugging — there the
  whole app runs as the armeabi-v7a build, whose `ptrace_debugger.cpp` is compiled
  to stubs returning "requires ARM64". This is consistent with the existing
  constraint that such CPUs cannot run our pipeline well anyway.
- The named register protocol is a small generalization that also makes future
  arches / register groups (e.g. NEON, breakpoints task #5) easier to add.
- We avoided building and maintaining a full ARM/Thumb software single-stepper,
  which would have been the most complex and bug-prone part of the debugger.

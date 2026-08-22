# ARM Lab — Implementation Plan

A native Android app to **assemble, link, and really execute** ARM assembly on the
phone's own CPU, with a debugger-style UX and a visual block editor.

## Goals

- **Two architecture modes**
  - **arm64 (AArch64)** — runs on virtually all phones.
  - **arm32 (AArch32/ARMv7)** — *expected to fail on modern 64-bit-only SoCs*
    (Pixel 7+/Tensor G2+, Snapdragon 8 Gen 2+, most 2023+ flagships). Acceptable.
- **Two authoring modes**
  - **Text** — manually typed assembly (primary, always available).
  - **Visual blocks** — each instruction is a block with operand slots (register
    dropdown / immediate / label / memory offset). Blocks **generate assembly text
    one-way** (no asm→blocks parser) into the same pipeline. Built with native
    Compose, not a WebView.
- **Debugger-style execution** — step, breakpoints, live registers / memory /
  console.

## Non-negotiable constraints (why this is built the way it is)

1. **Real execution, not emulation.** The output binary runs as a real userspace
   process via `execve`.
2. **`targetSdk` pinned to 28.** Android 10+ enforces W^X: an app targeting
   API ≥ 29 cannot `execve()` a binary in its writable data dir (SELinux +
   `noexec`). Targeting ≤ 28 keeps the lenient `untrusted_app_27` domain that still
   allows it. This is the proven **Termux mechanism**.
3. **Sideload-only.** Google Play requires targetSdk 34+, so this app cannot ship
   on Play. Distributed as a sideloaded APK.
4. arm32 requires a CPU/kernel that still executes AArch32 at EL0. Note this is
   *not* implied by `ro.product.cpu.abilist32` being empty: that only says Android
   supports no 32-bit apps. Static ELFs need no 32-bit system libraries, so arm32
   runs on 64-bit-only *Android* builds whose kernel keeps `CONFIG_COMPAT`
   (verified on a REDMI Note 15 Pro, Android 16).

## Architecture

```
Compose UI (Kotlin)
  authoring: [ Text editor ]  ⇄  [ Block editor (Compose) ]──gen──▶ asm text
  arch mode switch (arm32/arm64) • Run • debugger panel (regs/mem/console)
        │  JNI
        ▼
Native bridge (C++, app/src/main/cpp)
  ├─ pipeline: write prog.s → exec as → exec ld → produce static ELF
  ├─ run mode: fork+exec, dup2 pipes → stream stdout/stderr to UI
  └─ debug mode: fork; child PTRACE_TRACEME + execv; parent = tracer
        │
        ▼
Bundled toolchain (Android-native binaries, shipped as assets)
  assets/toolchain/arm64/  as  ld.bfd  + dependency .so
  assets/toolchain/arm32/  as  ld.bfd  + dependency .so
  extracted once to filesDir/toolchain/<arch>, exec'd with LD_LIBRARY_PATH
```

### The permission story
- **Toolchain binaries** ship as **assets** (not jniLibs: deps like `libz.so.1` /
  `libctf.so.0` don't match jniLibs' `*.so` rule). `AsmEngine.ensureToolchain()`
  extracts them to `filesDir/toolchain/<arch>` once per version stamp and chmods
  them executable; they run with `LD_LIBRARY_PATH` pointing there. This relies on
  the same targetSdk-28 leniency as the generated binary.
- **Generated output binary** is created at runtime in `/data/data/<pkg>/files/`
  and exec'd there — this is the part that needs the targetSdk-28 leniency.
- **Static linking** (`ld -static`, entry `_start`, no libc) → self-contained ELF
  issuing raw `svc #0` syscalls. "Hello world" = `write` + `exit`.

### Compile pipeline (per run)
1. Write editor text (or the block generator's output) → `files/work/<arch>/prog.s`.
2. `as -aln=prog.lst prog.s -o prog.o` → `ld.bfd -static -e _start -Map=prog.map
   prog.o -o prog`, using the extracted per-arch toolchain. The listing + map feed
   `LineMap` for the debugger's tap-line breakpoints.
3. `chmod 0700 prog`, then run or debug.

### Run mode
`fork()` + `dup2` stdout/stderr to pipes + `execv("files/prog")`; parent streams
output to console; report exit code / signal. (Shared C++ path with debug mode.)

### Debug mode (ptrace)
- `fork()`; child `ptrace(PTRACE_TRACEME)` → `execv`; parent is tracer
  (same uid + TRACEME satisfies Yama `ptrace_scope`).
- Step: `PTRACE_SINGLESTEP`. Registers: `PTRACE_GETREGSET` / `NT_PRSTATUS`
  (arm64: x0–x30/sp/pc/pstate; arm32: r0–r15/cpsr).
- Breakpoints: patch `brk #0` (`0xD4200000`, arm64) / `bkpt` (arm32) via
  `PTRACE_POKETEXT`, restore on hit. Memory: `/proc/<pid>/mem`.

### Visual block editor (native Compose)
- A program is one flat list of statement blocks inside `_start`; the only nesting
  is a single operand slot on `add`/`sub` and `cmp`. That narrowness is what lets a
  plain list UI replace a general block-graph editor.
- **Arch-aware**: register dropdowns swap x0–x30/sp ↔ r0–r15/sp with the mode, and
  `LoadAddr` emits `adr` (ARM64) or `ldr =label` (ARM32).
- Model + generator live in `engine/BlockProgram.kt` — pure Kotlin, no Android
  dependency, unit-tested against the seeded examples.
- Editing: long-press drag to reorder, dropdown registers, inline immediates and
  labels, an operand slot that toggles register ⇄ immediate.
- **Arch switch** remaps register *names* only; it cannot translate the syscall
  convention (ARM64 x8/64/93 vs ARM32 r7/4/1), so an untouched example is swapped
  wholesale instead — mirroring how the text buffer behaves.

## Toolchain sourcing
Extract prebuilt **Android-native binutils** (`as`, `ld`) for `aarch64` and `arm`
from **Termux package repos** (`.deb` for `binutils`). Alternative: cross-build with
the NDK. **License:** binutils is GPLv3 — bundle/offer source (see README).

## Gradle / NDK setup (applied on top of the Android Studio scaffold)
- `app/build.gradle.kts`: **`targetSdk = 28`** (compileSdk stays 36, minSdk 24);
  `ndk { abiFilters += listOf("arm64-v8a","armeabi-v7a") }`;
  `externalNativeBuild { cmake { path = "src/main/cpp/CMakeLists.txt" } }`;
  `packaging { jniLibs { useLegacyPackaging = true } }`.
- `AndroidManifest.xml`: `android:extractNativeLibs="true"` on `<application>`.

## Layout (added under the scaffold)
- `app/src/main/cpp/{native-bridge.cpp, ptrace_debugger.cpp, CMakeLists.txt}`
- `app/src/main/assets/toolchain/{arm64,arm32}/` — bundled binutils (as, ld.bfd +
  dependency .so). *Note:* shipped as **assets** (not jniLibs) because deps like
  `libz.so.1`/`libctf.so.0` don't match jniLibs' `*.so` rule; extracted to
  `filesDir/toolchain/<arch>` at first run and exec'd with `LD_LIBRARY_PATH`.
- `app/src/main/assets/smoke/hello_arm64` — known-good static ELF fixture.
- Kotlin: `MainActivity`, `EditorScreen`, `AsmViewModel`, `DebuggerScreen`,
  `DebugViewModel`, `engine/{AsmEngine,NativeBridge,ArchMode,DebugBridge,
  DebugSession,DebugState,BlockProgram}`, `ui/BlockEditor.kt`.

## Build order / status (updated 2026-08-22)
0. ✅ Docs: `PLAN.md`, `CLAUDE.md`, `README.md`.
1. ✅ Gradle/NDK config (targetSdk 28, ABIs, CMake) + skeleton UI (editor + arch
   toggle + Run + console). Builds & installs.
2. ✅ arm64 pipeline: bundled Termux binutils 2.46.0; source→`as`→`ld`→`execve`.
   **Verified on device** (Redmi Note 8T, Android 11): "Hello, ARM64", exit 0,
   SELinux `avc: granted` for exec + dlopen from filesDir, no denials.
3. ✅ arm32 toolchain (32-bit Termux build) + arch-generic engine + graceful
   64-bit-only handling. **Verified on device**: "Hello, ARM32", exit 0.
4. ✅ ptrace debug engine (ARM64 **and** ARM32): start-under-trace stopped at
   `_start`, single-step, continue-to-end, stop/kill, arch-aware register view
   (arm64 x0–x30/sp/pc/pstate; arm32 r0–r15/cpsr) with changed-register
   highlight, tracee output streamed to console. Self-describing named-register
   wire protocol. **Verified on device** (Zebra TC51, Android 8.1, arm64 kernel):
   both arches step exactly one instruction per tap, output after the write
   `svc`, `exited 0` with controls disabled, no orphaned tracees, no
   `avc: denied`. ARM32 runs as a *compat* tracee and the arm64 kernel supports
   hardware single-step for it — the original "no PTRACE_SINGLESTEP on arm32"
   concern only applies to native 32-bit kernels (we have none). If a kernel ever
   returns EIO for the compat step, the UI disables Step (note) and keeps
   Continue. See `docs/adrs/0001-arm32-debugging-hardware-single-step.md`. Still
   to re-verify on the Redmi Note 8T (Android 11).
5. ✅ Breakpoints + memory inspector + debugger UI overhaul. Breakpoints are
   set by **tapping source lines** in a new source pane (line numbers, red ●
   gutter dots, pc-line highlight with auto-scroll); the line⇄address map
   comes from the `as -aln` listing + `ld -Map` file (static non-PIE ⇒ link
   addr == runtime addr; parser unit-tested in `LineMapTest`). Engine patches
   `brk #0` / `bkpt #0` via PTRACE_POKETEXT (8-byte read-modify-write),
   recognizes hits by pc, and steps over them restore→singlestep→re-arm.
   Memory inspector = a "watch" (`/proc/<pid>/mem`, ≤256 bytes) whose hex/ASCII
   dump refreshes in every stop frame; address input takes hex or sp/pc.
   Registers/Memory/Console now sit in tabs under the source pane.
   **Verified on device** (Zebra TC51, arm64 kernel, both arches): set bp →
   Continue stops at it ("Breakpoint @ addr", correct regs), Step executes the
   restored original instruction and re-arms, toggle-off really clears it
   (Continue runs to exit), msg bytes visible in the memory dump, hello-world
   output + exit 0, no `avc: denied`, no orphaned tracees. Run path regression
   OK with the new flags. Still to re-verify on the Redmi Note 8T.
6. ✅ Visual block editor + text⇄block toggle, **native Compose** (no WebView).
   `engine/BlockProgram.kt` holds the model and one-way generator; `ui/BlockEditor.kt`
   is the editor (drag-to-reorder, arch-aware register dropdowns, operand slots).
   Arch switch remaps registers and swaps an untouched example so the syscall
   convention stays correct. **Verified on device** (REDMI Note 15 Pro, Android 16):
   ARM64 blocks → "Hello, ARM64" exit 0; ARM32 blocks → "Hello, ARM32" exit 0; no
   `avc: denied`. Generator pinned by `BlockProgramTest` (9 JVM tests) against the
   seeded text examples.
   *A Blockly-in-WebView implementation was built first and removed: it needed a
   ~1 MB vendored library, a JS bridge, and an untestable old-WebView fallback,
   for the same amount of our own code. See ADR 0002.*

## Verification
- **arm64 hello-world**: write→assemble→link→run; output in console; exit 0.
- **arm32 hello-world**: on a 32-bit-capable target; clean "AArch32 unsupported"
  error on a 64-bit-only target.
- **exec policy**: confirm exec from `files/` works on Android 10–14 (targetSdk 28).
- **Debugger**: breakpoint, run-to-break, single-step, register change, memory read.
- **Block editor**: blocks→asm matches the text version & runs; arch-aware
  registers; arch switch keeps the syscall convention correct.
- `./gradlew installDebug`; watch logcat for SELinux `avc: denied` (signals the
  exec path regressed).

## Key risks
- Future Android tightening of the targetSdk-28 exec leniency (existential, same as
  Termux).
- Shrinking arm32 device availability (accepted).
- GPL compliance for bundled binutils.
- ptrace single-step quirks across vendor kernels.

# CLAUDE.md — guidance for working in this repo

## Writing guidelines
Be clear and concise. use minimum amount of words needed.

## Code guidelines
Make code describe what is being done instead of relying on comments.
Do not use comments unless strictly needed if the code is not clear enough.
Do not automatically commit nor push unless explicitly told so.

## What this project is
**ARM Lab**: a native Android app that assembles, links, and **really executes**
ARM assembly on the device's own CPU, with a debugger (step / breakpoints /
registers / memory) and two authoring modes (typed text + visual blocks).
See `PLAN.md` for the full plan and live build-order status.

## Current status (updated 2026-08-22) — where we left off
**Working & verified on device (Redmi Note 8T, Android 11, arm64 + arm32-capable):**
- Skeleton Compose UI: arch toggle (ARM64/ARM32), code editor, Run, console.
- Real end-to-end pipeline for **both ARM64 and ARM32**: editor source → `as` →
  `ld.bfd -static -e _start` → `execve(prog)` → output in console. Both hello-worlds
  print and exit 0. SELinux audit shows `avc: granted` execute + dlopen from
  `filesDir` under `untrusted_app_27`; **no denials** — the targetSdk-28 mechanism
  is confirmed on real hardware.
- Toolchain = GNU binutils 2.46.0 (Termux build) bundled in assets, per arch.

**ptrace debug engine (task #4) DONE for BOTH arches — verified on a Zebra TC51
(Android 8.1, arm64 kernel; the Redmi wasn't plugged in that day):** Debug button
→ assemble+link → launch under ptrace stopped at `_start`; Step / Continue / Stop;
arch-aware register grid (arm64 x0–x30/sp/pc/pstate; arm32 r0–r15/cpsr) with
changed-register highlight; tracee output streams to the console. Both arches step
exactly one instruction per tap; stepping over the exit `svc` reports "Exited with
code 0" with controls disabled; no orphaned tracees; no `avc: denied`.
**ARM32 works via hardware single-step**: the arm32 prog runs as a *compat* tracee
under the arm64 app process, and the arm64 kernel's single-step state machine
handles it — the "no PTRACE_SINGLESTEP on arm32" limitation only applies to native
32-bit kernels, which we don't have. Fallback: if a kernel returns EIO for the
compat step, the native side replies `stepunsupported`, the UI disables Step (with
a note) and keeps Continue. Decision recorded in
`docs/adrs/0001-arm32-debugging-hardware-single-step.md`. Re-verify on the Redmi
when available (step behaviour can be per-device).

**Breakpoints + memory inspector + debugger UI (task #5) DONE for BOTH arches —
verified on the Zebra TC51 same day:** the debugger now shows a tappable source
pane (tap an instruction line → red ● breakpoint; pc line highlighted ▶ with
auto-scroll) above the controls, and Registers / Memory / Console live in tabs.
Tap-line breakpoints need a line⇄address map: `as` now runs with `-aln=prog.lst`
and `ld.bfd` with `-Map=prog.map`, parsed by `engine/LineMap.kt` (unit-tested in
`LineMapTest` against a real listing; static non-PIE ⇒ link addr == runtime
addr; only `.text` instruction lines map — labels/directives/data don't).
Memory inspector = a *watch* (≤256 bytes via `pread` of `/proc/<pid>/mem`):
every stop frame carries a `MEM` section so the hex/ASCII dump refreshes per
step; the address input takes hex or `sp`/`pc`. Verified end-to-end on both
arches: bp hit ("Breakpoint @ addr", correct regs), Step executes the restored
original instruction and re-arms the trap, toggle-off really unpatches
(Continue runs to exit), msg string readable in the dump, exit 0, no
`avc: denied`, no orphaned tracees; Run path regression OK with the new flags.
Still to re-verify on the Redmi Note 8T (tasks #4 and #5).

**Visual block editor (task #6) DONE — native Compose, device-verified:** a
Text/Blocks segmented toggle in `EditorScreen` swaps the text field for
`ui/BlockEditor.kt`. Blocks generate asm one-way through `engine/BlockProgram.kt`
into the existing pipeline; leaving Blocks copies the generated asm into the text
buffer. **Verified on a REDMI Note 15 Pro (Android 16)**: ARM64 blocks → "Hello,
ARM64" exit 0, ARM32 blocks → "Hello, ARM32" exit 0, no `avc: denied`.
A Blockly-in-WebView version was built first and **deleted** — see
`docs/adrs/0002-native-compose-block-editor.md`. Do not reintroduce a WebView
here without reading it.

**Next up:** device verification of task #6, plus the still-pending re-verification
of tasks #4 and #5 on the Redmi Note 8T.

**Git:** work is on `master` (the user pushes themselves — do NOT push unless
asked). Commits so far cover scaffold→config→skeleton→exec-validation→arm64→arm32.

## Non-negotiable constraints — DO NOT "fix" these
- **Real execution, not emulation.** Do not propose Unicorn/QEMU; the point is
  running a real process. (This was an explicit user decision.)
- **`targetSdk` MUST stay 28.** Android 10+ blocks `execve()` of binaries in the
  app's writable storage for apps targeting API ≥ 29 (W^X via SELinux). Pinning to
  28 keeps the lenient `untrusted_app_27` domain. Bumping targetSdk breaks
  execution entirely. This is the Termux mechanism.
- **Sideload-only by design.** Play requires targetSdk 34+, so this app cannot ship
  on Play. Don't add Play-targeting changes.
- **arm32 failing on 64-bit-only phones is expected**, not a bug. Handle it with a
  clean error, never a crash.

## Stack / scaffold facts
- Android Studio Empty-Activity (Compose) scaffold. AGP 8.13.2, Kotlin 2.0.21,
  **compileSdk 36, minSdk 24, targetSdk 28** (28 set by us, scaffold default was 36).
- `namespace` / `applicationId` = `com.rockmary.armlab`.
- Kotlin DSL + version catalog at `gradle/libs.versions.toml` — add deps there, not
  inline.
- Jetpack Compose + Material3.

## Where things live
- `app/src/main/java/com/rockmary/armlab/`
  - `MainActivity.kt` (Editor⇄Debugger screen switch via plain state, no nav lib),
    `ui/EditorScreen.kt`, `ui/AsmViewModel.kt`, `ui/DebuggerScreen.kt`,
    `ui/DebugViewModel.kt`
  - `ui/BlockEditor.kt` (block editor UI: drag-to-reorder, dropdowns, operand slots)
  - `engine/BlockProgram.kt` (block model + one-way generator; pure Kotlin,
    JVM-unit-tested in `BlockProgramTest`)
  - `engine/ArchMode.kt` (ARM64/ARM32; seeded examples live in `AsmViewModel`),
    `engine/AsmEngine.kt` (the pipeline; `assemble()` = as+ld only, shared by
    Run and Debug, returns `AsmOutput(prog, lineMap)`), `engine/LineMap.kt`
    (source-line⇄address map from listing+map files; JVM-unit-tested),
    `engine/NativeBridge.kt` (JNI decl),
    `engine/DebugBridge.kt` (debugger JNI decls), `engine/DebugSession.kt`
    (session wrapper — owns the pinned tracer thread), `engine/DebugState.kt`.
- `app/src/main/cpp/` — `native-bridge.cpp` (`runProcess`),
  `ptrace_debugger.cpp` (debug engine) + `CMakeLists.txt`.
- `app/src/main/assets/toolchain/{arm64,arm32}/` — bundled `as`, `ld.bfd` + their
  dependency `.so` (libbfd, libctf, libsframe, libz, libzstd; arm64 also libopcodes).
- `app/src/main/assets/smoke/hello_arm64` — known-good static ELF fixture (no longer
  on the run path; kept for exec-path regression testing). Built by
  `tools/smoke/build.sh` with NDK clang.

## Key mechanics to remember
- **Toolchain delivery (IMPORTANT — not the jniLibs approach):** the bundled `as`/`ld`
  are **dynamically linked** and need dep `.so` whose names (`libz.so.1`,
  `libctf.so.0`, …) don't match jniLibs' `*.so` rule, so they ship as **assets**.
  `AsmEngine.ensureToolchain()` extracts them to `filesDir/toolchain/<arch>` once per
  version stamp, then we exec with `LD_LIBRARY_PATH=<that dir>`. (`useLegacyPackaging`
  is still set, harmless, but we don't rely on `nativeLibraryDir` for the toolchain.)
- **The pipeline** (`AsmEngine.assembleAndRun`): write source to
  `filesDir/work/<arch>/prog.s` → run `as -aln=prog.lst` → `ld.bfd -static -e _start
  -Map=prog.map` → `chmod` + exec `prog`. Each stage goes through
  `NativeBridge.runProcess(exe, args, cwd, env)`. The listing + map feed
  `LineMap` (debugger line⇄addr; Run ignores them); unparseable files degrade to
  `LineMap.EMPTY` (debugger works, just without tap-line breakpoints).
- **`runProcess`** (native): fork, dup stdout+stderr to one pipe, `setenv` each
  `KEY=VALUE` from `env`, `chdir(cwd)`, `execv`; parent drains to EOF then `waitpid`.
  Returns `"exit N|signal N|error msg\n<output>"`, parsed by `AsmEngine.parse`.
- **Static link** (`ld -static -e _start`, no libc) → bare ELF doing raw `svc #0`
  syscalls. Hello-world = `write`(fd 1) + `exit`.
- **Debugger** (`ptrace_debugger.cpp`; the arm64 app build via `#ifdef __aarch64__`
  traces *both* arm64 and arm32-compat tracees, the rare armeabi-v7a app build gets
  stubs): `fork` → child `PR_SET_PDEATHSIG` + `PTRACE_TRACEME` + `execv`; parent
  sets `PTRACE_O_EXITKILL`, steps via `PTRACE_SINGLESTEP`, reads regs via
  `PTRACE_GETREGSET`/`NT_PRSTATUS`. **Arch is auto-detected from the regset size**
  (arm64 `user_pt_regs` vs arm32 18-word compat layout). Replies are text frames:
  `stopped|signalled|stepunsupported|exited|killed|error` line + optional
  `breakpoint <hexaddr>` line (SIGTRAP stop at a set bp) + a self-describing
  `REGS name=hex …` line (arm64 x0–x30/sp/pc/pstate; arm32 r0–r15/cpsr) +
  optional `MEM <hexaddr>\n<hexbytes>` section (when a memory watch is set;
  empty hex = unreadable addr) + `OUT\n<bytes>`, parsed by
  `DebugSession.parseFrame`. Output pipe is `O_NONBLOCK`
  and drained in a `waitpid(WNOHANG)`+`poll` loop (`waitAndDrain`) to avoid
  full-pipe deadlock. **ptrace thread affinity**: all requests must come from the
  forking thread, so `DebugSession` (Kotlin) funnels every call through a
  per-session single-threaded executor ("armlab-tracer") — never call `DebugBridge`
  directly. `debugInterrupt` (SIGKILL, any-thread-safe) breaks a continue blocked in
  `waitAndDrain`. **arm32 = hardware single-step on the compat tracee** (works on
  arm64 kernels); if a kernel returns EIO, native replies `stepunsupported` and the
  UI disables Step / keeps Continue (see ADR 0001).
- **Breakpoints** (task #5): trap opcodes `brk #0` = 0xD4200000 (arm64) /
  `bkpt #0` = 0xE1200070 (arm32 ARM mode; we never emit Thumb), written with
  PTRACE_POKETEXT as an **8-byte read-modify-4-bytes-write at the aligned
  address** (POKETEXT moves 8 bytes on an arm64 tracer; instructions are 4).
  A hit = SIGTRAP with pc ∈ breakpoint table (pc is NOT advanced past the trap
  on either arch). Step/Continue off a bp = restore original → hw single-step →
  re-arm → (for Continue) PTRACE_CONT; EIO on that internal step permanently
  drops that bp (ADR-0001 kernels). Set/clear require a *stopped* tracee (UI
  gates on `isStopped`). Memory watch: `debugSetMemWatch(addr, len≤256)` +
  `pread` of `/proc/<pid>/mem` at every stop; `DebugSession.watchMemory()` also
  returns an immediate frame via `debugStatus`, and the ViewModel consumes only
  its `memory` part (it's a re-read of the same stop, not a new one).
  UI: tap source line ⇄ addr via `LineMap`; lines without an address (labels,
  directives, data) aren't tappable.

- **Block editor**: pure Compose, no WebView. `engine/BlockProgram.kt` owns the
  model (`AsmBlock` sealed class + `Operand`) and `generate()`, which emits the
  same text a user would type. A program is one flat statement list inside
  `_start`; the only nesting is one operand slot on `BinOp`/`Cmp`.
- **Drag-to-reorder gotcha**: the reorder handle's `Modifier.pointerInput` is keyed
  on `block.id`, **never on the item index**. Items are keyed by id, so a reorder
  changes the dragged item's index; keying on index changes the `pointerInput` key,
  which restarts the gesture detector and cancels the drag after a single move.
  The gesture also resolves its position from the *current* list each frame
  (`rememberUpdatedState`), not from the captured `index`.
- **Editor menu** (⋮, text mode only): "Format" and "Remove comments", both pure
  functions in `AsmViewModel.Companion` (`format` / `stripComments`) so they are
  JVM-tested. `format` moves whitespace only — labels and file-level directives at
  column 0, everything else indented with the mnemonic padded to an 8-char field —
  so it needs no confirmation, unlike the destructive comment strip. It is
  idempotent and reproduces `EXAMPLES` exactly; both are pinned by tests.
- **Full screen**: `EditorScreen` keeps a `fullscreen` flag (`rememberSaveable`)
  that hides the top bar, arch/mode toggles, action buttons and Output, leaving
  just the editor pane and its header. Works in both Text and Blocks modes.
- **Arch switch and the syscall convention (IMPORTANT)**: `BlockProgram.remap`
  renames registers only (x5→r5, no counterpart ⇒ first register). It **cannot**
  translate the syscall convention — ARM64 uses x8 with write=64/exit=93, ARM32
  uses **r7** with write=4/exit=1. So `AsmViewModel.onArchChange` swaps an
  *untouched* example wholesale (`blocks == helloWorld(oldArch)`) rather than
  remapping it, mirroring what the text buffer already does. Removing that check
  silently produces a broken ARM32 program.

## Build / install / test
- Build + install debug: `./gradlew installDebug`
- CI: `.github/workflows/build.yml` is **manual-only** (Actions tab → "Run workflow");
  it runs `test` + `assembleDebug` and uploads the debug-signed APK as
  `arm-lab-debug-<utc-stamp>-<sha>`, kept 5 days. Debug only — no signing secrets,
  no release variant.
- Run unit/instrumented tests: `./gradlew test` / `connectedAndroidTest`.
  JVM suite = `LineMapTest` (listing/map parsing), `StripCommentsTest`
  (`AsmViewModel.stripComments`; `//` vs `@` per arch, block comments, comment
  tokens inside `.ascii` strings) and `BlockProgramTest` (block generator vs the
  seeded examples, arch remap, syscall-convention limitation).
- A device/emulator is required to actually run assembly. arm32 tests need a target
  with 32-bit support (most emulator images, older devices).

## Working with the test device (Redmi Note 8T, MIUI / Android 11)
- ADB is at `/opt/__my_files__/apps/android-sdk/platform-tools/adb`. NDK 27.3.13750724
  + CMake 3.22.1 are installed under that SDK.
- **MIUI blocks `adb shell input tap` into the app** (`INJECT_EVENTS` SecurityException).
  We **cannot drive the UI remotely** — ask the user to tap and report, then verify
  via logcat (`adb logcat -d | grep -iE 'avc:|armlab'`) and `run-as com.rockmary.armlab`.
- **`screencap` often returns a black PNG on the first try** on this device; a second
  capture usually works.
- Inspect the app sandbox: `adb shell run-as com.rockmary.armlab ls -l files/...`.
- **Alternate test device: Zebra TC51** (Android 8.1, arm64-v8a + arm32). Unlike the
  Redmi it **does allow `adb shell input tap`**, so the UI can be driven remotely —
  used for the task-#4 and task-#5 debugger verification. Screen often starts dozing:
  wake with `input keyevent 26` + `wm dismiss-keyguard` before screencap. Debugger
  logs are under logcat tag `armlab-dbg`. When `input text` into a focused field,
  the soft keyboard shifts the whole layout up — re-screenshot and recompute tap
  coordinates (or `input keyevent KEYCODE_BACK` to dismiss it) before tapping
  buttons by position.

## Sourcing more Termux binaries (how the toolchain was obtained)
Index: `curl -fsSL https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-<aarch64|arm>/Packages.gz`.
A `.deb` is an `ar` archive → `tar xf data.tar.xz`; Termux installs under
`data/data/com.termux/files/usr/{bin,lib}`. Resolve the full DT_NEEDED closure with
`readelf -d` and copy each dep to its SONAME filename (e.g. `libctf.so.0`). binutils
deps: libbfd, libopcodes(arm64 only), libctf, libsframe, libz, libzstd.

## Gotchas
- **`ro.product.cpu.abilist32` being empty does NOT mean arm32 is unavailable.**
  It reports which app ABIs Android supports, and modern phones ship 64-bit-only
  Android. Our programs are *static* ELFs `execve`'d directly: they need no 32-bit
  system libraries, only kernel `CONFIG_COMPAT`. Verified 2026-08-22 on a REDMI
  Note 15 Pro (Android 16, `abilist32` empty) — arm32 hello-world printed and
  exited 0. Judge arm32 support by running something, never by that property.
- **A hello-world that dies with SIGILL (signal 4) and prints nothing** is almost
  always a wrong syscall convention, not a CPU/exec problem: with the wrong
  register the `svc` is a no-op, the program never exits, and it falls through
  into its own `.ascii` data and executes it. ARM64 uses x8 (write 64, exit 93);
  ARM32 uses **r7** (write 4, exit 1).
- **`avc: denied` in logcat** = the SELinux exec path regressed (e.g. someone bumped
  targetSdk, or exec'd from the wrong dir). First thing to check if execution fails.
  (Normal/expected lines are `avc: granted` for our toolchain — those are fine.)
- **ptrace single-step quirks** vary by vendor kernel; may need per-device handling.
- **GPL**: binutils is GPLv3 — keep the source-offer/attribution in `THIRD_PARTY.md`
  and README intact.

// Smoke-test program: prints "Hello, ARM64\n" via raw Linux syscalls and exits 0.
// Used to validate that the app can execve() a binary from its filesDir under
// targetSdk 28 (the project's make-or-break assumption) — independent of the
// on-device as/ld toolchain.
//
// Built on the dev machine with the NDK clang (see tools/smoke/build.sh):
//   clang --target=aarch64-linux-android21 -nostdlib -static -Wl,-e,_start \
//       hello_arm64.s -o ../../app/src/main/assets/smoke/hello_arm64
.global _start
.text
_start:
    mov     x0, #1          // fd = stdout
    adr     x1, msg         // buf
    mov     x2, #13         // len
    mov     x8, #64         // syscall: write
    svc     #0
    mov     x0, #0          // status
    mov     x8, #93         // syscall: exit
    svc     #0
msg:
    .ascii  "Hello, ARM64\n"

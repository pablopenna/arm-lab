# Third-party components

ARM Lab bundles the following prebuilt native binaries, in two architecture
variants under `app/src/main/assets/toolchain/`:

- `arm64/` — `aarch64` build (assembles/links AArch64; runs on any arm64 phone)
- `arm32/` — `arm` build (assembles/links AArch32; 32-bit, runs only on CPUs that
  still support AArch32)

They were extracted from the **Termux** package repository
(`https://packages.termux.dev/apt/termux-main`, `aarch64` and `arm`) and are
redistributed under their respective licenses.

| File(s) | Component | Version | License | Upstream |
|---|---|---|---|---|
| `as`, `ld.bfd`, `libbfd-2.46.0.so`, `libopcodes-2.46.0.so`, `libctf.so.0`, `libsframe.so.3` | GNU Binutils | 2.46.0 | **GPL-3.0-or-later** | https://www.gnu.org/software/binutils/ |
| `libz.so.1` | zlib | 1.3.2 | Zlib | https://zlib.net/ |
| `libzstd.so.1` | Zstandard | 1.5.7 | BSD-3-Clause / GPL-2.0 | https://github.com/facebook/zstd |

## GPL compliance (GNU Binutils)

The bundled `as`/`ld` and their libraries are licensed under the GNU GPL v3. The
complete corresponding source is available from the GNU project (link above) and
from the Termux build at https://github.com/termux/termux-packages. On request we
will provide the exact source corresponding to the bundled version.

The Termux binaries are unmodified; ARM Lab invokes them as separate processes and
does not link against them.

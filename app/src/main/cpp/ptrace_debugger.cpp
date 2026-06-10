// ptrace_debugger.cpp — single-step debug engine for ARM Lab.
//
// A debug session launches the user's assembled program under ptrace
// (fork -> PTRACE_TRACEME -> execv) and leaves it stopped at the entry point.
// The Kotlin side then drives it one PTRACE_SINGLESTEP at a time and renders
// the registers after every stop.
//
// Thread affinity: every ptrace request for a tracee must come from the thread
// that forked it. The Kotlin DebugSession pins debugStart/Status/Step/Resume/
// Stop onto one dedicated thread; nothing here is thread-safe by itself.
// debugInterrupt() is the exception — it only sends SIGKILL, which is safe
// from any thread and is how the UI breaks out of a runaway PTRACE_CONT while
// the tracer thread is still blocked waiting for a stop.
//
// Wire protocol — one frame per start/status/step/resume call:
//   line 1 : "stopped <sig>" | "signalled <n>" | "exited <code>" |
//            "killed <n>" | "stepunsupported" | "error <message>"
//   then   : "breakpoint <hexaddr>"  (stopped via SIGTRAP at a set breakpoint)
//   then   : "REGS name=hex name=hex …"  (stopped/signalled; self-describing,
//            so arm64 emits x0..x30/sp/pc/pstate and arm32 emits r0..r15/cpsr)
//   then   : "MEM <hexaddr>\n<hex bytes>"  (a memory watch is set; empty hex
//            line when the watched address is unreadable)
//   then   : "OUT\n<captured stdout+stderr>"  (when non-empty)
//
// Breakpoints patch a trap opcode (arm64 `brk #0`, arm32 `bkpt #0`) over the
// instruction via PTRACE_POKETEXT; both leave pc pointing at the patched
// address on SIGTRAP, so a hit is recognized by pc ∈ breakpoint set. Stepping
// or continuing off a breakpoint restores the original word, hardware
// single-steps once, then re-arms the trap.
//
// The implementation runs on the AArch64 ABI and traces *both* AArch64 and
// AArch32 (compat) tracees — registers are arch-detected from the regset size.
// Single-step is hardware on arm64; for an arm32 compat tracee the arm64 kernel
// usually supports it too, but if it returns EIO we surface "stepunsupported"
// and the UI falls back to run-to-end. The armeabi-v7a build (a 32-bit-only
// device, where we cannot trace at all) gets the #else stubs.

#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <cstring>
#include <string>
#include <vector>

#define DBG_TAG "armlab-dbg"
#define DLOGI(...) __android_log_print(ANDROID_LOG_INFO, DBG_TAG, __VA_ARGS__)
#define DLOGE(...) __android_log_print(ANDROID_LOG_ERROR, DBG_TAG, __VA_ARGS__)

#if defined(__aarch64__)

#include <algorithm>
#include <atomic>
#include <map>

#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <unistd.h>

#include <asm/ptrace.h>  // struct user_pt_regs
#include <linux/elf.h>   // NT_PRSTATUS

namespace {

constexpr uint32_t kBrkArm64 = 0xD4200000u;  // brk #0
constexpr uint32_t kBkptArm32 = 0xE1200070u; // bkpt #0 (ARM mode)
constexpr size_t kMaxMemWatch = 256;

struct Session {
    std::atomic<pid_t> pid{-1};
    std::atomic<bool> alive{false};  // tracee exists (stopped or running)
    int outFd = -1;            // nonblocking read end of merged stdout/stderr
    int pendingSignal = 0;     // non-SIGTRAP stop signal, re-injected on resume
    std::string error;         // non-empty => session permanently unusable
    std::string initialFrame;  // frame from the post-execv stop, for debugStatus
    std::map<uint64_t, uint32_t> breakpoints;  // addr -> original instruction
    uint32_t trapOpcode = kBrkArm64;  // set per tracee arch on first breakpoint
    uint64_t memWatchAddr = 0;
    size_t memWatchLen = 0;    // 0 => no watch
};

Session *toSession(jlong handle) {
    return reinterpret_cast<Session *>(handle);
}

std::string jstr(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// NewStringUTF aborts under CheckJNI on invalid modified-UTF-8, and the tracee
// can write arbitrary bytes; keep 1-3 byte UTF-8 sequences, replace the rest.
std::string sanitizeUtf8(const std::string &in) {
    std::string out;
    out.reserve(in.size());
    size_t i = 0;
    const size_t n = in.size();
    while (i < n) {
        const auto c = static_cast<unsigned char>(in[i]);
        size_t len = c == 0 ? 0 : c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : 0;
        bool ok = len > 0 && i + len <= n;
        for (size_t k = 1; ok && k < len; ++k) {
            ok = (static_cast<unsigned char>(in[i + k]) & 0xC0) == 0x80;
        }
        if (ok) {
            out.append(in, i, len);
            i += len;
        } else {
            out += '?';
            ++i;
        }
    }
    return out;
}

void drainOutput(Session *s, std::string &out) {
    if (s->outFd < 0) return;
    char buf[4096];
    for (;;) {
        const ssize_t r = read(s->outFd, buf, sizeof(buf));
        if (r > 0) {
            out.append(buf, static_cast<size_t>(r));
            continue;
        }
        if (r == 0) {  // EOF: tracee is gone and the pipe is fully drained
            close(s->outFd);
            s->outFd = -1;
        }
        return;  // r < 0: EAGAIN (no data yet) or EINTR — try again next round
    }
}

// Wait for the tracee to change state without ever blocking while its output
// pipe is full: a tracee write() larger than the pipe capacity would block
// inside the kernel, and a plain waitpid() here would then deadlock with it.
int waitAndDrain(Session *s, std::string &out) {
    for (;;) {
        drainOutput(s, out);
        int status = 0;
        const pid_t r = waitpid(s->pid, &status, WNOHANG);
        if (r == s->pid) {
            drainOutput(s, out);
            return status;
        }
        if (r < 0 && errno != EINTR) return -1;
        if (s->outFd >= 0) {
            pollfd p{s->outFd, POLLIN, 0};
            poll(&p, 1, 50);
        } else {
            usleep(20 * 1000);
        }
    }
}

// Reads the tracee's core registers (arch-detected from the returned regset
// size) and appends a self-describing "REGS name=hex …" line. Handles both the
// AArch64 tracee (user_pt_regs) and an AArch32 *compat* tracee (18-word layout).
// Returns false if the regs could not be read (e.g. the tracee just exited);
// also reports the tracee's pc via *pcOut when available, for logging.
bool readAndAppendRegs(pid_t pid, std::string &frame, unsigned long long *pcOut) {
    uint64_t buf[64];  // 512 bytes — far larger than either layout
    iovec iov{buf, sizeof(buf)};
    if (ptrace(PTRACE_GETREGSET, pid, reinterpret_cast<void *>(NT_PRSTATUS), &iov) != 0) {
        return false;
    }

    frame += "REGS";
    char tok[32];
    auto add = [&](const char *name, unsigned long long v, int width) {
        snprintf(tok, sizeof(tok), " %s=%0*llx", name, width, v);
        frame += tok;
    };

    if (iov.iov_len >= sizeof(user_pt_regs)) {
        const auto *r = reinterpret_cast<const user_pt_regs *>(buf);
        char name[8];
        for (int i = 0; i <= 30; ++i) {
            snprintf(name, sizeof(name), "x%d", i);
            add(name, r->regs[i], 16);
        }
        add("sp", r->sp, 16);
        add("pc", r->pc, 16);
        add("pstate", r->pstate, 16);
        if (pcOut) *pcOut = r->pc;
    } else {
        // AArch32 compat: uint32 r0..r12, sp(13), lr(14), pc(15), cpsr(16).
        const auto *u = reinterpret_cast<const uint32_t *>(buf);
        char name[8];
        for (int i = 0; i <= 12; ++i) {
            snprintf(name, sizeof(name), "r%d", i);
            add(name, u[i], 8);
        }
        add("sp", u[13], 8);
        add("lr", u[14], 8);
        add("pc", u[15], 8);
        add("cpsr", u[16], 8);
        if (pcOut) *pcOut = u[15];
    }
    frame += '\n';
    return true;
}

// Reads the stopped tracee's pc and whether it is an AArch32 compat tracee
// (same regset-size detection as readAndAppendRegs).
bool getPc(pid_t pid, uint64_t *pc, bool *is32) {
    uint64_t buf[64];
    iovec iov{buf, sizeof(buf)};
    if (ptrace(PTRACE_GETREGSET, pid, reinterpret_cast<void *>(NT_PRSTATUS), &iov) != 0) {
        return false;
    }
    if (iov.iov_len >= sizeof(user_pt_regs)) {
        *pc = reinterpret_cast<const user_pt_regs *>(buf)->pc;
        if (is32) *is32 = false;
    } else {
        *pc = reinterpret_cast<const uint32_t *>(buf)[15];
        if (is32) *is32 = true;
    }
    return true;
}

// PEEK/POKETEXT move one 8-byte word on an arm64 tracer, but instructions are
// 4 bytes (both arches, ARM mode) and may sit in either half — so patch via
// read-8/modify-4/write-8 at the aligned address.
bool readWord32(pid_t pid, uint64_t addr, uint32_t *out) {
    const uint64_t aligned = addr & ~7ULL;
    errno = 0;
    const long word = ptrace(PTRACE_PEEKTEXT, pid, reinterpret_cast<void *>(aligned), nullptr);
    if (errno != 0) return false;
    memcpy(out, reinterpret_cast<const char *>(&word) + (addr - aligned), 4);
    return true;
}

bool writeWord32(pid_t pid, uint64_t addr, uint32_t val) {
    const uint64_t aligned = addr & ~7ULL;
    errno = 0;
    long word = ptrace(PTRACE_PEEKTEXT, pid, reinterpret_cast<void *>(aligned), nullptr);
    if (errno != 0) return false;
    memcpy(reinterpret_cast<char *>(&word) + (addr - aligned), &val, 4);
    return ptrace(PTRACE_POKETEXT, pid, reinterpret_cast<void *>(aligned),
                  reinterpret_cast<void *>(word)) == 0;
}

// Appends the "MEM <hexaddr>\n<hex bytes>" section for the active memory
// watch, read via /proc/<pid>/mem (works on any stopped tracee, no word-size
// games). An unreadable address yields an empty hex line so the UI can say so.
void appendMem(Session *s, std::string &frame) {
    if (s->memWatchLen == 0 || !s->alive) return;
    char tok[32];
    snprintf(tok, sizeof(tok), "MEM %llx\n",
             static_cast<unsigned long long>(s->memWatchAddr));
    frame += tok;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/mem", static_cast<int>(s->pid.load()));
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        uint8_t buf[kMaxMemWatch];
        const ssize_t r = pread(fd, buf, s->memWatchLen,
                                static_cast<off_t>(s->memWatchAddr));
        close(fd);
        for (ssize_t i = 0; i < r; ++i) {
            snprintf(tok, sizeof(tok), "%02x", buf[i]);
            frame += tok;
        }
    }
    frame += '\n';
}

// Classify a waitpid status, update the session, and build the reply frame.
std::string classify(Session *s, int status, const std::string &out) {
    std::string frame;
    const pid_t pid = s->pid;
    if (status < 0) {
        s->alive = false;
        s->error = "wait failed: " + std::string(strerror(errno));
        frame = "error " + s->error + "\n";
    } else if (WIFEXITED(status)) {
        s->alive = false;
        const int code = WEXITSTATUS(status);
        DLOGI("pid %d exited %d", pid, code);
        frame = "exited " + std::to_string(code) + "\n";
    } else if (WIFSIGNALED(status)) {
        s->alive = false;
        const int sig = WTERMSIG(status);
        DLOGI("pid %d killed by signal %d", pid, sig);
        frame = "killed " + std::to_string(sig) + "\n";
    } else if (WIFSTOPPED(status)) {
        const int sig = WSTOPSIG(status);
        if (sig == SIGTRAP) {
            frame = "stopped 5\n";
        } else {
            // Real signal (e.g. SIGSEGV from bad asm): report it with the
            // faulting registers; it is re-injected on the next step/resume.
            s->pendingSignal = sig;
            frame = "signalled " + std::to_string(sig) + "\n";
        }
        std::string regsLine;
        unsigned long long pc = 0;
        const bool haveRegs = readAndAppendRegs(pid, regsLine, &pc);
        if (sig == SIGTRAP && haveRegs && s->breakpoints.count(pc) != 0) {
            char tok[32];
            snprintf(tok, sizeof(tok), "breakpoint %llx\n", pc);
            frame += tok;
        }
        frame += regsLine;
        appendMem(s, frame);
        DLOGI("pid %d stopped sig=%d pc=0x%llx", pid, sig, haveRegs ? pc : 0ULL);
    } else {
        frame = "error unknown wait status\n";
    }
    if (!out.empty()) frame += "OUT\n" + sanitizeUtf8(out);
    return frame;
}

std::string stepOrResume(Session *s, int request, const char *what) {
    if (s == nullptr) return "error invalid session";
    if (!s->error.empty()) return "error " + s->error;
    if (!s->alive) return "error session has ended";

    std::string out;  // tracee output, accumulated across both waits below

    // Stopped on one of our traps? Restore the original instruction and
    // hardware single-step over it, re-arming the trap behind us — so Step
    // executes the real instruction and Continue doesn't re-trap in place.
    uint64_t pc = 0;
    if (getPc(s->pid, &pc, nullptr) && s->breakpoints.count(pc) != 0) {
        if (!writeWord32(s->pid, pc, s->breakpoints[pc])) {
            return std::string("error breakpoint restore failed: ") + strerror(errno);
        }
        const int sig = s->pendingSignal;
        errno = 0;
        if (ptrace(PTRACE_SINGLESTEP, s->pid.load(), nullptr,
                   reinterpret_cast<void *>(static_cast<long>(sig))) != 0) {
            const int err = errno;
            if (err == EIO) {
                // No hardware single-step on this kernel (the ADR-0001
                // fallback): the trap can never be stepped over, so drop this
                // breakpoint (original instruction is already restored).
                DLOGI("pid %d EIO stepping over bp 0x%llx; breakpoint dropped",
                      s->pid.load(), static_cast<unsigned long long>(pc));
                s->breakpoints.erase(pc);
                if (request == PTRACE_SINGLESTEP) return "stepunsupported\n";
                // request == CONT: fall through to the plain continue below.
            } else {
                writeWord32(s->pid, pc, s->trapOpcode);  // undo the restore
                return std::string("error ") + what + " failed: " + strerror(err);
            }
        } else {
            s->pendingSignal = 0;
            const int status = waitAndDrain(s, out);
            if (WIFSTOPPED(status)) writeWord32(s->pid, pc, s->trapOpcode);
            // For Step, this *was* the step. For Continue, only keep going on
            // a clean SIGTRAP step-stop; anything else (exit, kill, a real
            // signal) is reported to the user instead.
            if (request == PTRACE_SINGLESTEP ||
                !(WIFSTOPPED(status) && WSTOPSIG(status) == SIGTRAP)) {
                return classify(s, status, out);
            }
        }
    }

    // Keep pendingSignal until the request succeeds: an EIO single-step does not
    // advance the tracee, so a pending signal must survive for a later resume.
    const int sig = s->pendingSignal;
    errno = 0;
    if (ptrace(request, s->pid.load(), nullptr,
               reinterpret_cast<void *>(static_cast<long>(sig))) != 0) {
        // Some kernels have no hardware single-step for AArch32 compat tracees
        // (returns EIO). Report it distinctly so the UI disables Step but keeps
        // Continue; the tracee is untouched and the session stays valid.
        if (request == PTRACE_SINGLESTEP && errno == EIO) return "stepunsupported\n";
        return std::string("error ") + what + " failed: " + strerror(errno);
    }
    s->pendingSignal = 0;
    const int status = waitAndDrain(s, out);
    return classify(s, status, out);
}

jstring toJstring(JNIEnv *env, const std::string &s) {
    return env->NewStringUTF(s.c_str());
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStart(
        JNIEnv *env, jobject /*thiz*/, jstring jExePath, jobjectArray jArgs, jstring jCwd,
        jobjectArray jEnv) {

    auto *s = new Session();
    const std::string exePath = jstr(env, jExePath);
    const std::string cwd = jstr(env, jCwd);

    std::vector<std::string> argvStr;
    argvStr.push_back(exePath);
    if (jArgs != nullptr) {
        const jsize n = env->GetArrayLength(jArgs);
        for (jsize i = 0; i < n; ++i) {
            auto a = reinterpret_cast<jstring>(env->GetObjectArrayElement(jArgs, i));
            argvStr.push_back(jstr(env, a));
            env->DeleteLocalRef(a);
        }
    }
    std::vector<char *> argv;
    argv.reserve(argvStr.size() + 1);
    for (auto &str : argvStr) argv.push_back(const_cast<char *>(str.c_str()));
    argv.push_back(nullptr);

    std::vector<std::string> envStr;
    if (jEnv != nullptr) {
        const jsize n = env->GetArrayLength(jEnv);
        for (jsize i = 0; i < n; ++i) {
            auto e = reinterpret_cast<jstring>(env->GetObjectArrayElement(jEnv, i));
            envStr.push_back(jstr(env, e));
            env->DeleteLocalRef(e);
        }
    }

    int pipefd[2];
    if (pipe(pipefd) != 0) {
        s->error = std::string("pipe: ") + strerror(errno);
        return reinterpret_cast<jlong>(s);
    }

    const pid_t pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        s->error = std::string("fork: ") + strerror(errno);
        return reinterpret_cast<jlong>(s);
    }

    if (pid == 0) {
        // Child: become a tracee, then exec. The kernel stops us with SIGTRAP
        // at the new program's entry point if execv succeeds.
        close(pipefd[0]);
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        close(pipefd[1]);
        for (auto &kv : envStr) {
            const auto eq = kv.find('=');
            if (eq != std::string::npos) {
                setenv(kv.substr(0, eq).c_str(), kv.substr(eq + 1).c_str(), 1);
            }
        }
        if (!cwd.empty()) {
            if (chdir(cwd.c_str()) != 0) {
                dprintf(STDERR_FILENO, "chdir failed: %s\n", strerror(errno));
            }
        }
        prctl(PR_SET_PDEATHSIG, SIGKILL);  // never outlive the tracer
        if (ptrace(PTRACE_TRACEME, 0, nullptr, nullptr) != 0) {
            dprintf(STDERR_FILENO, "PTRACE_TRACEME failed: %s\n", strerror(errno));
            _exit(127);
        }
        execv(exePath.c_str(), argv.data());
        dprintf(STDERR_FILENO, "execv failed: %s\n", strerror(errno));
        _exit(127);
    }

    // Parent (tracer): wait for the post-execv stop (or early death if the
    // exec failed) and stash that first frame for debugStatus().
    close(pipefd[1]);
    fcntl(pipefd[0], F_SETFL, O_NONBLOCK);
    s->outFd = pipefd[0];
    s->pid = pid;
    s->alive = true;
    DLOGI("started tracee pid %d: %s", pid, exePath.c_str());

    std::string out;
    const int status = waitAndDrain(s, out);
    s->initialFrame = classify(s, status, out);
    if (s->alive) {
        // Tracee is SIGKILLed if this tracer thread exits for any reason.
        ptrace(PTRACE_SETOPTIONS, pid, nullptr,
               reinterpret_cast<void *>(PTRACE_O_EXITKILL));
    }
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStatus(
        JNIEnv *env, jobject /*thiz*/, jlong handle) {
    Session *s = toSession(handle);
    if (s == nullptr) return toJstring(env, "error invalid session");
    if (!s->error.empty()) return toJstring(env, "error " + s->error);
    if (!s->initialFrame.empty()) {
        std::string frame = std::move(s->initialFrame);
        s->initialFrame.clear();
        return toJstring(env, frame);
    }
    if (!s->alive) return toJstring(env, "error session has ended");
    std::string out;
    drainOutput(s, out);
    std::string frame = "stopped 5\n";
    readAndAppendRegs(s->pid, frame, nullptr);
    appendMem(s, frame);
    if (!out.empty()) frame += "OUT\n" + sanitizeUtf8(out);
    return toJstring(env, frame);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugSetBreakpoint(
        JNIEnv *env, jobject /*thiz*/, jlong handle, jlong addr) {
    Session *s = toSession(handle);
    if (s == nullptr) return toJstring(env, "error invalid session");
    if (!s->error.empty()) return toJstring(env, "error " + s->error);
    if (!s->alive) return toJstring(env, "error session has ended");
    const auto a = static_cast<uint64_t>(addr);
    if (s->breakpoints.count(a) != 0) return toJstring(env, "ok");
    bool is32 = false;
    uint64_t pc = 0;
    if (!getPc(s->pid, &pc, &is32)) {
        return toJstring(env, std::string("error regs read failed: ") + strerror(errno));
    }
    s->trapOpcode = is32 ? kBkptArm32 : kBrkArm64;
    uint32_t orig = 0;
    if (!readWord32(s->pid, a, &orig)) {
        return toJstring(env, std::string("error breakpoint peek failed: ") + strerror(errno));
    }
    if (!writeWord32(s->pid, a, s->trapOpcode)) {
        return toJstring(env, std::string("error breakpoint poke failed: ") + strerror(errno));
    }
    s->breakpoints[a] = orig;
    DLOGI("pid %d breakpoint set at 0x%llx (orig %08x)", s->pid.load(),
          static_cast<unsigned long long>(a), orig);
    return toJstring(env, "ok");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugClearBreakpoint(
        JNIEnv *env, jobject /*thiz*/, jlong handle, jlong addr) {
    Session *s = toSession(handle);
    if (s == nullptr) return toJstring(env, "error invalid session");
    const auto a = static_cast<uint64_t>(addr);
    const auto it = s->breakpoints.find(a);
    if (it == s->breakpoints.end()) return toJstring(env, "ok");
    // A dead tracee needs no unpatching; just forget the breakpoint.
    if (s->alive && !writeWord32(s->pid, a, it->second)) {
        return toJstring(env, std::string("error breakpoint restore failed: ") + strerror(errno));
    }
    s->breakpoints.erase(it);
    DLOGI("pid %d breakpoint cleared at 0x%llx", s->pid.load(),
          static_cast<unsigned long long>(a));
    return toJstring(env, "ok");
}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugSetMemWatch(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle, jlong addr, jint len) {
    Session *s = toSession(handle);
    if (s == nullptr) return;
    s->memWatchAddr = static_cast<uint64_t>(addr);
    s->memWatchLen = len <= 0 ? 0 : std::min(static_cast<size_t>(len), kMaxMemWatch);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStep(
        JNIEnv *env, jobject /*thiz*/, jlong handle) {
    return toJstring(env, stepOrResume(toSession(handle), PTRACE_SINGLESTEP, "single-step"));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugResume(
        JNIEnv *env, jobject /*thiz*/, jlong handle) {
    return toJstring(env, stepOrResume(toSession(handle), PTRACE_CONT, "continue"));
}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugInterrupt(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session *s = toSession(handle);
    if (s == nullptr) return;
    const pid_t pid = s->pid;
    if (s->alive && pid > 0) kill(pid, SIGKILL);
}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStop(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    Session *s = toSession(handle);
    if (s == nullptr) return;
    const pid_t pid = s->pid;
    if (s->alive && pid > 0) {
        kill(pid, SIGKILL);
        int status = 0;
        while (waitpid(pid, &status, 0) < 0 && errno == EINTR) { /* retry */ }
        DLOGI("pid %d stopped session, reaped", pid);
    }
    if (s->outFd >= 0) close(s->outFd);
    delete s;
}

#else  // !__aarch64__ — stubs so the armeabi-v7a ABI still builds and links.

namespace {
constexpr const char *kUnsupported = "error unsupported: debugging requires ARM64";
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStart(
        JNIEnv *, jobject, jstring, jobjectArray, jstring, jobjectArray) {
    DLOGE("debugStart called on non-arm64 ABI");
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStatus(JNIEnv *env, jobject, jlong) {
    return env->NewStringUTF(kUnsupported);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStep(JNIEnv *env, jobject, jlong) {
    return env->NewStringUTF(kUnsupported);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugResume(JNIEnv *env, jobject, jlong) {
    return env->NewStringUTF(kUnsupported);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugSetBreakpoint(
        JNIEnv *env, jobject, jlong, jlong) {
    return env->NewStringUTF(kUnsupported);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugClearBreakpoint(
        JNIEnv *env, jobject, jlong, jlong) {
    return env->NewStringUTF(kUnsupported);
}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugSetMemWatch(
        JNIEnv *, jobject, jlong, jlong, jint) {}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugInterrupt(JNIEnv *, jobject, jlong) {}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStop(JNIEnv *, jobject, jlong) {}

#endif  // __aarch64__

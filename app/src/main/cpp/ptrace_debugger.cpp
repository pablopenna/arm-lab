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
//            "killed <n>" | "error <message>"
//   line 2 : "REGS <34 hex values: x0..x30 sp pc pstate>"  (stopped/signalled)
//   then   : "OUT\n<captured stdout+stderr>"               (when non-empty)
//
// Only AArch64 is implemented: 32-bit ARM kernels have no PTRACE_SINGLESTEP
// (returns EIO; software stepping is a future task), and this file must still
// compile for the armeabi-v7a ABI — hence the big #ifdef.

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

#include <atomic>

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

struct Session {
    std::atomic<pid_t> pid{-1};
    std::atomic<bool> alive{false};  // tracee exists (stopped or running)
    int outFd = -1;            // nonblocking read end of merged stdout/stderr
    int pendingSignal = 0;     // non-SIGTRAP stop signal, re-injected on resume
    std::string error;         // non-empty => session permanently unusable
    std::string initialFrame;  // frame from the post-execv stop, for debugStatus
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

bool readRegs(pid_t pid, user_pt_regs &regs) {
    iovec iov{&regs, sizeof(regs)};
    return ptrace(PTRACE_GETREGSET, pid, reinterpret_cast<void *>(NT_PRSTATUS), &iov) == 0;
}

void appendRegs(std::string &frame, const user_pt_regs &regs) {
    frame += "REGS";
    char hex[24];
    auto add = [&](unsigned long long v) {
        snprintf(hex, sizeof(hex), " %016llx", v);
        frame += hex;
    };
    for (unsigned long long x : regs.regs) add(x);  // x0..x30
    add(regs.sp);
    add(regs.pc);
    add(regs.pstate);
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
        user_pt_regs regs{};
        const bool haveRegs = readRegs(pid, regs);
        if (sig == SIGTRAP) {
            frame = "stopped 5\n";
        } else {
            // Real signal (e.g. SIGSEGV from bad asm): report it with the
            // faulting registers; it is re-injected on the next step/resume.
            s->pendingSignal = sig;
            frame = "signalled " + std::to_string(sig) + "\n";
        }
        DLOGI("pid %d stopped sig=%d pc=0x%llx", pid, sig,
              haveRegs ? static_cast<unsigned long long>(regs.pc) : 0ULL);
        if (haveRegs) appendRegs(frame, regs);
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
    const int sig = s->pendingSignal;
    s->pendingSignal = 0;
    if (ptrace(request, s->pid.load(), nullptr,
               reinterpret_cast<void *>(static_cast<long>(sig))) != 0) {
        return std::string("error ") + what + " failed: " + strerror(errno);
    }
    std::string out;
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
    user_pt_regs regs{};
    std::string frame = "stopped 5\n";
    if (readRegs(s->pid, regs)) appendRegs(frame, regs);
    if (!out.empty()) frame += "OUT\n" + sanitizeUtf8(out);
    return toJstring(env, frame);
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

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugInterrupt(JNIEnv *, jobject, jlong) {}

extern "C" JNIEXPORT void JNICALL
Java_com_rockmary_armlab_engine_DebugBridge_debugStop(JNIEnv *, jobject, jlong) {}

#endif  // __aarch64__

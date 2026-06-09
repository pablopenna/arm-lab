// Native bridge for ARM Lab.
//
// runProcess(): fork + exec a binary, capturing combined stdout/stderr and the
// exit status. This is the reusable primitive behind every stage of the
// pipeline — running the bundled `as`/`ld`, and the user's compiled program.
//
// Return value is a single string the Kotlin side parses:
//   line 1 : "exit <code>" | "signal <n>" | "error <message>"
//   rest   : combined stdout + stderr of the process
//
// Note: stdout/stderr are merged onto one pipe. The parent closes its write end
// before draining, so read() reaches EOF when the child exits; we waitpid()
// only after EOF to avoid a full-pipe deadlock.

#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <cstring>
#include <string>
#include <vector>

#include <fcntl.h>
#include <sys/wait.h>
#include <unistd.h>

#define LOG_TAG "armlab"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::string jstr(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_rockmary_armlab_engine_NativeBridge_runProcess(
        JNIEnv *env, jobject /*thiz*/, jstring jExePath, jobjectArray jArgs, jstring jCwd,
        jobjectArray jEnv) {

    const std::string exePath = jstr(env, jExePath);
    const std::string cwd = jstr(env, jCwd);

    // Build argv: [exePath, args..., nullptr].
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
    for (auto &s : argvStr) argv.push_back(const_cast<char *>(s.c_str()));
    argv.push_back(nullptr);

    // Extra environment entries ("KEY=VALUE") to set in the child before exec.
    std::vector<std::string> envStr;
    if (jEnv != nullptr) {
        const jsize n = env->GetArrayLength(jEnv);
        for (jsize i = 0; i < n; ++i) {
            auto e = reinterpret_cast<jstring>(env->GetObjectArrayElement(jEnv, i));
            envStr.push_back(jstr(env, e));
            env->DeleteLocalRef(e);
        }
    }

    auto fail = [&](const std::string &msg) -> jstring {
        return env->NewStringUTF(("error " + msg).c_str());
    };

    int pipefd[2];
    if (pipe(pipefd) != 0) {
        return fail(std::string("pipe: ") + strerror(errno));
    }

    const pid_t pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        return fail(std::string("fork: ") + strerror(errno));
    }

    if (pid == 0) {
        // Child: redirect stdout+stderr to the pipe, then exec.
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
        execv(exePath.c_str(), argv.data());
        // Only reached if exec failed.
        dprintf(STDERR_FILENO, "execv failed: %s\n", strerror(errno));
        _exit(127);
    }

    // Parent: drain the pipe to EOF, then reap.
    close(pipefd[1]);
    std::string output;
    char buf[4096];
    ssize_t r;
    while ((r = read(pipefd[0], buf, sizeof(buf))) > 0) {
        output.append(buf, static_cast<size_t>(r));
    }
    close(pipefd[0]);

    int status = 0;
    while (waitpid(pid, &status, 0) < 0 && errno == EINTR) { /* retry */ }

    std::string header;
    if (WIFEXITED(status)) {
        header = "exit " + std::to_string(WEXITSTATUS(status));
    } else if (WIFSIGNALED(status)) {
        header = "signal " + std::to_string(WTERMSIG(status));
    } else {
        header = "error unknown wait status";
    }

    return env->NewStringUTF((header + "\n" + output).c_str());
}

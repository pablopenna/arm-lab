package com.rockmary.armlab.engine

/** JNI entry points implemented in app/src/main/cpp/native-bridge.cpp. */
object NativeBridge {
    init {
        System.loadLibrary("armlab")
    }

    /**
     * Fork + exec [exePath] with [args] in working dir [cwd], capturing combined
     * stdout/stderr. Returns a string whose first line is the status
     * ("exit <code>" | "signal <n>" | "error <msg>") and whose remainder is the
     * process output.
     */
    external fun runProcess(exePath: String, args: Array<String>, cwd: String): String
}

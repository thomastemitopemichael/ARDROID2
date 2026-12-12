// Starts a program that inherits an already-open USB file descriptor. Java's ProcessBuilder closes every descriptor
// above 2 in the child, so minichlink (which needs the WCH-LinkE descriptor Android gave the app) is started here.
#include <jni.h>
#include <cerrno>
#include <csignal>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

namespace {
std::string str(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}
std::vector<std::string> strs(JNIEnv* env, jobjectArray a) {
    std::vector<std::string> out;
    jsize n = a ? env->GetArrayLength(a) : 0;
    for (jsize i = 0; i < n; i++) {
        auto* js = static_cast<jstring>(env->GetObjectArrayElement(a, i));
        out.push_back(str(env, js));
        env->DeleteLocalRef(js);
    }
    return out;
}
}  // namespace

extern "C" {

// Returns int[3] { pid, stdoutReadFd, stdinWriteFd } or int[1] { -errno } on failure.
JNIEXPORT jintArray JNICALL
Java_com_example_ardroid_ch32v_FdSpawn_nativeSpawn(JNIEnv* env, jclass, jstring jexe, jobjectArray jargs,
                                                    jobjectArray jenv, jint usbFd, jstring jwork) {
    std::string exe = str(env, jexe), work = str(env, jwork);
    std::vector<std::string> args = strs(env, jargs), envs = strs(env, jenv);

    int keep = -1;
    if (usbFd >= 0) {
        keep = fcntl(usbFd, F_DUPFD, 10);   // F_DUPFD leaves close-on-exec off, so the child keeps it
        if (keep < 0) { jint e = -errno; jintArray r = env->NewIntArray(1); env->SetIntArrayRegion(r, 0, 1, &e); return r; }
        envs.push_back("MINICHLINK_USB_FD=" + std::to_string(keep));
    }
    std::vector<char*> argv, envp;
    argv.push_back(const_cast<char*>(exe.c_str()));
    for (auto& a : args) argv.push_back(const_cast<char*>(a.c_str()));
    argv.push_back(nullptr);
    for (auto& e : envs) envp.push_back(const_cast<char*>(e.c_str()));
    envp.push_back(nullptr);

    int out[2], in[2];
    if (pipe2(out, O_CLOEXEC) != 0 || pipe2(in, O_CLOEXEC) != 0) {
        jint e = -errno; if (keep >= 0) close(keep);
        jintArray r = env->NewIntArray(1); env->SetIntArrayRegion(r, 0, 1, &e); return r;
    }
    pid_t pid = fork();
    if (pid < 0) {
        jint e = -errno; close(out[0]); close(out[1]); close(in[0]); close(in[1]); if (keep >= 0) close(keep);
        jintArray r = env->NewIntArray(1); env->SetIntArrayRegion(r, 0, 1, &e); return r;
    }
    if (pid == 0) {                              // child: only async-signal-safe calls until exec
        dup2(in[0], 0); dup2(out[1], 1); dup2(out[1], 2);
        if (!work.empty() && chdir(work.c_str()) != 0) { /* keep going in the current folder */ }
        execve(exe.c_str(), argv.data(), envp.data());
        _exit(127);
    }
    close(out[1]); close(in[0]);
    if (keep >= 0) close(keep);
    jint res[3] = { pid, out[0], in[1] };
    jintArray r = env->NewIntArray(3);
    env->SetIntArrayRegion(r, 0, 3, res);
    return r;
}

// Blocks until the child ends. Returns its exit code, or 128 + signal.
JNIEXPORT jint JNICALL Java_com_example_ardroid_ch32v_FdSpawn_nativeWait(JNIEnv*, jclass, jint pid) {
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) { if (errno != EINTR) return -1; }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

JNIEXPORT void JNICALL Java_com_example_ardroid_ch32v_FdSpawn_nativeKill(JNIEnv*, jclass, jint pid, jint sig) {
    if (pid > 0) kill(pid, sig);
}

}  // extern "C"

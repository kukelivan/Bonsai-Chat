#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <cstdlib>
#include <cstdio>
#include <string>
#include <vector>

int llama_server(int argc, char **argv);
extern "C" struct ggml_backend_reg *ggml_backend_load(const char *path);
extern "C" struct ggml_backend_reg *ggml_backend_reg_by_name(const char *name);

static std::string read_string(JNIEnv *env, jstring value) {
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

extern "C" JNIEXPORT jint JNICALL Java_dev_bonsai_chat_LocalEngineService_runServer(
        JNIEnv *env, jclass, jobjectArray arguments, jobjectArray settings, jstring log_path, jstring library_path) {
    const std::string path = read_string(env, log_path);
    int log_fd = open(path.c_str(), O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0600);
    if (log_fd < 0) return 70;
    if (dup2(log_fd, STDERR_FILENO) < 0 || dup2(log_fd, STDOUT_FILENO) < 0) {
        close(log_fd);
        return 71;
    }
    close(log_fd);
    for (jsize i = 0; i < env->GetArrayLength(settings); i += 2) {
        auto key = static_cast<jstring>(env->GetObjectArrayElement(settings, i));
        auto value = static_cast<jstring>(env->GetObjectArrayElement(settings, i + 1));
        setenv(read_string(env, key).c_str(), read_string(env, value).c_str(), 1);
        env->DeleteLocalRef(key);
        env->DeleteLocalRef(value);
    }
    const std::string libraries = read_string(env, library_path);
    // Official Snapdragon releases link these backends into libggml already.
    // Local experimental builds may instead export the dynamic plugin entry point.
    struct Backend { const char *registry; const char *library; };
    for (const auto &backend : {Backend{"CPU", "libggml-cpu.so"}, Backend{"HTP", "libggml-hexagon.so"}}) {
        if (ggml_backend_reg_by_name(backend.registry)) continue;
        const std::string path = libraries + "/" + backend.library;
        if (!ggml_backend_load(path.c_str()) || !ggml_backend_reg_by_name(backend.registry)) {
            std::fprintf(stderr, "Cannot register %s\n", backend.library);
            return 72;
        }
    }
    std::vector<std::string> strings;
    for (jsize i = 0; i < env->GetArrayLength(arguments); ++i) {
        auto argument = static_cast<jstring>(env->GetObjectArrayElement(arguments, i));
        strings.emplace_back(read_string(env, argument));
        env->DeleteLocalRef(argument);
    }
    std::vector<char *> argv;
    for (auto &argument : strings) argv.push_back(argument.data());
    argv.push_back(nullptr);
    return llama_server(static_cast<int>(strings.size()), argv.data());
}

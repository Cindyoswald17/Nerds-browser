#include <jni.h>
#include <string>
#include <android/log.h>

#define LOG_TAG "NerdsCore"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

// Escape string agar balasan JSON tetap valid walau pesan ekstensi
// mengandung tanda kutip, backslash, atau karakter kontrol.
static std::string jsonEscape(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (unsigned char c : in) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nerds_browser_gecko_MainActivity_handleExtensionMessage(
        JNIEnv* env,
        jobject /* this */,
        jstring message) {
    const char* raw = message ? env->GetStringUTFChars(message, nullptr) : nullptr;
    std::string input(raw ? raw : "");
    if (raw) env->ReleaseStringUTFChars(message, raw);

    LOGI("Pesan dari ekstensi: %s", input.c_str());

    // Di sini nanti logika C++ Nerds (filter, proxy, otomasi, state).
    std::string reply =
        "{\"status\":\"ok\",\"engine\":\"nerds_core_cpp\",\"echo\":\"" +
        jsonEscape(input) + "\"}";
    return env->NewStringUTF(reply.c_str());
}

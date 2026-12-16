#include <jni.h>
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif
#include <string>
#include <vector>
#include <memory>
#include <chrono>
#include <thread>
#include <mutex>
#include <algorithm>
#include <filesystem>
#include <cmath>
#include <cctype>
#include <cstdio>
#include "bit7zlibrary.hpp"
#include "bitfileextractor.hpp"
#include "bitfilecompressor.hpp"
#include "bitarchivereader.hpp"
#include "bitexception.hpp"
#include "LegacyEncoding.h"

#define LOGE(fmt, ...) std::fprintf(stderr, "[Bit7zJNI][E] " fmt "\n", ##__VA_ARGS__)
#define LOGI(fmt, ...) std::fprintf(stderr, "[Bit7zJNI][I] " fmt "\n", ##__VA_ARGS__)

#ifdef _WIN32
static constexpr const char* DEFAULT_SELF_LIB = "unrar-jni.dll";
#else
static constexpr const char* DEFAULT_SELF_LIB = "libunrar-jni.so";
#endif

extern "C"
JNIEXPORT void JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_setZipCodePageNative(
        JNIEnv *env, jobject thiz, jint code_page) {
    (void)env;
    (void)thiz;
    const uint32_t cp = static_cast<uint32_t>(code_page);
    LegacyEncoding::SetGlobalZipCodePage(cp);
    if (cp == 0) {
        LegacyEncoding::ClearThreadZipCodePage();
    } else {
        LegacyEncoding::SetThreadZipCodePage(cp);
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_getBit7zVersionNative(
        JNIEnv *env, jobject thiz) {
    (void)thiz;
    return env->NewStringUTF("4.1.0");
}

static std::string jstringToString(JNIEnv *env, jstring jstr) {
    if (!jstr) return "";
    const char *chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

static jstring safeStringToJstring(JNIEnv *env, const std::string &str) {
    if (str.empty()) {
        return env->NewStringUTF("");
    }

    const unsigned char *bytes = reinterpret_cast<const unsigned char*>(str.data());
    size_t len = str.length();
    bool isValidUtf8 = true;
    size_t i = 0;

    while (i < len) {
        if (bytes[i] == 0) {
            isValidUtf8 = false;
            break;
        } else if (bytes[i] <= 0x7F) {
            i++;
        } else if ((bytes[i] & 0xE0) == 0xC0) {
            if (i + 1 >= len || (bytes[i + 1] & 0xC0) != 0x80 || (bytes[i] & 0xFE) == 0xC0) {
                isValidUtf8 = false;
                break;
            }
            i += 2;
        } else if ((bytes[i] & 0xF0) == 0xE0) {
            if (i + 2 >= len || (bytes[i + 1] & 0xC0) != 0x80 || (bytes[i + 2] & 0xC0) != 0x80) {
                isValidUtf8 = false;
                break;
            }
            if (bytes[i] == 0xE0 && (bytes[i + 1] & 0xE0) == 0x80) {
                isValidUtf8 = false;
                break;
            }
            if (bytes[i] == 0xED && (bytes[i + 1] & 0xA0) == 0xA0) {
                isValidUtf8 = false;
                break;
            }
            i += 3;
        } else if ((bytes[i] & 0xF8) == 0xF0) {
            if (i + 3 >= len || (bytes[i + 1] & 0xC0) != 0x80 || (bytes[i + 2] & 0xC0) != 0x80 || (bytes[i + 3] & 0xC0) != 0x80) {
                isValidUtf8 = false;
                break;
            }
            if (bytes[i] == 0xF0 && (bytes[i + 1] & 0xF0) == 0x80) {
                isValidUtf8 = false;
                break;
            }
            if (bytes[i] == 0xF4 && bytes[i + 1] > 0x8F) {
                isValidUtf8 = false;
                break;
            }
            i += 4;
        } else {
            isValidUtf8 = false;
            break;
        }
    }

    if (isValidUtf8) {
        jstring res = env->NewStringUTF(str.c_str());
        if (!env->ExceptionCheck() && res) {
            return res;
        }
        env->ExceptionClear();
    }

    jbyteArray byteArray = env->NewByteArray(static_cast<jsize>(len));
    if (!byteArray) {
        return env->NewStringUTF("");
    }
    env->SetByteArrayRegion(byteArray, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(str.data()));

    jclass strClass = env->FindClass("java/lang/String");
    if (!strClass) {
        env->DeleteLocalRef(byteArray);
        return env->NewStringUTF("");
    }

    jmethodID strConstructor = env->GetMethodID(strClass, "<init>", "([BLjava/lang/String;)V");
    jstring result = nullptr;

    if (strConstructor) {
        jstring gbkCharset = env->NewStringUTF("GB18030");
        if (gbkCharset) {
            result = static_cast<jstring>(env->NewObject(strClass, strConstructor, byteArray, gbkCharset));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                result = nullptr;
            }
            env->DeleteLocalRef(gbkCharset);
        }

        if (!result) {
            jstring isoCharset = env->NewStringUTF("ISO-8859-1");
            if (isoCharset) {
                result = static_cast<jstring>(env->NewObject(strClass, strConstructor, byteArray, isoCharset));
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    result = nullptr;
                }
                env->DeleteLocalRef(isoCharset);
            }
        }
    }

    env->DeleteLocalRef(byteArray);
    if (result) {
        return result;
    }
    return env->NewStringUTF("");
}

static std::string normalizeNativeErrorToUtf8(const char* message) {
    if (!message || !*message) return "Native archive error";
    std::string raw(message);
#ifdef _WIN32
    // Check whether raw is already valid UTF-8; if not, convert from Windows active code page (e.g. GBK/CP936) to UTF-8.
    int utf8Check = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, raw.c_str(), -1, nullptr, 0);
    if (utf8Check <= 0) {
        int wideLen = MultiByteToWideChar(CP_ACP, 0, raw.c_str(), -1, nullptr, 0);
        if (wideLen > 0) {
            std::wstring wide(static_cast<size_t>(wideLen), L'\0');
            if (MultiByteToWideChar(CP_ACP, 0, raw.c_str(), -1, &wide[0], wideLen) > 0) {
                int outLen = WideCharToMultiByte(CP_UTF8, 0, wide.c_str(), -1, nullptr, 0, nullptr, nullptr);
                if (outLen > 0) {
                    std::string utf8(static_cast<size_t>(outLen - 1), '\0');
                    WideCharToMultiByte(CP_UTF8, 0, wide.c_str(), -1, &utf8[0], outLen, nullptr, nullptr);
                    return utf8;
                }
            }
        }
    }
#endif
    return raw;
}

static void throwJavaException(JNIEnv* env, const char* message) {
    jclass exClass = env->FindClass("java/lang/Exception");
    if (!exClass) return;
    std::string utf8Msg = normalizeNativeErrorToUtf8(message);
    jstring jMsg = safeStringToJstring(env, utf8Msg);
    jmethodID ctor = env->GetMethodID(exClass, "<init>", "(Ljava/lang/String;)V");
    if (ctor && jMsg) {
        jthrowable exObj = static_cast<jthrowable>(env->NewObject(exClass, ctor, jMsg));
        env->DeleteLocalRef(jMsg);
        if (exObj) {
            env->Throw(exObj);
            env->DeleteLocalRef(exObj);
            env->DeleteLocalRef(exClass);
            return;
        }
    }
    if (jMsg) env->DeleteLocalRef(jMsg);
    env->ThrowNew(exClass, utf8Msg.c_str());
    env->DeleteLocalRef(exClass);
}

static std::mutex g_libCacheMutex;
static std::shared_ptr<bit7z::Bit7zLibrary> g_cachedLib;
static std::string g_cachedLibPath;

static std::shared_ptr<bit7z::Bit7zLibrary> openBit7zLibrary(const std::string& libPathStr) {
    std::lock_guard<std::mutex> lock(g_libCacheMutex);
    if (g_cachedLib && (g_cachedLibPath == libPathStr || libPathStr.empty())) {
        return g_cachedLib;
    }
    std::shared_ptr<bit7z::Bit7zLibrary> lib;
    if (!libPathStr.empty()) {
        try {
            lib = std::make_shared<bit7z::Bit7zLibrary>(libPathStr);
        } catch (...) {}
    }
    if (!lib) {
        try {
            lib = std::make_shared<bit7z::Bit7zLibrary>(DEFAULT_SELF_LIB);
        } catch (...) {}
    }
    if (!lib) {
        lib = std::make_shared<bit7z::Bit7zLibrary>("");
    }
#ifdef _WIN32
    try { lib->useLargePages(); } catch (...) {}
#endif
    g_cachedLib = lib;
    g_cachedLibPath = libPathStr;
    return lib;
}

struct Bit7zCallbackState {
    JavaVM* vm = nullptr;
    std::shared_ptr<_jobject> globalProgressShared;
    jclass globalFloatClass = nullptr;
    jmethodID floatConstructor = nullptr;
    jmethodID invokeMethod = nullptr;
    std::string actionName;
    uint64_t totalSize = 0;
    uint64_t processedBytes = 0;
    uint64_t totalItems = 0;
    uint64_t processedFiles = 0;
    std::string currentFile;
    double lastProgress = 0.0;
    std::chrono::steady_clock::time_point lastUpdateTime{};
    bool hasEmitted = false;
    std::mutex mutex;
};

static std::string formatBytesShort(uint64_t bytes) {
    char buf[64];
    constexpr double KB = 1024.0;
    constexpr double MB = 1024.0 * 1024.0;
    constexpr double GB = 1024.0 * 1024.0 * 1024.0;
    if (bytes >= static_cast<uint64_t>(GB)) {
        std::snprintf(buf, sizeof(buf), "%.2f GB", static_cast<double>(bytes) / GB);
    } else if (bytes >= static_cast<uint64_t>(MB)) {
        std::snprintf(buf, sizeof(buf), "%.1f MB", static_cast<double>(bytes) / MB);
    } else if (bytes >= static_cast<uint64_t>(KB)) {
        std::snprintf(buf, sizeof(buf), "%.0f KB", static_cast<double>(bytes) / KB);
    } else {
        std::snprintf(buf, sizeof(buf), "%llu B", static_cast<unsigned long long>(bytes));
    }
    return std::string(buf);
}

static double computeBlendedProgress(const Bit7zCallbackState& st) {
    // 7-Zip/bit7z fires fileCallback when STARTING each file (not when finished).
    // Previously, for a single >100MB file (totalItems == 1), fileCallback incremented
    // processedFiles to 1 while processedBytes was still 0, causing fileProg * 0.96 = 0.96
    // to latch immediately and stall the progress bar at 96% until completion!
    double byteProg = (st.totalSize > 0)
        ? (std::min)(1.0, static_cast<double>(st.processedBytes) / static_cast<double>(st.totalSize))
        : 0.0;
    uint64_t completedFiles = (st.processedFiles > 0) ? (st.processedFiles - 1) : 0;
    double completedFileProg = (st.totalItems > 1 && completedFiles > 0)
        ? (std::min)(1.0, static_cast<double>(completedFiles) / static_cast<double>(st.totalItems))
        : 0.0;

    double combined = 0.0;
    if (byteProg > 0.0005) {
        // Real byte progress from 7-Zip SetCompleted is always authoritative.
        // Never allow file-start counts to leap ahead of real byte progress on large files.
        if (st.totalItems > 1 && completedFileProg > 0.001) {
            combined = 0.92 * byteProg + 0.08 * completedFileProg;
            if (byteProg > combined) combined = byteProg;
        } else {
            combined = byteProg;
        }
    } else if (completedFileProg > 0.001) {
        // Conservative cap for solid archives buffering many tiny files before SetCompleted arrives
        combined = completedFileProg * 0.35;
    } else if (st.processedFiles > 0) {
        combined = 0.015;
    }
    if (combined >= 0.99) combined = 0.99;
    if (combined < st.lastProgress) combined = st.lastProgress;
    return combined;
}

static void emitCallbackProgress(
    const std::shared_ptr<Bit7zCallbackState>& state,
    double progress,
    const std::string& customMsg,
    bool force
) {
    if (!state || !state->vm) return;

    std::string msgToSend;
    double progressToSend = 0.0;
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        double clamped = (std::max)(0.0, (std::min)(1.0, progress));
        if (clamped < state->lastProgress) clamped = state->lastProgress;

        auto now = std::chrono::steady_clock::now();
        auto elapsed_ms = state->hasEmitted
            ? std::chrono::duration_cast<std::chrono::milliseconds>(now - state->lastUpdateTime).count()
            : 1000LL;

        if (!force && clamped < 1.0) {
            if (elapsed_ms < 60) return;
            if (state->hasEmitted && (clamped - state->lastProgress) < 0.0015 && elapsed_ms < 200) return;
        }

        state->lastProgress = clamped;
        state->lastUpdateTime = now;
        state->hasEmitted = true;
        progressToSend = clamped;

        if (!customMsg.empty()) {
            msgToSend = customMsg;
        } else {
            std::string fileTail = state->currentFile;
            auto slashPos = fileTail.find_last_of("/\\");
            if (slashPos != std::string::npos && slashPos + 1 < fileTail.size()) {
                fileTail = fileTail.substr(slashPos + 1);
            }
            std::string byteHint;
            if (state->totalSize >= 10ULL * 1024ULL * 1024ULL && state->processedBytes > 0) {
                uint64_t shownBytes = (std::min)(state->processedBytes, state->totalSize);
                byteHint = " [" + formatBytesShort(shownBytes) + " / " + formatBytesShort(state->totalSize) + "]";
            }
            if (state->totalItems > 1 && state->processedFiles > 0) {
                uint64_t shownFiles = (std::min)(state->processedFiles, state->totalItems);
                msgToSend = state->actionName + " (" + std::to_string(shownFiles) + "/" + std::to_string(state->totalItems) + ")" + byteHint + (fileTail.empty() ? "" : ": " + fileTail);
            } else if (!fileTail.empty()) {
                msgToSend = state->actionName + byteHint + ": " + fileTail;
            } else {
                msgToSend = state->actionName + byteHint + "...";
            }
        }
    }

    JavaVM* cbVm = state->vm;
    JNIEnv* threadEnv = nullptr;
    bool attached = false;
    if (cbVm->GetEnv(reinterpret_cast<void**>(&threadEnv), JNI_VERSION_1_6) == JNI_EDETACHED) {
        if (cbVm->AttachCurrentThread(reinterpret_cast<void**>(&threadEnv), nullptr) == JNI_OK) {
            attached = true;
        }
    }

    if (threadEnv) {
        if (threadEnv->ExceptionCheck()) threadEnv->ExceptionClear();
        jobject progressObj = state->globalProgressShared.get();
        if (progressObj && state->invokeMethod && state->globalFloatClass && state->floatConstructor) {
            jobject floatObj = threadEnv->NewObject(state->globalFloatClass, state->floatConstructor, static_cast<float>(progressToSend));
            if (threadEnv->ExceptionCheck()) { threadEnv->ExceptionClear(); floatObj = nullptr; }

            if (floatObj) {
                jstring statusMsg = safeStringToJstring(threadEnv, msgToSend);
                if (threadEnv->ExceptionCheck()) { threadEnv->ExceptionClear(); statusMsg = nullptr; }

                if (statusMsg) {
                    threadEnv->CallObjectMethod(progressObj, state->invokeMethod, floatObj, statusMsg);
                    if (threadEnv->ExceptionCheck()) threadEnv->ExceptionClear();
                    threadEnv->DeleteLocalRef(statusMsg);
                }
                threadEnv->DeleteLocalRef(floatObj);
            }
        }
    }

    if (attached) {
        cbVm->DetachCurrentThread();
    }
}

template<typename HandlerType>
std::shared_ptr<Bit7zCallbackState> setupHandlerCallbacks(
    JNIEnv *env,
    HandlerType& handler,
    jobject on_progress,
    const std::string& actionName,
    uint64_t expectedItems = 0,
    uint64_t expectedTotalBytes = 0
) {
    if (!on_progress) return nullptr;

    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    if (!vm) return nullptr;

    jobject globalProgress = env->NewGlobalRef(on_progress);

    jclass floatClass = env->FindClass("java/lang/Float");
    jclass globalFloatClass = floatClass ? static_cast<jclass>(env->NewGlobalRef(floatClass)) : nullptr;
    jmethodID floatConstructor = floatClass ? env->GetMethodID(floatClass, "<init>", "(F)V") : nullptr;

    jclass callbackClass = env->GetObjectClass(on_progress);
    jmethodID invokeMethod = callbackClass ? env->GetMethodID(callbackClass, "invoke", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;") : nullptr;

    auto globalProgressShared = std::shared_ptr<_jobject>(globalProgress, [vm, globalFloatClass](jobject ref) {
        if (vm) {
            JNIEnv* threadEnv = nullptr;
            bool attached = false;
            if (vm->GetEnv(reinterpret_cast<void**>(&threadEnv), JNI_VERSION_1_6) == JNI_EDETACHED) {
                if (vm->AttachCurrentThread(reinterpret_cast<void**>(&threadEnv), nullptr) == JNI_OK) {
                    attached = true;
                }
            }
            if (threadEnv) {
                if (ref) threadEnv->DeleteGlobalRef(ref);
                if (globalFloatClass) threadEnv->DeleteGlobalRef(globalFloatClass);
            }
            if (attached) {
                vm->DetachCurrentThread();
            }
        }
    });

    auto state = std::make_shared<Bit7zCallbackState>();
    state->vm = vm;
    state->globalProgressShared = globalProgressShared;
    state->globalFloatClass = globalFloatClass;
    state->floatConstructor = floatConstructor;
    state->invokeMethod = invokeMethod;
    state->actionName = actionName;
    state->totalSize = expectedTotalBytes;
    state->totalItems = expectedItems;

    handler.setTotalCallback([state](uint64_t total) {
        std::lock_guard<std::mutex> lock(state->mutex);
        if (total > 0) state->totalSize = total;
    });

    handler.setFileCallback([state](const std::string& path) {
        double p = 0.0;
        bool firstFile = false;
        {
            std::lock_guard<std::mutex> lock(state->mutex);
            state->currentFile = path;
            state->processedFiles++;
            firstFile = (state->processedFiles == 1);
            p = computeBlendedProgress(*state);
        }
        emitCallbackProgress(state, p, "", firstFile);
    });

    handler.setProgressCallback([state](uint64_t processed) -> bool {
        double p = 0.0;
        {
            std::lock_guard<std::mutex> lock(state->mutex);
            if (processed > state->processedBytes) {
                state->processedBytes = processed;
            }
            p = computeBlendedProgress(*state);
        }
        emitCallbackProgress(state, p, "", false);
        return true;
    });

    return state;
}

static const bit7z::BitInFormat* resolveBitInFormat(const std::string& fmt) {
    std::string f = fmt;
    for (char &c : f) {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }

    if (f == "7z") return &bit7z::BitFormat::SevenZip;
    if (f == "zip" || f == "jar" || f == "apk" || f == "cbz" || f == "zipx") return &bit7z::BitFormat::Zip;
    if (f == "rar") return &bit7z::BitFormat::Rar;
    if (f == "rar5") return &bit7z::BitFormat::Rar5;
    if (f == "tar") return &bit7z::BitFormat::Tar;
    if (f == "gz" || f == "gzip" || f == "tar.gz" || f == "tgz") return &bit7z::BitFormat::GZip;
    if (f == "bz2" || f == "bzip2" || f == "tar.bz2" || f == "tbz" || f == "tbz2") return &bit7z::BitFormat::BZip2;
    if (f == "xz" || f == "tar.xz" || f == "txz") return &bit7z::BitFormat::Xz;
    if (f == "wim" || f == "swm" || f == "esd") return &bit7z::BitFormat::Wim;
    if (f == "cab") return &bit7z::BitFormat::Cab;
    if (f == "arj") return &bit7z::BitFormat::Arj;
    if (f == "lzh" || f == "lha") return &bit7z::BitFormat::Lzh;
    if (f == "iso" || f == "img") return &bit7z::BitFormat::Iso;
    if (f == "zstd" || f == "zst" || f == "tzst") return &bit7z::BitFormat::Zstd;
    if (f == "z" || f == "taz") return &bit7z::BitFormat::Z;
    if (f == "cpio") return &bit7z::BitFormat::Cpio;
    if (f == "rpm") return &bit7z::BitFormat::Rpm;
    if (f == "deb" || f == "ar") return &bit7z::BitFormat::Deb;
    if (f == "chm" || f == "chw" || f == "chi") return &bit7z::BitFormat::Chm;
    if (f == "nsis") return &bit7z::BitFormat::Nsis;
    if (f == "xar" || f == "pkg") return &bit7z::BitFormat::Xar;
    if (f == "dmg") return &bit7z::BitFormat::Dmg;
    if (f == "hfs" || f == "hfsx") return &bit7z::BitFormat::Hfs;
    if (f == "apfs") return &bit7z::BitFormat::APFS;
    if (f == "squashfs" || f == "sqfs") return &bit7z::BitFormat::SquashFS;
    if (f == "cramfs") return &bit7z::BitFormat::CramFS;
    if (f == "udf") return &bit7z::BitFormat::Udf;
    if (f == "compound" || f == "msi" || f == "msp") return &bit7z::BitFormat::Compound;
    if (f == "vhd") return &bit7z::BitFormat::Vhd;
    if (f == "vhdx") return &bit7z::BitFormat::Vhdx;
    if (f == "vdi") return &bit7z::BitFormat::VDI;
    if (f == "vmdk") return &bit7z::BitFormat::VMDK;
    if (f == "qcow" || f == "qcow2") return &bit7z::BitFormat::QCow;
    if (f == "ext" || f == "ext2" || f == "ext3" || f == "ext4") return &bit7z::BitFormat::Ext;
    if (f == "fat" || f == "vfat") return &bit7z::BitFormat::Fat;
    if (f == "ntfs") return &bit7z::BitFormat::Ntfs;
    if (f == "mbr") return &bit7z::BitFormat::Mbr;
    if (f == "gpt") return &bit7z::BitFormat::GPT;
    if (f == "sparse") return &bit7z::BitFormat::Sparse;
    if (f == "pe" || f == "exe" || f == "dll" || f == "sys") return &bit7z::BitFormat::Pe;
    if (f == "elf" || f == "so") return &bit7z::BitFormat::Elf;
    if (f == "macho") return &bit7z::BitFormat::Macho;
    if (f == "swf" || f == "swfc") return &bit7z::BitFormat::Swf;
    if (f == "flv") return &bit7z::BitFormat::Flv;
    if (f == "mslz") return &bit7z::BitFormat::Mslz;
    if (f == "hxs") return &bit7z::BitFormat::Hxs;
    if (f == "ihex" || f == "hex") return &bit7z::BitFormat::IHex;
    if (f == "lzma") return &bit7z::BitFormat::Lzma;
    if (f == "lzma86") return &bit7z::BitFormat::Lzma86;
    if (f == "ppmd") return &bit7z::BitFormat::Ppmd;
    if (f == "split" || f == "001") return &bit7z::BitFormat::Split;
    if (f == "lvm") return &bit7z::BitFormat::LVM;
    if (f == "avb") return &bit7z::BitFormat::AVB;
    if (f == "lp") return &bit7z::BitFormat::LP;
    if (f == "uefic") return &bit7z::BitFormat::UEFIc;
    if (f == "uefis") return &bit7z::BitFormat::UEFIs;
    return &bit7z::BitFormat::SevenZip;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_decompressNativeWithCodePage(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jstring archive_path,
        jstring dest_dir,
        jstring password,
        jstring format_name,
        jint code_page,
        jobject on_progress) {
    (void)thiz;
    std::string libPathStr = jstringToString(env, lib_path);
    std::string archivePathStr = jstringToString(env, archive_path);
    std::string destDirStr = jstringToString(env, dest_dir);
    std::string passwordStr = jstringToString(env, password);
    std::string formatNameStr = jstringToString(env, format_name);

    LegacyEncoding::ScopedCodePage scopedCodePage(static_cast<uint32_t>(code_page));

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        // Fast header-only pre-scan for exact item count and uncompressed byte total
        // (eliminates 0% stall -> sudden jump on solid archives & archives with thousands of small files)
        uint64_t expectedItems = 0;
        uint64_t expectedBytes = 0;
        try {
            if (!passwordStr.empty()) {
                bit7z::BitArchiveReader metaReader{ *lib, archivePathStr, *format, passwordStr };
                expectedItems = metaReader.filesCount() > 0 ? metaReader.filesCount() : metaReader.itemsCount();
                expectedBytes = metaReader.size();
            } else {
                bit7z::BitArchiveReader metaReader{ *lib, archivePathStr, *format };
                expectedItems = metaReader.filesCount() > 0 ? metaReader.filesCount() : metaReader.itemsCount();
                expectedBytes = metaReader.size();
            }
        } catch (...) {
            // Encrypted-header archives or stream formats will fall back to SetTotal/FileCallback seamlessly
        }

        bit7z::BitFileExtractor extractor{ *lib, *format };
        extractor.setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        if (!passwordStr.empty()) {
            extractor.setPassword(passwordStr);
        }

        auto cbState = setupHandlerCallbacks(env, extractor, on_progress, "正在极速提取", expectedItems, expectedBytes);
        if (cbState) {
            std::string initMsg = expectedItems > 0
                ? ("高速原生引擎已就绪（共 " + std::to_string(expectedItems) + " 项）...")
                : "正在初始化高速原生 7-Zip 引擎...";
            emitCallbackProgress(cbState, 0.01, initMsg, true);
        }
        extractor.extract(archivePathStr, destDirStr);
        if (cbState) {
            emitCallbackProgress(cbState, 1.0, "解压完成", true);
        }
        return JNI_TRUE;
    } catch (const bit7z::BitException& ex) {
        LOGE("bit7z decompression exception: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (const std::exception& ex) {
        LOGE("Standard exception during decompression: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown exception during decompression");
        throwJavaException(env, "Unknown C++ exception during decompression");
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_compressNative(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jobjectArray source_paths,
        jstring dest_path,
        jstring password,
        jint level,
        jint dict_size,
        jboolean solid,
        jstring format_name,
        jlong volume_size,
        jstring method_algo,
        jobject on_progress) {
    (void)thiz;
    std::string libPathStr = jstringToString(env, lib_path);
    std::string destPathStr = jstringToString(env, dest_path);
    std::string passwordStr = jstringToString(env, password);
    std::string formatNameStr = jstringToString(env, format_name);
    std::string methodAlgoStr = jstringToString(env, method_algo);

    std::vector<std::string> inPaths;
    jsize len = env->GetArrayLength(source_paths);
    for (jsize i = 0; i < len; i++) {
        jstring element = static_cast<jstring>(env->GetObjectArrayElement(source_paths, i));
        if (element) {
            inPaths.push_back(jstringToString(env, element));
            env->DeleteLocalRef(element);
        }
    }

    try {
        auto lib = openBit7zLibrary(libPathStr);

        const bit7z::BitInOutFormat* format = &bit7z::BitFormat::SevenZip;
        if (formatNameStr == "7z") format = &bit7z::BitFormat::SevenZip;
        else if (formatNameStr == "zip") format = &bit7z::BitFormat::Zip;
        else if (formatNameStr == "tar") format = &bit7z::BitFormat::Tar;
        else if (formatNameStr == "gz" || formatNameStr == "gzip" || formatNameStr == "tar.gz" || formatNameStr == "tgz") format = &bit7z::BitFormat::GZip;
        else if (formatNameStr == "bz2" || formatNameStr == "bzip2" || formatNameStr == "tar.bz2" || formatNameStr == "tbz" || formatNameStr == "tbz2") format = &bit7z::BitFormat::BZip2;
        else if (formatNameStr == "xz" || formatNameStr == "tar.xz" || formatNameStr == "txz") format = &bit7z::BitFormat::Xz;
        else if (formatNameStr == "wim") format = &bit7z::BitFormat::Wim;

        bit7z::BitFileCompressor compressor{ *lib, *format };
        compressor.setOverwriteMode(bit7z::OverwriteMode::Overwrite);

        unsigned int threads = std::thread::hardware_concurrency();
        if (threads == 0) threads = 4;
        compressor.setThreadsCount(threads);

        if (!passwordStr.empty()) {
            if (format->hasFeature(bit7z::FormatFeatures::HeaderEncryption)) {
                compressor.setPassword(passwordStr, bit7z::EncryptionScope::DataAndHeaders);
            } else if (format->hasFeature(bit7z::FormatFeatures::Encryption)) {
                compressor.setPassword(passwordStr, bit7z::EncryptionScope::DataOnly);
            }
        }

        if (format->hasFeature(bit7z::FormatFeatures::CompressionLevel)) {
            int effectiveLevel = level;
            const bool isStreamFormat =
                (format == &bit7z::BitFormat::GZip || format == &bit7z::BitFormat::BZip2 || format == &bit7z::BitFormat::Xz);
            if (isStreamFormat && effectiveLevel <= 0) {
                effectiveLevel = 1;
            }
            bit7z::BitCompressionLevel compLevel = bit7z::BitCompressionLevel::Normal;
            switch (effectiveLevel) {
                case 0: compLevel = bit7z::BitCompressionLevel::None; break;
                case 1: case 2: compLevel = bit7z::BitCompressionLevel::Fastest; break;
                case 3: case 4: compLevel = bit7z::BitCompressionLevel::Fast; break;
                case 5: case 6: compLevel = bit7z::BitCompressionLevel::Normal; break;
                case 7: case 8: compLevel = bit7z::BitCompressionLevel::Max; break;
                case 9: compLevel = bit7z::BitCompressionLevel::Ultra; break;
                default: compLevel = bit7z::BitCompressionLevel::Normal; break;
            }
            compressor.setCompressionLevel(compLevel);
        }

        if (!methodAlgoStr.empty() && format->hasFeature(bit7z::FormatFeatures::MultipleMethods)) {
            bit7z::BitCompressionMethod method = bit7z::BitCompressionMethod::Lzma2;
            if (methodAlgoStr == "LZMA2" || methodAlgoStr == "lzma2") method = bit7z::BitCompressionMethod::Lzma2;
            else if (methodAlgoStr == "LZMA" || methodAlgoStr == "lzma") method = bit7z::BitCompressionMethod::Lzma;
            else if (methodAlgoStr == "PPMd" || methodAlgoStr == "ppmd") method = bit7z::BitCompressionMethod::Ppmd;
            else if (methodAlgoStr == "BZip2" || methodAlgoStr == "bzip2") method = bit7z::BitCompressionMethod::BZip2;
            else if (methodAlgoStr == "Deflate" || methodAlgoStr == "deflate") method = bit7z::BitCompressionMethod::Deflate;
            else if (methodAlgoStr == "Copy" || methodAlgoStr == "copy" || methodAlgoStr == "Store" || methodAlgoStr == "store") method = bit7z::BitCompressionMethod::Copy;
            try {
                compressor.setCompressionMethod(method);
            } catch (...) {}
        }

        if (dict_size > 0 && formatNameStr == "7z") {
            compressor.setDictionarySize(static_cast<uint32_t>(dict_size));
        }

        if (format->hasFeature(bit7z::FormatFeatures::SolidArchive)) {
            compressor.setSolidMode(solid != JNI_FALSE);
        }

        if (volume_size > 0) {
            compressor.setVolumeSize(static_cast<uint64_t>(volume_size));
        }

        // Fast input pre-count for smooth compression progress across many small files
        uint64_t expectedItems = 0;
        uint64_t expectedBytes = 0;
        try {
            for (const auto& pStr : inPaths) {
                std::error_code ec;
                std::filesystem::path fp = std::filesystem::u8path(pStr);
                if (std::filesystem::is_regular_file(fp, ec)) {
                    expectedItems++;
                    expectedBytes += static_cast<uint64_t>(std::filesystem::file_size(fp, ec));
                } else if (std::filesystem::is_directory(fp, ec)) {
                    for (const auto& entry : std::filesystem::recursive_directory_iterator(
                            fp, std::filesystem::directory_options::skip_permission_denied, ec)) {
                        if (entry.is_regular_file(ec)) {
                            expectedItems++;
                            expectedBytes += static_cast<uint64_t>(entry.file_size(ec));
                        }
                        if (expectedItems >= 200000) break;
                    }
                }
            }
        } catch (...) {}

        auto cbState = setupHandlerCallbacks(env, compressor, on_progress, "正在多线程压缩", expectedItems, expectedBytes);
        if (cbState) {
            std::string initMsg = expectedItems > 0
                ? ("启动 " + std::to_string(threads) + " 线程高速压缩（共 " + std::to_string(expectedItems) + " 个文件）...")
                : ("启动 " + std::to_string(threads) + " 线程高速原生压缩...");
            emitCallbackProgress(cbState, 0.01, initMsg, true);
        }
        compressor.compress(inPaths, destPathStr);
        if (cbState) {
            emitCallbackProgress(cbState, 1.0, "压缩完成", true);
        }
        return JNI_TRUE;
    } catch (const bit7z::BitException& ex) {
        LOGE("bit7z compression exception: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (const std::exception& ex) {
        LOGE("Standard exception during compression: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown exception during compression");
        throwJavaException(env, "Unknown C++ exception during compression");
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jobject JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_listArchiveEntriesNativeWithCodePage(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jstring archive_path,
        jstring password,
        jstring format_name,
        jint code_page) {
    (void)thiz;
    std::string libPathStr = jstringToString(env, lib_path);
    std::string archivePathStr = jstringToString(env, archive_path);
    std::string passwordStr = jstringToString(env, password);
    std::string formatNameStr = jstringToString(env, format_name);

    LegacyEncoding::ScopedCodePage scopedCodePage(static_cast<uint32_t>(code_page));

    jclass listClass = env->FindClass("java/util/ArrayList");
    jmethodID listInit = env->GetMethodID(listClass, "<init>", "()V");
    jobject listObj = env->NewObject(listClass, listInit);
    jmethodID listAdd = env->GetMethodID(listClass, "add", "(Ljava/lang/Object;)Z");

    jclass entryClass = env->FindClass("com/angitq/toolbox/core/archive/ArchivePreviewEntry");
    if (!entryClass) {
        LOGE("Could not find ArchivePreviewEntry class");
        return listObj;
    }
    jmethodID entryInit = env->GetMethodID(entryClass, "<init>", "(Ljava/lang/String;JZ)V");
    if (!entryInit) {
        LOGE("Could not find ArchivePreviewEntry constructor");
        return listObj;
    }

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        std::vector<bit7z::BitArchiveItemInfo> items;
        if (!passwordStr.empty()) {
            bit7z::BitArchiveReader pReader{ *lib, archivePathStr, *format, passwordStr };
            items = pReader.items();
        } else {
            bit7z::BitArchiveReader reader{ *lib, archivePathStr, *format };
            items = reader.items();
        }

        for (const auto& item : items) {
            std::string itemPath = item.path();
            jstring nameJStr = safeStringToJstring(env, itemPath);
            jlong sizeLong = static_cast<jlong>(item.size());
            jboolean isDir = item.isDir() ? JNI_TRUE : JNI_FALSE;

            jobject entryObj = env->NewObject(entryClass, entryInit, nameJStr, sizeLong, isDir);
            env->CallBooleanMethod(listObj, listAdd, entryObj);
            env->DeleteLocalRef(nameJStr);
            env->DeleteLocalRef(entryObj);
        }
    } catch (const bit7z::BitException& ex) {
        LOGE("bit7z preview exception: %s", ex.what());
    } catch (const std::exception& ex) {
        LOGE("Standard exception during preview: %s", ex.what());
    } catch (...) {
        LOGE("Unknown exception during preview");
    }

    return listObj;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_is7zEncryptedNative(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jstring archive_path,
        jstring format_name) {
    (void)thiz;
    std::string libPathStr = jstringToString(env, lib_path);
    std::string archivePathStr = jstringToString(env, archive_path);
    std::string formatNameStr = jstringToString(env, format_name);

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        bool isEnc = bit7z::BitArchiveReader::isEncrypted(*lib, archivePathStr, *format) ||
                     bit7z::BitArchiveReader::isHeaderEncrypted(*lib, archivePathStr, *format);
        return isEnc ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

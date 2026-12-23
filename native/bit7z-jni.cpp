#include <jni.h>
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#endif
#include <string>
#include <vector>
#include <memory>
#include <chrono>
#include <thread>
#include <mutex>
#include <atomic>
#include <algorithm>
#include <filesystem>
#include <streambuf>
#include <istream>
#include <climits>
#include <cmath>
#include <cctype>
#include <cstdio>
#include <cstring>
#include "bit7zlibrary.hpp"
#include "bitfileextractor.hpp"
#include "bitstreamextractor.hpp"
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
    std::atomic<bool> cancelled{false};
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
                    if (threadEnv->ExceptionCheck()) {
                        state->cancelled.store(true);
                        threadEnv->ExceptionClear();
                    }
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
        return !state->cancelled.load();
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

        // Parse optional encryption hint appended to methodAlgoStr (e.g. "Deflate|AES256", "Copy|ZipCrypto").
        std::string parsedMethod = methodAlgoStr;
        std::string parsedZipEnc;
        const size_t pipePos = methodAlgoStr.find('|');
        if (pipePos != std::string::npos) {
            parsedMethod = methodAlgoStr.substr(0, pipePos);
            parsedZipEnc = methodAlgoStr.substr(pipePos + 1);
        }

        unsigned int hwThreads = std::thread::hardware_concurrency();
        if (hwThreads == 0) hwThreads = 4;
        // On Windows x64 / ARM64 desktops (incl. Snapdragon X 12-core & Intel Hybrid P+E), cap heavy
        // block-parallel LZMA2 codecs to 12 threads (avoiding excessive RAM & small-core stalls) and
        // lightweight Deflate/BZip2/WIM codecs to 16 threads.
        const bool isHeavyLzmaFormat =
            (format == &bit7z::BitFormat::SevenZip || format == &bit7z::BitFormat::Xz);
        const unsigned int maxThreads = isHeavyLzmaFormat ? 12u : 16u;
        const unsigned int threads = (std::min)(hwThreads, maxThreads);
        compressor.setThreadsCount(threads);

        if (!passwordStr.empty()) {
            if (format->hasFeature(bit7z::FormatFeatures::HeaderEncryption)) {
                compressor.setPassword(passwordStr, bit7z::EncryptionScope::DataAndHeaders);
            } else if (format->hasFeature(bit7z::FormatFeatures::Encryption)) {
                compressor.setPassword(passwordStr, bit7z::EncryptionScope::DataOnly);
            }
            if (format == &bit7z::BitFormat::Zip) {
                // Use hardware-accelerated AES-256 (AES-NI on x64 / ARMv8 Crypto on ARM64) by default.
                if (parsedZipEnc == "STANDARD" || parsedZipEnc == "ZipCrypto" || parsedZipEnc == "zipcrypto") {
                    compressor.setFormatProperty(L"em", L"ZipCrypto");
                } else if (parsedZipEnc == "AES-128" || parsedZipEnc == "AES128") {
                    compressor.setFormatProperty(L"em", L"AES128");
                } else {
                    compressor.setFormatProperty(L"em", L"AES256");
                }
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

        if (!parsedMethod.empty() && format->hasFeature(bit7z::FormatFeatures::MultipleMethods)) {
            bit7z::BitCompressionMethod method = bit7z::BitCompressionMethod::Lzma2;
            if (parsedMethod == "LZMA2" || parsedMethod == "lzma2") method = bit7z::BitCompressionMethod::Lzma2;
            else if (parsedMethod == "LZMA" || parsedMethod == "lzma") method = bit7z::BitCompressionMethod::Lzma;
            else if (parsedMethod == "PPMd" || parsedMethod == "ppmd") method = bit7z::BitCompressionMethod::Ppmd;
            else if (parsedMethod == "BZip2" || parsedMethod == "bzip2") method = bit7z::BitCompressionMethod::BZip2;
            else if (parsedMethod == "Deflate" || parsedMethod == "deflate") method = bit7z::BitCompressionMethod::Deflate;
            else if (parsedMethod == "Copy" || parsedMethod == "copy" || parsedMethod == "Store" || parsedMethod == "store") method = bit7z::BitCompressionMethod::Copy;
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
namespace {

static std::vector<std::string> jstringArrayToVector(JNIEnv* env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    jsize len = env->GetArrayLength(arr);
    out.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        jstring item = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(jstringToString(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return out;
}

#ifdef _WIN32
static std::wstring utf8ToWinWidePath(const std::string& utf8) {
    if (utf8.empty()) return std::wstring();
    int needed = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
    if (needed <= 0) return std::wstring();
    std::wstring wide(static_cast<size_t>(needed), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), &wide[0], needed);
    for (wchar_t& ch : wide) {
        if (ch == L'/') ch = L'\\';
    }
    if (wide.size() >= 248 && wide.rfind(L"\\\\?\\", 0) != 0) {
        if (wide.rfind(L"\\\\", 0) == 0) {
            wide = L"\\\\?\\UNC\\" + wide.substr(2);
        } else {
            wide = L"\\\\?\\" + wide;
        }
    }
    return wide;
}
#endif

/**
 * Zero-copy 64-bit seekable std::streambuf presenting multiple split volume files
 * (.7z.001/.7z.002/..., renamed/obfuscated splits, or raw byte-sliced .zip.001/...)
 * as a single contiguous std::istream without creating any multi-GB temporary merged file.
 */
class MultiVolumeStreamBuf final : public std::streambuf {
public:
    explicit MultiVolumeStreamBuf(const std::vector<std::string>& partPaths)
        : mBuffer(BUF_SIZE) {
        openVolumes(partPaths);
    }

    ~MultiVolumeStreamBuf() override {
        closeAll();
    }

    MultiVolumeStreamBuf(const MultiVolumeStreamBuf&) = delete;
    MultiVolumeStreamBuf& operator=(const MultiVolumeStreamBuf&) = delete;

    bool isOpen() const { return !mVolumes.empty() && mTotalSize > 0; }
    uint64_t totalSize() const { return mTotalSize; }

protected:
    int_type underflow() override {
        if (gptr() < egptr()) {
            return traits_type::to_int_type(*gptr());
        }
        if (mCurrentPos >= mTotalSize) {
            return traits_type::eof();
        }

        size_t totalRead = 0;
        while (totalRead < BUF_SIZE && mCurrentPos < mTotalSize) {
            size_t volIdx = findVolumeIndex(mCurrentPos);
            if (volIdx >= mVolumes.size()) break;

            Volume& vol = mVolumes[volIdx];
            uint64_t volOffset = mCurrentPos - vol.startOffset;
            uint64_t volAvail = vol.size - volOffset;
            size_t toRead = static_cast<size_t>((std::min)(
                static_cast<uint64_t>(BUF_SIZE - totalRead),
                volAvail
            ));

            if (!ensureVolumeOpen(volIdx)) {
                break;
            }

            size_t got = readFromVolume(vol, volOffset, mBuffer.data() + totalRead, toRead);
            if (got == 0) {
                break;
            }
            totalRead += got;
            mCurrentPos += got;
        }

        if (totalRead == 0) {
            return traits_type::eof();
        }
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data() + totalRead);
        return traits_type::to_int_type(*gptr());
    }

    pos_type seekoff(off_type off, std::ios_base::seekdir dir, std::ios_base::openmode which) override {
        if (!(which & std::ios_base::in)) {
            return pos_type(off_type(-1));
        }

        int64_t curLogicalPos = static_cast<int64_t>(mCurrentPos) - static_cast<int64_t>(egptr() - gptr());
        int64_t target = 0;
        if (dir == std::ios_base::beg) {
            target = static_cast<int64_t>(off);
        } else if (dir == std::ios_base::cur) {
            target = curLogicalPos + static_cast<int64_t>(off);
        } else if (dir == std::ios_base::end) {
            target = static_cast<int64_t>(mTotalSize) + static_cast<int64_t>(off);
        } else {
            return pos_type(off_type(-1));
        }

        if (target < 0 || static_cast<uint64_t>(target) > mTotalSize) {
            return pos_type(off_type(-1));
        }

        const int64_t bufStart = static_cast<int64_t>(mCurrentPos) - static_cast<int64_t>(egptr() - eback());
        const int64_t bufEnd = static_cast<int64_t>(mCurrentPos);
        if (eback() != nullptr && target >= bufStart && target <= bufEnd) {
            setg(eback(), eback() + (target - bufStart), egptr());
            return pos_type(static_cast<off_type>(target));
        }

        mCurrentPos = static_cast<uint64_t>(target);
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data());
        return pos_type(static_cast<off_type>(target));
    }

    pos_type seekpos(pos_type pos, std::ios_base::openmode which) override {
        return seekoff(static_cast<off_type>(pos), std::ios_base::beg, which);
    }

    std::streamsize xsgetn(char* dest, std::streamsize count) override {
        if (count <= 0) return 0;
        std::streamsize copied = 0;

        std::streamsize avail = egptr() - gptr();
        if (avail > 0) {
            std::streamsize take = (std::min)(avail, count);
            std::memcpy(dest, gptr(), static_cast<size_t>(take));
            gbump(static_cast<int>(take));
            copied += take;
            if (copied == count) return copied;
        }

        while (copied < count && mCurrentPos < mTotalSize) {
            std::streamsize remaining = count - copied;
            if (remaining < static_cast<std::streamsize>(BUF_SIZE)) {
                if (underflow() == traits_type::eof()) break;
                std::streamsize bufAvail = egptr() - gptr();
                std::streamsize take = (std::min)(bufAvail, remaining);
                std::memcpy(dest + copied, gptr(), static_cast<size_t>(take));
                gbump(static_cast<int>(take));
                copied += take;
                break;
            }

            size_t volIdx = findVolumeIndex(mCurrentPos);
            if (volIdx >= mVolumes.size()) break;
            Volume& vol = mVolumes[volIdx];
            uint64_t volOffset = mCurrentPos - vol.startOffset;
            uint64_t volAvail = vol.size - volOffset;
            size_t toRead = static_cast<size_t>((std::min)(
                static_cast<uint64_t>(remaining),
                (std::min)(volAvail, static_cast<uint64_t>(4ULL * 1024ULL * 1024ULL))
            ));

            if (!ensureVolumeOpen(volIdx)) break;
            size_t got = readFromVolume(vol, volOffset, dest + copied, toRead);
            if (got == 0) break;
            copied += static_cast<std::streamsize>(got);
            mCurrentPos += got;
        }
        return copied;
    }

private:
    static constexpr size_t BUF_SIZE = 1024 * 1024;
    static constexpr size_t MAX_OPEN_HANDLES = 8;

    struct Volume {
        std::string path;
        uint64_t startOffset = 0;
        uint64_t size = 0;
#ifdef _WIN32
        HANDLE handle = INVALID_HANDLE_VALUE;
#else
        int fd = -1;
#endif
        uint64_t lastUsedTick = 0;
    };

    std::vector<Volume> mVolumes;
    uint64_t mTotalSize = 0;
    uint64_t mCurrentPos = 0;
    uint64_t mTick = 0;
    size_t mOpenCount = 0;
    std::vector<char> mBuffer;

    static bool isVolumeHandleOpen(const Volume& v) {
#ifdef _WIN32
        return v.handle != INVALID_HANDLE_VALUE;
#else
        return v.fd >= 0;
#endif
    }

    static void closeVolumeHandle(Volume& v) {
#ifdef _WIN32
        if (v.handle != INVALID_HANDLE_VALUE) {
            CloseHandle(v.handle);
            v.handle = INVALID_HANDLE_VALUE;
        }
#else
        if (v.fd >= 0) {
            ::close(v.fd);
            v.fd = -1;
        }
#endif
    }

    static size_t readFromVolume(Volume& vol, uint64_t offset, char* outBuf, size_t toRead) {
#ifdef _WIN32
        LARGE_INTEGER li;
        li.QuadPart = static_cast<LONGLONG>(offset);
        if (!SetFilePointerEx(vol.handle, li, nullptr, FILE_BEGIN)) {
            return 0;
        }
        size_t totalGot = 0;
        while (totalGot < toRead) {
            DWORD chunk = static_cast<DWORD>((std::min)(
                static_cast<size_t>(toRead - totalGot),
                static_cast<size_t>(16 * 1024 * 1024)
            ));
            DWORD bytesRead = 0;
            if (!ReadFile(vol.handle, outBuf + totalGot, chunk, &bytesRead, nullptr) || bytesRead == 0) {
                break;
            }
            totalGot += static_cast<size_t>(bytesRead);
        }
        return totalGot;
#else
        ssize_t n = ::pread(vol.fd, outBuf, toRead, static_cast<off_t>(offset));
        return n > 0 ? static_cast<size_t>(n) : 0;
#endif
    }

    void openVolumes(const std::vector<std::string>& partPaths) {
        uint64_t offset = 0;
        for (const auto& path : partPaths) {
            uint64_t fileSize = 0;
#ifdef _WIN32
            std::wstring wpath = utf8ToWinWidePath(path);
            if (wpath.empty()) {
                closeAll();
                mVolumes.clear();
                mTotalSize = 0;
                return;
            }
            WIN32_FILE_ATTRIBUTE_DATA fad{};
            if (!GetFileAttributesExW(wpath.c_str(), GetFileExInfoStandard, &fad) ||
                (fad.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
                closeAll();
                mVolumes.clear();
                mTotalSize = 0;
                return;
            }
            LARGE_INTEGER liSize;
            liSize.LowPart = fad.nFileSizeLow;
            liSize.HighPart = static_cast<LONG>(fad.nFileSizeHigh);
            if (liSize.QuadPart <= 0) continue;
            fileSize = static_cast<uint64_t>(liSize.QuadPart);
#else
            struct stat st{};
            if (::stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) {
                closeAll();
                mVolumes.clear();
                mTotalSize = 0;
                return;
            }
            if (st.st_size <= 0) continue;
            fileSize = static_cast<uint64_t>(st.st_size);
#endif
            Volume v;
            v.path = path;
            v.startOffset = offset;
            v.size = fileSize;
            offset += v.size;
            mVolumes.push_back(std::move(v));
        }
        mTotalSize = offset;
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data());
    }

    void closeAll() {
        for (auto& v : mVolumes) {
            closeVolumeHandle(v);
        }
        mOpenCount = 0;
    }

    size_t findVolumeIndex(uint64_t pos) const {
        size_t lo = 0;
        size_t hi = mVolumes.size();
        while (lo < hi) {
            size_t mid = lo + (hi - lo) / 2;
            const Volume& v = mVolumes[mid];
            if (pos < v.startOffset) {
                hi = mid;
            } else if (pos >= v.startOffset + v.size) {
                lo = mid + 1;
            } else {
                return mid;
            }
        }
        return mVolumes.size();
    }

    bool ensureVolumeOpen(size_t idx) {
        Volume& v = mVolumes[idx];
        if (isVolumeHandleOpen(v)) {
            v.lastUsedTick = ++mTick;
            return true;
        }
        if (mOpenCount >= MAX_OPEN_HANDLES) {
            size_t victim = SIZE_MAX;
            uint64_t oldest = UINT64_MAX;
            for (size_t i = 0; i < mVolumes.size(); ++i) {
                if (isVolumeHandleOpen(mVolumes[i]) && mVolumes[i].lastUsedTick < oldest) {
                    oldest = mVolumes[i].lastUsedTick;
                    victim = i;
                }
            }
            if (victim != SIZE_MAX) {
                closeVolumeHandle(mVolumes[victim]);
                if (mOpenCount > 0) mOpenCount--;
            }
        }
#ifdef _WIN32
        std::wstring wpath = utf8ToWinWidePath(v.path);
        HANDLE h = CreateFileW(
            wpath.c_str(),
            GENERIC_READ,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            nullptr,
            OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL | FILE_FLAG_SEQUENTIAL_SCAN,
            nullptr
        );
        if (h == INVALID_HANDLE_VALUE) {
            LOGE("MultiVolumeStreamBuf: CreateFileW failed for %s (err=%lu)", v.path.c_str(), GetLastError());
            return false;
        }
        v.handle = h;
#else
        int fd = ::open(v.path.c_str(), O_RDONLY);
        if (fd < 0) {
            LOGE("MultiVolumeStreamBuf: failed to open %s", v.path.c_str());
            return false;
        }
        v.fd = fd;
#endif
        v.lastUsedTick = ++mTick;
        mOpenCount++;
        return true;
    }
};

class MultiVolumeIStream final : public std::istream {
public:
    explicit MultiVolumeIStream(const std::vector<std::string>& partPaths)
        : std::istream(&mBuf), mBuf(partPaths) {}

    bool isOpen() const { return mBuf.isOpen(); }
    uint64_t totalSize() const { return mBuf.totalSize(); }

private:
    MultiVolumeStreamBuf mBuf;
};

static bool isPasswordRelatedErrorMessage(const std::string& rawMsg) {
    std::string msg = rawMsg;
    std::transform(msg.begin(), msg.end(), msg.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return msg.find("wrong password") != std::string::npos ||
        msg.find("password") != std::string::npos ||
        msg.find("encrypted") != std::string::npos ||
        msg.find("header error") != std::string::npos ||
        msg.find("empty password") != std::string::npos ||
        msg.find("data error in encrypted") != std::string::npos ||
        msg.find("crc failed in encrypted") != std::string::npos;
}

static bool isStoreOnlyMethod(const std::string& methodProp) {
    if (methodProp.empty()) return false;
    std::string lower = methodProp;
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    const bool hasCompressor =
        lower.find("lzma") != std::string::npos ||
        lower.find("deflate") != std::string::npos ||
        lower.find("bzip") != std::string::npos ||
        lower.find("ppmd") != std::string::npos ||
        lower.find("zstd") != std::string::npos ||
        lower.find("brotli") != std::string::npos;
    return !hasCompressor && (lower.find("aes") != std::string::npos || lower.find("copy") != std::string::npos || lower.find("store") != std::string::npos);
}

static jint verifyArchivePasswordStream(
    const bit7z::Bit7zLibrary& lib,
    MultiVolumeIStream& mvStream,
    const bit7z::BitInFormat& format,
    const std::string& passwordStr
) {
    try {
        std::unique_ptr<bit7z::BitArchiveReader> reader;
        try {
            if (!passwordStr.empty()) {
                reader = std::make_unique<bit7z::BitArchiveReader>(lib, mvStream, format, passwordStr);
            } else {
                reader = std::make_unique<bit7z::BitArchiveReader>(lib, mvStream, format);
            }
        } catch (const bit7z::BitException& ex) {
            if (isPasswordRelatedErrorMessage(ex.what()) ||
                isPasswordRelatedErrorMessage(ex.code().message())) {
                return passwordStr.empty() ? 2 : 1;
            }
            mvStream.clear();
            mvStream.seekg(0, std::ios::beg);
            if (bit7z::BitArchiveReader::isHeaderEncrypted(lib, mvStream, format)) {
                return passwordStr.empty() ? 2 : 1;
            }
            return -1;
        }

        const auto items = reader->items();
        const bool isSolid = reader->isSolid();
        bool anyEncrypted = false;
        int64_t targetIdx = -1;
        uint64_t targetSize = UINT64_MAX;
        bool targetStoreOnly = false;

        for (const auto& item : items) {
            if (item.isDir()) continue;
            if (!item.isEncrypted()) continue;
            anyEncrypted = true;
            const uint64_t sz = item.size();
            if (sz == 0) continue;

            if (isSolid) {
                targetIdx = static_cast<int64_t>(item.index());
                targetSize = sz;
                try {
                    targetStoreOnly = isStoreOnlyMethod(item.itemProperty(bit7z::BitProperty::Method).toString());
                } catch (...) {
                    targetStoreOnly = false;
                }
                break;
            } else if (sz < targetSize) {
                targetIdx = static_cast<int64_t>(item.index());
                targetSize = sz;
                try {
                    targetStoreOnly = isStoreOnlyMethod(item.itemProperty(bit7z::BitProperty::Method).toString());
                } catch (...) {
                    targetStoreOnly = false;
                }
            }
        }

        if (!anyEncrypted) {
            return 0;
        }
        if (passwordStr.empty()) {
            return 2;
        }
        if (targetIdx < 0) {
            return 0;
        }

        const uint64_t earlyStopBytes = targetStoreOnly
            ? (64ULL * 1024ULL * 1024ULL)
            : (2ULL * 1024ULL * 1024ULL);
        bool abortedEarly = false;

        reader->setProgressCallback([&abortedEarly, earlyStopBytes](uint64_t processed) -> bool {
            if (processed >= earlyStopBytes) {
                abortedEarly = true;
                return false;
            }
            return true;
        });

        try {
            reader->testItem(static_cast<uint32_t>(targetIdx));
            return 0;
        } catch (const bit7z::BitException& ex) {
            if (abortedEarly) {
                return 0;
            }
            if (isPasswordRelatedErrorMessage(ex.what()) ||
                isPasswordRelatedErrorMessage(ex.code().message())) {
                return 1;
            }
            std::string msg = ex.what();
            std::transform(msg.begin(), msg.end(), msg.begin(), [](unsigned char c) {
                return static_cast<char>(std::tolower(c));
            });
            if (msg.find("data error") != std::string::npos || msg.find("crc") != std::string::npos) {
                return 1;
            }
            return -1;
        }
    } catch (...) {
        return -1;
    }
}

} // namespace

extern "C"
JNIEXPORT jint JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_verifyArchivePasswordMultiVolumeNative(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jobjectArray part_paths,
        jstring password,
        jstring format_name,
        jint code_page) {
    (void)thiz;
    const std::string libPathStr = jstringToString(env, lib_path);
    const std::vector<std::string> parts = jstringArrayToVector(env, part_paths);
    const std::string passwordStr = jstringToString(env, password);
    const std::string formatNameStr = jstringToString(env, format_name);

    if (parts.empty()) return -1;

    LegacyEncoding::ScopedCodePage scopedCodePage(static_cast<uint32_t>(code_page));

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        MultiVolumeIStream mvStream(parts);
        if (!mvStream.isOpen()) {
            return -1;
        }
        return verifyArchivePasswordStream(*lib, mvStream, *format, passwordStr);
    } catch (...) {
        return -1;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_decompressMultiVolumeNativeWithCodePage(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jobjectArray part_paths,
        jstring dest_dir,
        jstring password,
        jstring format_name,
        jint code_page,
        jobject on_progress) {
    (void)thiz;
    const std::string libPathStr = jstringToString(env, lib_path);
    const std::vector<std::string> parts = jstringArrayToVector(env, part_paths);
    const std::string destDirStr = jstringToString(env, dest_dir);
    const std::string passwordStr = jstringToString(env, password);
    const std::string formatNameStr = jstringToString(env, format_name);

    if (parts.empty()) {
        throwJavaException(env, "No archive volume parts provided");
        return JNI_FALSE;
    }

    LegacyEncoding::ScopedCodePage scopedCodePage(static_cast<uint32_t>(code_page));

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        MultiVolumeIStream mvStream(parts);
        if (!mvStream.isOpen()) {
            throwJavaException(env, "Cannot open split archive volume files");
            return JNI_FALSE;
        }

        uint64_t expectedItems = 0;
        uint64_t expectedBytes = 0;
        try {
            if (!passwordStr.empty()) {
                bit7z::BitArchiveReader metaReader{ *lib, mvStream, *format, passwordStr };
                expectedItems = metaReader.filesCount() > 0 ? metaReader.filesCount() : metaReader.itemsCount();
                expectedBytes = metaReader.size();
            } else {
                bit7z::BitArchiveReader metaReader{ *lib, mvStream, *format };
                expectedItems = metaReader.filesCount() > 0 ? metaReader.filesCount() : metaReader.itemsCount();
                expectedBytes = metaReader.size();
            }
        } catch (const bit7z::BitException& ex) {
            if (isPasswordRelatedErrorMessage(ex.what()) ||
                isPasswordRelatedErrorMessage(ex.code().message())) {
                throwJavaException(env, passwordStr.empty() ? "需要密码 (Encrypted archive header)" : "密码错误 (Wrong password)");
                return JNI_FALSE;
            }
        } catch (...) {
        }

        mvStream.clear();
        mvStream.seekg(0, std::ios::beg);

        bit7z::BitStreamExtractor extractor{ *lib, *format };
        extractor.setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        if (!passwordStr.empty()) {
            extractor.setPassword(passwordStr);
        }

        auto cbState = setupHandlerCallbacks(env, extractor, on_progress, "正在零拷贝极速解压分卷", expectedItems, expectedBytes);
        if (cbState) {
            std::string initMsg = expectedItems > 0
                ? ("零拷贝分卷直读已就绪（共 " + std::to_string(parts.size()) + " 个分卷 / " + std::to_string(expectedItems) + " 项）...")
                : ("零拷贝分卷直读已就绪（共 " + std::to_string(parts.size()) + " 个分卷）...");
            emitCallbackProgress(cbState, 0.01, initMsg, true);
        }

        extractor.extract(mvStream, destDirStr);
        if (cbState && !cbState->cancelled.load()) {
            emitCallbackProgress(cbState, 1.0, "解压完成", true);
        }
        return JNI_TRUE;
    } catch (const bit7z::BitException& ex) {
        LOGE("bit7z multi-volume extraction exception: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (const std::exception& ex) {
        LOGE("Standard exception during multi-volume extraction: %s", ex.what());
        throwJavaException(env, ex.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown exception during multi-volume extraction");
        throwJavaException(env, "Unknown C++ exception during multi-volume extraction");
        return JNI_FALSE;
    }
}

extern "C"
JNIEXPORT jobject JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_listArchiveEntriesMultiVolumeNativeWithCodePage(
        JNIEnv *env, jobject thiz,
        jstring lib_path,
        jobjectArray part_paths,
        jstring password,
        jstring format_name,
        jint code_page) {
    (void)thiz;
    const std::string libPathStr = jstringToString(env, lib_path);
    const std::vector<std::string> parts = jstringArrayToVector(env, part_paths);
    const std::string passwordStr = jstringToString(env, password);
    const std::string formatNameStr = jstringToString(env, format_name);

    LegacyEncoding::ScopedCodePage scopedCodePage(static_cast<uint32_t>(code_page));

    jclass listClass = env->FindClass("java/util/ArrayList");
    jmethodID listInit = env->GetMethodID(listClass, "<init>", "()V");
    jobject listObj = env->NewObject(listClass, listInit);
    jmethodID listAdd = env->GetMethodID(listClass, "add", "(Ljava/lang/Object;)Z");

    if (parts.empty()) return listObj;

    jclass entryClass = env->FindClass("com/angitq/toolbox/core/archive/ArchivePreviewEntry");
    if (!entryClass) return listObj;
    jmethodID entryInit = env->GetMethodID(entryClass, "<init>", "(Ljava/lang/String;JZ)V");
    if (!entryInit) return listObj;

    try {
        auto lib = openBit7zLibrary(libPathStr);
        const bit7z::BitInFormat* format = resolveBitInFormat(formatNameStr);

        MultiVolumeIStream mvStream(parts);
        if (!mvStream.isOpen()) return listObj;

        std::vector<bit7z::BitArchiveItemInfo> items;
        if (!passwordStr.empty()) {
            bit7z::BitArchiveReader pReader{ *lib, mvStream, *format, passwordStr };
            items = pReader.items();
        } else {
            bit7z::BitArchiveReader reader{ *lib, mvStream, *format };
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
        LOGE("bit7z multi-volume preview exception: %s", ex.what());
    } catch (...) {
        LOGE("Unknown exception during multi-volume preview");
    }

    return listObj;
}

#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <chrono>
#include <cwchar>
#include <cstring>
#include <cctype>
#include <cstdio>
#include <cstdarg>
#include <filesystem>
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif
#include "unrar/dll.hpp"
#include "unrar/version.hpp"

namespace fs = std::filesystem;

static void nativeLog(const char *level, const char *fmt, ...) {
    va_list args;
    va_start(args, fmt);
    fprintf(stderr, "[UnrarJNI/%s] ", level);
    vfprintf(stderr, fmt, args);
    fprintf(stderr, "\n");
    va_end(args);
}

#define LOGD(...) nativeLog("D", __VA_ARGS__)
#define LOGE(...) nativeLog("E", __VA_ARGS__)

static std::wstring jstringToWstring(JNIEnv *env, jstring jstr) {
    if (!jstr) return L"";
    jsize len = env->GetStringLength(jstr);
    const jchar *chars = env->GetStringChars(jstr, nullptr);
    std::wstring result;
    result.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        result.push_back(static_cast<wchar_t>(chars[i]));
    }
    env->ReleaseStringChars(jstr, chars);
    return result;
}

static jstring wstringToJstring(JNIEnv *env, const std::wstring &wstr) {
    std::vector<jchar> jchars;
    jchars.reserve(wstr.size() * 2);
    for (wchar_t c : wstr) {
        uint32_t val = static_cast<uint32_t>(c);
        if (val > 0xFFFF) {
            uint32_t cp = val - 0x10000;
            jchars.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            jchars.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            jchars.push_back(static_cast<jchar>(val));
        }
    }
    return env->NewString(jchars.data(), static_cast<jsize>(jchars.size()));
}

static bool fileExistsW(const std::wstring &wpath) {
    std::error_code ec;
    return fs::is_regular_file(fs::path(wpath), ec);
}

static std::wstring toLowerW(const std::wstring &s) {
    std::wstring out = s;
    for (auto &c : out) {
        if (c >= L'A' && c <= L'Z') {
            c = static_cast<wchar_t>(c - L'A' + L'a');
        }
    }
    return out;
}

static uint64_t calculateTotalArchiveSizeW(const std::wstring &mainPathW) {
    std::error_code ec;
    fs::path mainPath(mainPathW);
    if (!fs::is_regular_file(mainPath, ec)) return 0;

    uint64_t totalSize = fs::file_size(mainPath, ec);
    if (ec) totalSize = 0;

    fs::path parentDir = mainPath.parent_path();
    if (parentDir.empty()) parentDir = L".";
    std::wstring mainName = mainPath.filename().wstring();

    for (const auto &entry : fs::directory_iterator(parentDir, ec)) {
        if (ec) break;
        if (!entry.is_regular_file(ec)) continue;
        std::wstring eName = entry.path().filename().wstring();
        if (eName == mainName) continue;
        std::wstring eLower = toLowerW(eName);

        bool isSiblingVol = false;
        if (eLower.find(L".part") != std::wstring::npos && eLower.find(L".rar") != std::wstring::npos) {
            isSiblingVol = true;
        } else if (eLower.find(L".r") != std::wstring::npos) {
            isSiblingVol = true;
        }
        if (isSiblingVol) {
            auto sz = entry.file_size(ec);
            if (!ec) totalSize += sz;
        }
    }
    return totalSize;
}

static bool resolveNextVolumePath(wchar_t *volBuf, size_t maxLen) {
    if (!volBuf || !*volBuf) return false;
    std::wstring suggested(volBuf);
    if (fileExistsW(suggested)) {
        return true;
    }
    std::error_code ec;
    fs::path p(suggested);
    fs::path dir = p.parent_path();
    if (dir.empty()) dir = L".";
    std::wstring targetLower = toLowerW(p.filename().wstring());

    for (const auto &entry : fs::directory_iterator(dir, ec)) {
        if (ec) break;
        if (!entry.is_regular_file(ec)) continue;
        if (toLowerW(entry.path().filename().wstring()) == targetLower) {
            std::wstring found = entry.path().wstring();
            if (found.size() < maxLen) {
                wcsncpy(volBuf, found.c_str(), maxLen);
                volBuf[maxLen - 1] = L'\0';
                return true;
            }
        }
    }
    return false;
}

struct UnrarUserData {
    const wchar_t *password;
    uint64_t totalExtractedBytes;
    uint64_t totalArchiveSize;
    uint64_t totalExpectedFiles;
    int processedFiles;
    float lastReportedProgress;
    int volumeChangeAttempts;
    std::chrono::steady_clock::time_point lastProgressTime;
    JNIEnv *env;
    jobject on_progress;
    jmethodID invokeMethod;
    jclass floatClass;
    jmethodID floatConstructor;
    std::wstring currentFileName;
};

extern thread_local int64_t g_unrarForcedStartOffset;

struct ScopedRarStartOffset {
    int64_t prev;
    explicit ScopedRarStartOffset(int64_t offset) : prev(g_unrarForcedStartOffset) {
        g_unrarForcedStartOffset = offset;
    }
    ~ScopedRarStartOffset() {
        g_unrarForcedStartOffset = prev;
    }
};

static int CALLBACK commonUnrarCallback(UINT msg, LPARAM userData, LPARAM p1, LPARAM p2) {
    if (msg == UCM_NEEDPASSWORDW && p1 != 0 && userData != 0) {
        auto *cb = reinterpret_cast<UnrarUserData*>(userData);
        if (!cb->password || cb->password[0] == L'\0') {
            return -1;
        }
        wchar_t *buf = reinterpret_cast<wchar_t *>(p1);
        int bufLen = static_cast<int>(p2);
        if (bufLen > 0) {
            wcsncpy(buf, cb->password, static_cast<size_t>(bufLen - 1));
            buf[bufLen - 1] = L'\0';
        }
        return 0;
    } else if (msg == UCM_CHANGEVOLUMEW && p1 != 0) {
        if (userData != 0) {
            auto *cb = reinterpret_cast<UnrarUserData*>(userData);
            if (++cb->volumeChangeAttempts > 30) {
                LOGE("UCM_CHANGEVOLUMEW loop detected, aborting");
                return -1;
            }
        }
        if (p2 == RAR_VOL_ASK) {
            wchar_t *volBuf = reinterpret_cast<wchar_t *>(p1);
            if (resolveNextVolumePath(volBuf, 1024)) {
                return 1;
            }
            LOGE("UCM_CHANGEVOLUMEW: split volume not found, aborting");
            return -1;
        }
        return 1;
    } else if (msg == UCM_CHANGEVOLUME && p1 != 0) {
        if (userData != 0) {
            auto *cb = reinterpret_cast<UnrarUserData*>(userData);
            if (++cb->volumeChangeAttempts > 30) {
                LOGE("UCM_CHANGEVOLUME loop detected, aborting");
                return -1;
            }
        }
        if (p2 == RAR_VOL_ASK) {
            char *volBufA = reinterpret_cast<char *>(p1);
            wchar_t wbuf[1024];
            mbstowcs(wbuf, volBufA, 1023);
            wbuf[1023] = 0;
            if (resolveNextVolumePath(wbuf, 1024)) {
                wcstombs(volBufA, wbuf, 1023);
                volBufA[1023] = 0;
                return 1;
            }
            LOGE("UCM_CHANGEVOLUME: split volume not found: %s, aborting", volBufA);
            return -1;
        }
        return 1;
    } else if (msg == UCM_PROCESSDATA && userData != 0 && p2 > 0) {
        auto *cb = reinterpret_cast<UnrarUserData*>(userData);
        cb->totalExtractedBytes += static_cast<uint64_t>(p2);

        if (cb->on_progress && cb->invokeMethod && cb->floatClass && cb->floatConstructor && cb->env) {
            auto now = std::chrono::steady_clock::now();
            auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - cb->lastProgressTime).count();
            if (elapsedMs >= 80) {
                cb->lastProgressTime = now;
                float byteProg = (cb->totalArchiveSize > 0)
                    ? (std::min)(0.99f, static_cast<float>(static_cast<double>(cb->totalExtractedBytes) / static_cast<double>(cb->totalArchiveSize)))
                    : 0.0f;
                float fileProg = (cb->totalExpectedFiles > 0)
                    ? (std::min)(0.99f, static_cast<float>(static_cast<double>(cb->processedFiles) / static_cast<double>(cb->totalExpectedFiles)))
                    : 0.0f;
                float progress = (byteProg > 0.001f && fileProg > 0.001f)
                    ? (0.75f * byteProg + 0.25f * fileProg)
                    : (std::max)(byteProg, fileProg * 0.96f);
                if (progress < cb->lastReportedProgress) progress = cb->lastReportedProgress;
                if (progress > 0.99f) progress = 0.99f;
                cb->lastReportedProgress = progress;

                jobject floatObj = cb->env->NewObject(cb->floatClass, cb->floatConstructor, progress);
                std::wstring progressMsg = cb->totalExpectedFiles > 0
                    ? (L"正在极速提取 (" + std::to_wstring(cb->processedFiles) + L"/" + std::to_wstring(cb->totalExpectedFiles) + L"): " + cb->currentFileName)
                    : (L"正在极速提取: " + cb->currentFileName);
                jstring statusMsg = wstringToJstring(cb->env, progressMsg);

                cb->env->CallObjectMethod(cb->on_progress, cb->invokeMethod, floatObj, statusMsg);
                if (cb->env->ExceptionCheck()) {
                    cb->env->ExceptionClear();
                }
                cb->env->DeleteLocalRef(floatObj);
                cb->env->DeleteLocalRef(statusMsg);
            }
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_isRarEncryptedNativeAt(
    JNIEnv *env, jobject thiz, jstring archive_path, jlong start_offset) {
    (void)thiz;
    ScopedRarStartOffset offsetGuard(static_cast<int64_t>(start_offset));
    std::wstring path = jstringToWstring(env, archive_path);

    UnrarUserData cbData{};
    cbData.password = L"";

    RAROpenArchiveDataEx openData;
    memset(&openData, 0, sizeof(openData));
    openData.ArcNameW = const_cast<wchar_t*>(path.c_str());
    openData.OpenMode = RAR_OM_LIST;
    openData.Callback = commonUnrarCallback;
    openData.UserData = reinterpret_cast<LPARAM>(&cbData);

    HANDLE h = RAROpenArchiveEx(&openData);
    if (!h) {
        if (openData.OpenResult == ERAR_MISSING_PASSWORD || openData.OpenResult == ERAR_BAD_PASSWORD) {
            return JNI_TRUE;
        }
        return JNI_FALSE;
    }

    if ((openData.Flags & ROADF_ENCHEADERS) != 0) {
        RARCloseArchive(h);
        return JNI_TRUE;
    }

    RARHeaderDataEx header;
    memset(&header, 0, sizeof(header));
    int result;
    bool isEncrypted = false;

    while ((result = RARReadHeaderEx(h, &header)) == 0) {
        if ((header.Flags & RHDF_ENCRYPTED) != 0) {
            isEncrypted = true;
            break;
        }
        int procRes = RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
        if (procRes != 0 && procRes != ERAR_SUCCESS) {
            if (procRes == ERAR_MISSING_PASSWORD || procRes == ERAR_BAD_PASSWORD) {
                isEncrypted = true;
            }
            break;
        }
    }
    if (result == ERAR_MISSING_PASSWORD || result == ERAR_BAD_PASSWORD) {
        isEncrypted = true;
    }

    RARCloseArchive(h);
    return isEncrypted ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jobject JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_listRarEntriesNativeAt(
    JNIEnv *env, jobject thiz, jstring archive_path, jstring password, jlong start_offset) {
    (void)thiz;
    ScopedRarStartOffset offsetGuard(static_cast<int64_t>(start_offset));
    std::wstring path = jstringToWstring(env, archive_path);
    std::wstring pwd = jstringToWstring(env, password);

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

    UnrarUserData cbData{};
    cbData.password = pwd.c_str();

    RAROpenArchiveDataEx openData;
    memset(&openData, 0, sizeof(openData));
    openData.ArcNameW = const_cast<wchar_t*>(path.c_str());
    openData.OpenMode = RAR_OM_LIST;
    openData.Callback = commonUnrarCallback;
    openData.UserData = reinterpret_cast<LPARAM>(&cbData);

    HANDLE h = RAROpenArchiveEx(&openData);
    if (!h) {
        LOGE("Failed to open RAR archive for listing, result: %d", openData.OpenResult);
        return listObj;
    }

    RARHeaderDataEx header;
    memset(&header, 0, sizeof(header));
    int result;

    while ((result = RARReadHeaderEx(h, &header)) == 0) {
        std::wstring fileName = header.FileNameW;
        jstring nameJStr = wstringToJstring(env, fileName);
        jlong sizeLong = (static_cast<jlong>(header.UnpSizeHigh) << 32) | static_cast<uint32_t>(header.UnpSize);
        jboolean isDir = ((header.Flags & RHDF_DIRECTORY) != 0) ? JNI_TRUE : JNI_FALSE;

        jobject entryObj = env->NewObject(entryClass, entryInit, nameJStr, sizeLong, isDir);
        env->CallBooleanMethod(listObj, listAdd, entryObj);
        env->DeleteLocalRef(nameJStr);
        env->DeleteLocalRef(entryObj);

        int procRes = RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
        if (procRes != 0 && procRes != ERAR_SUCCESS) {
            break;
        }
    }

    RARCloseArchive(h);
    return listObj;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_extractRarNativeWithCode(
    JNIEnv *env, jobject thiz, jstring archive_path, jstring dest_dir, jstring password, jlong start_offset, jobject on_progress) {
    (void)thiz;
    ScopedRarStartOffset offsetGuard(static_cast<int64_t>(start_offset));
    std::wstring path = jstringToWstring(env, archive_path);
    std::wstring dest = jstringToWstring(env, dest_dir);
    std::wstring pwd = jstringToWstring(env, password);

    uint64_t totalArchiveSize = calculateTotalArchiveSizeW(path);
    if (start_offset > 0 && totalArchiveSize > static_cast<uint64_t>(start_offset)) {
        totalArchiveSize -= static_cast<uint64_t>(start_offset);
    }

    // Fast header-only pre-scan for exact uncompressed byte total & file count
    uint64_t totalUnpBytes = 0;
    uint64_t totalExpectedFiles = 0;
    {
        UnrarUserData scanCb{};
        scanCb.password = pwd.c_str();
        RAROpenArchiveDataEx scanOpen{};
        scanOpen.ArcNameW = const_cast<wchar_t*>(path.c_str());
        scanOpen.OpenMode = RAR_OM_LIST;
        scanOpen.Callback = commonUnrarCallback;
        scanOpen.UserData = reinterpret_cast<LPARAM>(&scanCb);
        HANDLE sh = RAROpenArchiveEx(&scanOpen);
        if (sh) {
            RARHeaderDataEx shdr{};
            while (RARReadHeaderEx(sh, &shdr) == 0) {
                if ((shdr.Flags & RHDF_DIRECTORY) == 0) {
                    totalExpectedFiles++;
                    totalUnpBytes += (static_cast<uint64_t>(shdr.UnpSizeHigh) << 32) | static_cast<uint32_t>(shdr.UnpSize);
                }
                if (RARProcessFile(sh, RAR_SKIP, nullptr, nullptr) != 0) break;
            }
            RARCloseArchive(sh);
        }
    }

    UnrarUserData cbData{};
    cbData.password = pwd.c_str();
    cbData.totalExtractedBytes = 0;
    cbData.totalArchiveSize = (totalUnpBytes > 0) ? totalUnpBytes : totalArchiveSize;
    cbData.totalExpectedFiles = totalExpectedFiles;
    cbData.processedFiles = 0;
    cbData.lastReportedProgress = 0.0f;
    cbData.volumeChangeAttempts = 0;
    cbData.lastProgressTime = std::chrono::steady_clock::time_point{};
    cbData.env = env;
    cbData.on_progress = on_progress;

    if (on_progress) {
        jclass callbackClass = env->GetObjectClass(on_progress);
        cbData.invokeMethod = env->GetMethodID(callbackClass, "invoke", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
        cbData.floatClass = env->FindClass("java/lang/Float");
        if (cbData.floatClass) {
            cbData.floatConstructor = env->GetMethodID(cbData.floatClass, "<init>", "(F)V");
        }
    }

    RAROpenArchiveDataEx openData;
    memset(&openData, 0, sizeof(openData));
    openData.ArcNameW = const_cast<wchar_t*>(path.c_str());
    openData.OpenMode = RAR_OM_EXTRACT;
    openData.Callback = commonUnrarCallback;
    openData.UserData = reinterpret_cast<LPARAM>(&cbData);

    HANDLE h = RAROpenArchiveEx(&openData);
    if (!h) {
        int openErr = openData.OpenResult != 0 ? openData.OpenResult : ERAR_BAD_ARCHIVE;
        LOGE("Failed to open RAR archive for extraction, result: %d", openErr);
        return static_cast<jint>(openErr);
    }

    RARHeaderDataEx header;
    memset(&header, 0, sizeof(header));
    int result;
    int finalError = ERAR_SUCCESS;

    while ((result = RARReadHeaderEx(h, &header)) == 0) {
        cbData.processedFiles++;
        cbData.currentFileName = header.FileNameW;
        if (cbData.on_progress && cbData.invokeMethod && cbData.floatClass && cbData.floatConstructor && cbData.env) {
            auto now = std::chrono::steady_clock::now();
            auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(now - cbData.lastProgressTime).count();
            if (cbData.processedFiles == 1 || elapsedMs >= 80) {
                cbData.lastProgressTime = now;
                float byteProg = (cbData.totalArchiveSize > 0)
                    ? (std::min)(0.99f, static_cast<float>(static_cast<double>(cbData.totalExtractedBytes) / static_cast<double>(cbData.totalArchiveSize)))
                    : 0.0f;
                float fileProg = (cbData.totalExpectedFiles > 0)
                    ? (std::min)(0.99f, static_cast<float>(static_cast<double>(cbData.processedFiles) / static_cast<double>(cbData.totalExpectedFiles)))
                    : 0.0f;
                float progress = (byteProg > 0.001f && fileProg > 0.001f)
                    ? (0.75f * byteProg + 0.25f * fileProg)
                    : (std::max)(byteProg, fileProg * 0.96f);
                if (progress < cbData.lastReportedProgress) progress = cbData.lastReportedProgress;
                if (progress < 0.01f) progress = 0.01f;
                if (progress > 0.99f) progress = 0.99f;
                cbData.lastReportedProgress = progress;

                jobject floatObj = cbData.env->NewObject(cbData.floatClass, cbData.floatConstructor, progress);
                std::wstring progressMsg = cbData.totalExpectedFiles > 0
                    ? (L"正在极速提取 (" + std::to_wstring(cbData.processedFiles) + L"/" + std::to_wstring(cbData.totalExpectedFiles) + L"): " + cbData.currentFileName)
                    : (L"正在极速提取: " + cbData.currentFileName);
                jstring statusMsg = wstringToJstring(cbData.env, progressMsg);
                cbData.env->CallObjectMethod(cbData.on_progress, cbData.invokeMethod, floatObj, statusMsg);
                if (cbData.env->ExceptionCheck()) cbData.env->ExceptionClear();
                cbData.env->DeleteLocalRef(floatObj);
                cbData.env->DeleteLocalRef(statusMsg);
            }
        }
        const bool entryEncrypted = ((header.Flags & RHDF_ENCRYPTED) != 0);

        int processResult = RARProcessFileW(h, RAR_EXTRACT, const_cast<wchar_t*>(dest.c_str()), nullptr);
        if (processResult != 0 && processResult != ERAR_SUCCESS) {
            LOGE("Failed to extract entry, error: %d (encrypted=%d)", processResult, entryEncrypted ? 1 : 0);
            if (processResult == ERAR_BAD_DATA && entryEncrypted) {
                finalError = pwd.empty() ? ERAR_MISSING_PASSWORD : ERAR_BAD_PASSWORD;
            } else {
                finalError = processResult;
            }
            break;
        }
    }

    RARCloseArchive(h);
    if (finalError != ERAR_SUCCESS) {
        return static_cast<jint>(finalError);
    }
    if (result == ERAR_END_ARCHIVE) {
        return ERAR_SUCCESS;
    }
    return static_cast<jint>(result != 0 ? result : ERAR_UNKNOWN);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_getUnrarVersionNative(JNIEnv *env, jobject thiz) {
    (void)thiz;
    char verBuf[64];
    snprintf(verBuf, sizeof(verBuf), "%d.%d.%d", RARVER_MAJOR, RARVER_MINOR / 10, RARVER_BETA);
    return env->NewStringUTF(verBuf);
}

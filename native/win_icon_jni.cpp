#include <jni.h>
#include <vector>
#include <string>
#include <cstdint>
#include <algorithm>
#include <cwctype>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <objbase.h>
#include <shellapi.h>
#include <commctrl.h>
#include <commoncontrols.h>
#include <shobjidl.h>

// Explicit IID_IImageList GUID to avoid any SDK lib linkage mismatches across MSVC versions
static const GUID kIID_IImageList = {
    0x46EB5926, 0x582E, 0x4017, { 0x9F, 0xDF, 0xE8, 0x99, 0x8D, 0xAA, 0x09, 0x50 }
};

struct ScopedComInit {
    bool shouldUninit = false;
    ScopedComInit() {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
        if (hr == S_OK || hr == S_FALSE) {
            shouldUninit = true;
        }
    }
    ~ScopedComInit() {
        if (shouldUninit) {
            CoUninitialize();
        }
    }
};

static std::wstring utf8ToWstring(const std::string& utf8) {
    if (utf8.empty()) return L"";
    int len = MultiByteToWideChar(CP_UTF8, 0, utf8.c_str(), static_cast<int>(utf8.size()), nullptr, 0);
    if (len <= 0) return L"";
    std::wstring ws(static_cast<size_t>(len), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8.c_str(), static_cast<int>(utf8.size()), &ws[0], len);
    return ws;
}

static bool endsWithIgnoreCase(const std::wstring& s, const std::wstring& suffix) {
    if (s.size() < suffix.size()) return false;
    size_t off = s.size() - suffix.size();
    for (size_t i = 0; i < suffix.size(); ++i) {
        if (std::towlower(s[off + i]) != std::towlower(suffix[i])) return false;
    }
    return true;
}

static HICON extractShellExtraLargeIcon(const std::wstring& wPath) {
    SHFILEINFOW sfi{};
    if (SHGetFileInfoW(wPath.c_str(), 0, &sfi, sizeof(sfi), SHGFI_SYSICONINDEX) != 0) {
        IImageList* pImgList = nullptr;
        // SHIL_EXTRALARGE (48x48) gives crisp icons on HiDPI without scaling artifacts
        HRESULT hr = SHGetImageList(SHIL_EXTRALARGE, kIID_IImageList, reinterpret_cast<void**>(&pImgList));
        if (SUCCEEDED(hr) && pImgList) {
            HICON hIcon = nullptr;
            HRESULT hrIcon = pImgList->GetIcon(sfi.iIcon, ILD_TRANSPARENT, &hIcon);
            pImgList->Release();
            if (SUCCEEDED(hrIcon) && hIcon) {
                return hIcon;
            }
        }
    }
    SHFILEINFOW sfiFallback{};
    if (SHGetFileInfoW(wPath.c_str(), 0, &sfiFallback, sizeof(sfiFallback), SHGFI_ICON | SHGFI_LARGEICON) != 0) {
        return sfiFallback.hIcon;
    }
    return nullptr;
}

static bool renderHIconToArgb(HICON hIcon, int size, std::vector<jint>& outPixels) {
    if (!hIcon || size <= 0 || size > 256) return false;

    BITMAPINFO bmi{};
    bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bmi.bmiHeader.biWidth = size;
    bmi.bmiHeader.biHeight = -size; // top-down DIB
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    bmi.bmiHeader.biCompression = BI_RGB;

    HDC screenDc = GetDC(nullptr);
    if (!screenDc) return false;
    HDC memDc = CreateCompatibleDC(screenDc);
    if (!memDc) {
        ReleaseDC(nullptr, screenDc);
        return false;
    }

    void* bits = nullptr;
    HBITMAP hDib = CreateDIBSection(screenDc, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
    if (!hDib || !bits) {
        DeleteDC(memDc);
        ReleaseDC(nullptr, screenDc);
        return false;
    }

    const size_t pixelCount = static_cast<size_t>(size) * static_cast<size_t>(size);
    uint32_t* px = static_cast<uint32_t*>(bits);
    std::fill(px, px + pixelCount, 0x00000000u);

    HGDIOBJ oldBmp = SelectObject(memDc, hDib);
    BOOL drawn = DrawIconEx(memDc, 0, 0, hIcon, size, size, 0, nullptr, DI_NORMAL);
    SelectObject(memDc, oldBmp);

    bool hasAlpha = false;
    bool hasColor = false;
    for (size_t i = 0; i < pixelCount; ++i) {
        if ((px[i] & 0xFF000000u) != 0) hasAlpha = true;
        if ((px[i] & 0x00FFFFFFu) != 0) hasColor = true;
    }

    // Legacy 1-bit-mask icons draw RGB with alpha=0; recover exact transparency from DI_MASK.
    if (drawn && !hasAlpha && hasColor) {
        void* maskBits = nullptr;
        HBITMAP hMaskDib = CreateDIBSection(screenDc, &bmi, DIB_RGB_COLORS, &maskBits, nullptr, 0);
        if (hMaskDib && maskBits) {
            uint32_t* mpx = static_cast<uint32_t*>(maskBits);
            std::fill(mpx, mpx + pixelCount, 0x00FFFFFFu);
            HGDIOBJ oldMask = SelectObject(memDc, hMaskDib);
            DrawIconEx(memDc, 0, 0, hIcon, size, size, 0, nullptr, DI_MASK);
            SelectObject(memDc, oldMask);
            for (size_t i = 0; i < pixelCount; ++i) {
                uint32_t maskRgb = mpx[i] & 0x00FFFFFFu;
                if (maskRgb == 0x00FFFFFFu) {
                    px[i] = 0x00000000u;
                } else {
                    px[i] = 0xFF000000u | (px[i] & 0x00FFFFFFu);
                }
            }
            DeleteObject(hMaskDib);
        } else {
            for (size_t i = 0; i < pixelCount; ++i) {
                if ((px[i] & 0x00FFFFFFu) != 0) {
                    px[i] = 0xFF000000u | (px[i] & 0x00FFFFFFu);
                }
            }
        }
    }

    outPixels.resize(pixelCount);
    for (size_t i = 0; i < pixelCount; ++i) {
        outPixels[i] = static_cast<jint>(px[i]);
    }

    DeleteObject(hDib);
    DeleteDC(memDc);
    ReleaseDC(nullptr, screenDc);
    return drawn != FALSE && (hasAlpha || hasColor);
}
#endif

extern "C"
JNIEXPORT jintArray JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_extractWindowsIconArgbNative(
        JNIEnv *env, jobject thiz, jstring file_path, jint icon_index, jint size) {
    (void)thiz;
#ifdef _WIN32
    if (!file_path) return nullptr;
    const char* chars = env->GetStringUTFChars(file_path, nullptr);
    if (!chars) return nullptr;
    std::string utf8Path(chars);
    env->ReleaseStringUTFChars(file_path, chars);

    int clampedSize = size < 16 ? 16 : (size > 256 ? 256 : size);
    std::wstring wPath = utf8ToWstring(utf8Path);
    if (wPath.empty()) return nullptr;

    // Ensure COM is initialized on JVM Dispatchers.IO threads before calling Shell APIs
    ScopedComInit comInit;

    HICON hIcon = nullptr;
    bool isLnk = endsWithIgnoreCase(wPath, L".lnk");
    bool isIco = endsWithIgnoreCase(wPath, L".ico");

    if (isLnk) {
        // Shortcuts (.lnk): resolve via Shell ExtraLarge ImageList (48x48) / SHGetFileInfoW
        hIcon = extractShellExtraLargeIcon(wPath);
    } else {
        // 1. For .ico files, LoadImageW natively supports PNG-compressed Vista/Win10 high-DPI icons
        if (isIco) {
            hIcon = static_cast<HICON>(LoadImageW(
                    nullptr, wPath.c_str(), IMAGE_ICON, clampedSize, clampedSize, LR_LOADFROMFILE));
        }

        // 2. PrivateExtractIconsW (exact size & index / negative resource ID support)
        if (!hIcon) {
            UINT iconId = 0;
            UINT extracted = PrivateExtractIconsW(
                    wPath.c_str(), static_cast<int>(icon_index),
                    clampedSize, clampedSize, &hIcon, &iconId, 1, LR_DEFAULTCOLOR);
            if (extracted == 0 || extracted == 0xFFFFFFFFu) {
                hIcon = nullptr;
            }
        }
        if (!hIcon && icon_index != 0) {
            UINT iconId = 0;
            UINT extracted = PrivateExtractIconsW(
                    wPath.c_str(), 0, clampedSize, clampedSize, &hIcon, &iconId, 1, LR_DEFAULTCOLOR);
            if (extracted == 0 || extracted == 0xFFFFFFFFu) {
                hIcon = nullptr;
            }
        }

        // 3. ExtractIconExW fallback
        if (!hIcon) {
            HICON hLarge = nullptr;
            UINT cnt = ExtractIconExW(wPath.c_str(), static_cast<int>(icon_index), &hLarge, nullptr, 1);
            if (cnt > 0 && hLarge) {
                hIcon = hLarge;
            } else if (icon_index != 0) {
                cnt = ExtractIconExW(wPath.c_str(), 0, &hLarge, nullptr, 1);
                if (cnt > 0 && hLarge) hIcon = hLarge;
            }
        }

        // 4. Extensionless MSI Installer icon files (e.g. %WINDIR%\Installer\{GUID}\ARPPRODUCTICON.exe or ProductIcon)
        if (!hIcon && !isIco) {
            hIcon = static_cast<HICON>(LoadImageW(
                    nullptr, wPath.c_str(), IMAGE_ICON, clampedSize, clampedSize, LR_LOADFROMFILE));
        }

        // 5. Shell ExtraLarge ImageList / SHGetFileInfoW final native fallback
        if (!hIcon) {
            hIcon = extractShellExtraLargeIcon(wPath);
        }
    }

    if (!hIcon) return nullptr;

    std::vector<jint> pixels;
    bool ok = renderHIconToArgb(hIcon, clampedSize, pixels);
    DestroyIcon(hIcon);
    if (!ok || pixels.empty()) return nullptr;

    jintArray result = env->NewIntArray(static_cast<jsize>(pixels.size()));
    if (!result) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(pixels.size()), pixels.data());
    return result;
#else
    (void)env;
    (void)file_path;
    (void)icon_index;
    (void)size;
    return nullptr;
#endif
}

#ifdef _WIN32
static bool extractHBitmapToPackedArgb(HBITMAP hBitmap, std::vector<jint>& outPacked) {
    if (!hBitmap) return false;
    BITMAP bmp{};
    if (GetObjectW(hBitmap, sizeof(bmp), &bmp) == 0) return false;
    int w = bmp.bmWidth;
    int h = bmp.bmHeight < 0 ? -bmp.bmHeight : bmp.bmHeight;
    if (w <= 0 || h <= 0 || w > 1024 || h > 1024) return false;

    BITMAPINFO bmi{};
    bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bmi.bmiHeader.biWidth = w;
    bmi.bmiHeader.biHeight = -h; // top-down DIB
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    bmi.bmiHeader.biCompression = BI_RGB;

    HDC screenDc = GetDC(nullptr);
    if (!screenDc) return false;

    const size_t pixelCount = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<uint32_t> rawPixels(pixelCount, 0u);
    int lines = GetDIBits(screenDc, hBitmap, 0, static_cast<UINT>(h), rawPixels.data(), &bmi, DIB_RGB_COLORS);
    ReleaseDC(nullptr, screenDc);
    if (lines == 0) return false;

    bool hasAlpha = false;
    bool hasColor = false;
    for (size_t i = 0; i < pixelCount; ++i) {
        if ((rawPixels[i] & 0xFF000000u) != 0) hasAlpha = true;
        if ((rawPixels[i] & 0x00FFFFFFu) != 0) hasColor = true;
    }
    if (!hasAlpha && !hasColor) {
        return false;
    }

    outPacked.resize(2 + pixelCount);
    outPacked[0] = static_cast<jint>(w);
    outPacked[1] = static_cast<jint>(h);
    if (!hasAlpha) {
        for (size_t i = 0; i < pixelCount; ++i) {
            outPacked[2 + i] = static_cast<jint>(0xFF000000u | (rawPixels[i] & 0x00FFFFFFu));
        }
    } else {
        for (size_t i = 0; i < pixelCount; ++i) {
            outPacked[2 + i] = static_cast<jint>(rawPixels[i]);
        }
    }
    return true;
}
#endif

extern "C"
JNIEXPORT jintArray JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_extractWindowsShellThumbnailArgbNative(
        JNIEnv *env, jobject thiz, jstring file_path, jint max_size) {
    (void)thiz;
#ifdef _WIN32
    if (!file_path) return nullptr;
    const char* chars = env->GetStringUTFChars(file_path, nullptr);
    if (!chars) return nullptr;
    std::string utf8Path(chars);
    env->ReleaseStringUTFChars(file_path, chars);

    int clampedSize = max_size < 32 ? 32 : (max_size > 512 ? 512 : max_size);
    std::wstring wPath = utf8ToWstring(utf8Path);
    if (wPath.empty()) return nullptr;

    ScopedComInit comInit;

    IShellItemImageFactory* pFactory = nullptr;
    HRESULT hr = SHCreateItemFromParsingName(
            wPath.c_str(), nullptr, IID_PPV_ARGS(&pFactory));
    if (FAILED(hr) || !pFactory) {
        return nullptr;
    }

    SIZE reqSize{};
    reqSize.cx = clampedSize;
    reqSize.cy = clampedSize;

    HBITMAP hBitmap = nullptr;
    // SIIGBF_THUMBNAILONLY guarantees we only get a real video/media frame thumbnail, never a generic file icon.
    hr = pFactory->GetImage(reqSize, SIIGBF_THUMBNAILONLY | SIIGBF_BIGGERSIZEOK, &hBitmap);
    if (FAILED(hr) || !hBitmap) {
        hr = pFactory->GetImage(reqSize, SIIGBF_THUMBNAILONLY, &hBitmap);
    }
    pFactory->Release();

    if (FAILED(hr) || !hBitmap) {
        return nullptr;
    }

    std::vector<jint> packed;
    bool ok = extractHBitmapToPackedArgb(hBitmap, packed);
    DeleteObject(hBitmap);
    if (!ok || packed.size() <= 2) {
        return nullptr;
    }

    jintArray result = env->NewIntArray(static_cast<jsize>(packed.size()));
    if (!result) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(packed.size()), packed.data());
    return result;
#else
    (void)env;
    (void)file_path;
    (void)max_size;
    return nullptr;
#endif
}


/**
 * Launches a Windows file/executable/installer via Win32 ShellExecuteExW (identical to Windows Explorer double-click).
 * Supports UAC elevation prompts for .exe/.msi installers, Unicode paths, spaces, commas, and working directory.
 * Returns:
 *   1 -> launched successfully
 *   2 -> cancelled by user (e.g. UAC prompt dismissed; caller must not retry or fall back to Hex Viewer)
 *   0 -> launch failed
 */
extern "C"
JNIEXPORT jint JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_shellExecuteOpenNative(
        JNIEnv *env, jobject thiz, jstring file_path, jstring working_dir) {
    (void)thiz;
#ifdef _WIN32
    if (!file_path) return 0;
    const char* pathChars = env->GetStringUTFChars(file_path, nullptr);
    if (!pathChars) return 0;
    std::string utf8Path(pathChars);
    env->ReleaseStringUTFChars(file_path, pathChars);

    std::string utf8Dir;
    if (working_dir) {
        const char* dirChars = env->GetStringUTFChars(working_dir, nullptr);
        if (dirChars) {
            utf8Dir.assign(dirChars);
            env->ReleaseStringUTFChars(working_dir, dirChars);
        }
    }

    std::wstring wPath = utf8ToWstring(utf8Path);
    if (wPath.empty()) return 0;
    std::wstring wDir = utf8Dir.empty() ? std::wstring() : utf8ToWstring(utf8Dir);

    ScopedComInit comInit;

    auto tryExec = [&](const wchar_t* verb) -> int {
        SHELLEXECUTEINFOW sei{};
        sei.cbSize = sizeof(SHELLEXECUTEINFOW);
        sei.fMask = SEE_MASK_NOASYNC;
        sei.hwnd = nullptr;
        sei.lpVerb = verb;
        sei.lpFile = wPath.c_str();
        sei.lpParameters = nullptr;
        sei.lpDirectory = wDir.empty() ? nullptr : wDir.c_str();
        sei.nShow = SW_SHOWNORMAL;
        if (ShellExecuteExW(&sei)) {
            return 1;
        }
        DWORD err = GetLastError();
        if (err == ERROR_CANCELLED) {
            return 2;
        }
        return 0;
    };

    // First try default shell verb (nullptr) which faithfully matches Windows Explorer double-click
    // for .exe, .msi ("install"), .lnk, and all registered document associations.
    int res = tryExec(nullptr);
    if (res != 0) return static_cast<jint>(res);

    // Fallback to explicit "open" verb if default verb did not succeed
    return static_cast<jint>(tryExec(L"open"));
#else
    (void)env;
    (void)file_path;
    (void)working_dir;
    return 0;
#endif
}

/**
 * Queries Windows HKCU AppsUseLightTheme directly via Win32 RegGetValueW (<0.05ms, zero subprocess spawn).
 * Returns:
 *   1 -> Dark mode (AppsUseLightTheme == 0)
 *   0 -> Light mode (AppsUseLightTheme != 0)
 *  -1 -> Unavailable / non-Windows
 */
extern "C"
JNIEXPORT jint JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_isWindowsDarkModeNative(
        JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
#ifdef _WIN32
    DWORD value = 1;
    DWORD size = sizeof(value);
    LSTATUS st = RegGetValueW(
            HKEY_CURRENT_USER,
            L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
            L"AppsUseLightTheme",
            RRF_RT_REG_DWORD,
            nullptr,
            &value,
            &size
    );
    if (st == ERROR_SUCCESS) {
        return (value == 0) ? 1 : 0;
    }
    return -1;
#else
    return -1;
#endif
}

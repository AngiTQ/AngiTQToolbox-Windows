#include <jni.h>
#include <vector>
#include <string>
#include <cstdint>
#include <algorithm>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <shellapi.h>

static std::wstring utf8ToWstring(const std::string& utf8) {
    if (utf8.empty()) return L"";
    int len = MultiByteToWideChar(CP_UTF8, 0, utf8.c_str(), static_cast<int>(utf8.size()), nullptr, 0);
    if (len <= 0) return L"";
    std::wstring ws(static_cast<size_t>(len), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8.c_str(), static_cast<int>(utf8.size()), &ws[0], len);
    return ws;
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
                // In DI_MASK, white (0xFFFFFF) = transparent, black (0x000000) = opaque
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

    HICON hIcon = nullptr;
    UINT iconId = 0;
    UINT extracted = PrivateExtractIconsW(
            wPath.c_str(),
            static_cast<int>(icon_index),
            clampedSize,
            clampedSize,
            &hIcon,
            &iconId,
            1,
            LR_DEFAULTCOLOR
    );
    if (extracted == 0 || !hIcon) {
        if (icon_index != 0) {
            extracted = PrivateExtractIconsW(
                    wPath.c_str(), 0, clampedSize, clampedSize, &hIcon, &iconId, 1, LR_DEFAULTCOLOR
            );
        }
    }
    if (extracted == 0 || !hIcon) {
        SHFILEINFOW sfi{};
        if (SHGetFileInfoW(wPath.c_str(), 0, &sfi, sizeof(sfi), SHGFI_ICON | SHGFI_LARGEICON) != 0) {
            hIcon = sfi.hIcon;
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

#include "LegacyEncoding.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif

#include <atomic>
#include <cstring>

namespace LegacyEncoding {

namespace {
std::atomic<uint32_t> g_globalZipCodePage{ 0 };
thread_local bool t_hasScopedCodePage = false;
thread_local uint32_t t_threadZipCodePage = 0;

inline uint32_t resolveWinCodePage(uint32_t cp) {
    switch (cp) {
        case CP_GBK:
        case CP_BIG5:
        case CP_GB18030:
        case CP_UTF8_VAL:
        case 932:
        case 949:
        case 1250:
        case 1251:
        case 1252:
        case 1253:
        case 1254:
        case 1255:
        case 1256:
        case 1257:
        case 1258:
            return cp;
        case CP_OEM:
            return CP_OEMCP;
        default:
            return CP_GBK;
    }
}

inline uint32_t decodeMultiByteSingle(uint32_t winCp, const char* bytes, int len) {
#ifdef _WIN32
    wchar_t out[4] = {};
    int got = MultiByteToWideChar(winCp, MB_ERR_INVALID_CHARS, bytes, len, out, 4);
    if (got == 1) {
        return static_cast<uint32_t>(out[0]);
    }
    if (got == 2 && out[0] >= 0xD800 && out[0] <= 0xDBFF && out[1] >= 0xDC00 && out[1] <= 0xDFFF) {
        return 0x10000u + (((static_cast<uint32_t>(out[0]) - 0xD800u) << 10) | (static_cast<uint32_t>(out[1]) - 0xDC00u));
    }
#endif
    return 0xFFFDu;
}
} // namespace

void SetGlobalZipCodePage(uint32_t codePage) {
    g_globalZipCodePage.store(codePage, std::memory_order_relaxed);
}

uint32_t GetGlobalZipCodePage() {
    return g_globalZipCodePage.load(std::memory_order_relaxed);
}

void SetThreadZipCodePage(uint32_t codePage) {
    t_hasScopedCodePage = true;
    t_threadZipCodePage = codePage;
}

void ClearThreadZipCodePage() {
    t_hasScopedCodePage = false;
    t_threadZipCodePage = 0;
}

uint32_t GetEffectiveCodePage() {
    if (t_hasScopedCodePage) return t_threadZipCodePage;
    return g_globalZipCodePage.load(std::memory_order_relaxed);
}

ScopedCodePage::ScopedCodePage(uint32_t codePage)
    : hadPrevious_(t_hasScopedCodePage), previousCodePage_(t_threadZipCodePage) {
    if (codePage != 0) {
        t_hasScopedCodePage = true;
        t_threadZipCodePage = codePage;
    }
}

ScopedCodePage::~ScopedCodePage() {
    t_hasScopedCodePage = hadPrevious_;
    t_threadZipCodePage = previousCodePage_;
}

uint32_t DecodeGBKChar(uint8_t b1, uint8_t b2) {
    char buf[2] = { static_cast<char>(b1), static_cast<char>(b2) };
    return decodeMultiByteSingle(CP_GBK, buf, 2);
}

uint32_t DecodeBig5Char(uint8_t b1, uint8_t b2) {
    char buf[2] = { static_cast<char>(b1), static_cast<char>(b2) };
    return decodeMultiByteSingle(CP_BIG5, buf, 2);
}

uint32_t DecodeGB18030FourByte(uint8_t b1, uint8_t b2, uint8_t b3, uint8_t b4) {
    char buf[4] = {
        static_cast<char>(b1), static_cast<char>(b2),
        static_cast<char>(b3), static_cast<char>(b4)
    };
    return decodeMultiByteSingle(CP_GB18030, buf, 4);
}

bool HasNonAscii(const char* data, size_t len) {
    if (!data) return false;
    for (size_t i = 0; i < len; ++i) {
        if (static_cast<uint8_t>(data[i]) >= 0x80) return true;
    }
    return false;
}

bool IsValidUtf8(const char* data, size_t len) {
    if (!data) return true;
    size_t i = 0;
    while (i < len) {
        uint8_t c = static_cast<uint8_t>(data[i]);
        if (c < 0x80) {
            i++;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= len) return false;
            uint8_t c1 = static_cast<uint8_t>(data[i + 1]);
            if ((c1 & 0xC0) != 0x80) return false;
            uint32_t cp = ((c & 0x1Fu) << 6) | (c1 & 0x3Fu);
            if (cp < 0x80) return false;
            i += 2;
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= len) return false;
            uint8_t c1 = static_cast<uint8_t>(data[i + 1]);
            uint8_t c2 = static_cast<uint8_t>(data[i + 2]);
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80) return false;
            uint32_t cp = ((c & 0x0Fu) << 12) | ((c1 & 0x3Fu) << 6) | (c2 & 0x3Fu);
            if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
            i += 3;
        } else if ((c & 0xF8) == 0xF0) {
            if (i + 3 >= len) return false;
            uint8_t c1 = static_cast<uint8_t>(data[i + 1]);
            uint8_t c2 = static_cast<uint8_t>(data[i + 2]);
            uint8_t c3 = static_cast<uint8_t>(data[i + 3]);
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80 || (c3 & 0xC0) != 0x80) return false;
            uint32_t cp = ((c & 0x07u) << 18) | ((c1 & 0x3Fu) << 12) | ((c2 & 0x3Fu) << 6) | (c3 & 0x3Fu);
            if (cp < 0x10000 || cp > 0x10FFFF) return false;
            i += 4;
        } else {
            return false;
        }
    }
    return true;
}

bool IsLikelyBig5(const char* data, size_t len) {
    if (!data || len == 0) return false;
    size_t validPairs = 0;
    size_t invalidBytes = 0;
    for (size_t i = 0; i < len; ) {
        uint8_t b1 = static_cast<uint8_t>(data[i]);
        if (b1 < 0x80) {
            i++;
            continue;
        }
        if (i + 1 >= len) {
            invalidBytes++;
            break;
        }
        uint8_t b2 = static_cast<uint8_t>(data[i + 1]);
        if ((b1 >= 0xA1 && b1 <= 0xF9) && ((b2 >= 0x40 && b2 <= 0x7E) || (b2 >= 0xA1 && b2 <= 0xFE))) {
            validPairs++;
            i += 2;
        } else {
            invalidBytes++;
            i++;
        }
    }
    return validPairs > 0 && invalidBytes == 0;
}

bool IsLikelyGBK(const char* data, size_t len) {
    if (!data || len == 0) return false;
    size_t validPairs = 0;
    size_t invalidBytes = 0;
    for (size_t i = 0; i < len; ) {
        uint8_t b1 = static_cast<uint8_t>(data[i]);
        if (b1 < 0x80) {
            i++;
            continue;
        }
        if (i + 1 >= len) {
            invalidBytes++;
            break;
        }
        uint8_t b2 = static_cast<uint8_t>(data[i + 1]);
        if ((b1 >= 0x81 && b1 <= 0xFE) && ((b2 >= 0x40 && b2 <= 0xFE) && b2 != 0x7F)) {
            validPairs++;
            i += 2;
        } else {
            invalidBytes++;
            i++;
        }
    }
    return validPairs > 0 && invalidBytes == 0;
}

uint32_t DetectChineseCodePage(const char* data, size_t len) {
    if (!data || len == 0) return CP_UTF8_VAL;
    if (!HasNonAscii(data, len) || IsValidUtf8(data, len)) return CP_UTF8_VAL;
    if (IsLikelyGBK(data, len)) return CP_GBK;
    if (IsLikelyBig5(data, len)) return CP_BIG5;
    return CP_GB18030;
}

size_t ConvertToUnicode(uint32_t codePage, const char* src, size_t srcLen, wchar_t* dest, size_t destCap, bool /*utf16Surrogates*/) {
    if (!src || srcLen == 0) {
        if (dest && destCap > 0) dest[0] = L'\0';
        return 0;
    }
    uint32_t effCp = codePage;
    if (effCp == 0) {
        effCp = GetEffectiveCodePage();
        if (effCp == 0) {
            effCp = DetectChineseCodePage(src, srcLen);
        }
    }
    uint32_t winCp = resolveWinCodePage(effCp);
#ifdef _WIN32
    int needed = MultiByteToWideChar(winCp, 0, src, static_cast<int>(srcLen), nullptr, 0);
    if (needed <= 0) {
        needed = MultiByteToWideChar(CP_GBK, 0, src, static_cast<int>(srcLen), nullptr, 0);
        winCp = CP_GBK;
    }
    if (needed <= 0) {
        if (dest && destCap > 0) dest[0] = L'\0';
        return 0;
    }
    if (!dest || destCap == 0) {
        return static_cast<size_t>(needed);
    }
    int maxChars = static_cast<int>(destCap > 1 ? destCap - 1 : 0);
    if (maxChars <= 0) {
        dest[0] = L'\0';
        return 0;
    }
    int written = MultiByteToWideChar(winCp, 0, src, static_cast<int>(srcLen), dest, maxChars);
    if (written < 0) written = 0;
    dest[written] = L'\0';
    return static_cast<size_t>(written);
#else
    (void)winCp;
    size_t n = (dest && destCap > 1) ? ((srcLen < destCap - 1) ? srcLen : destCap - 1) : 0;
    for (size_t i = 0; i < n; ++i) dest[i] = static_cast<wchar_t>(static_cast<uint8_t>(src[i]));
    if (dest && destCap > 0) dest[n] = L'\0';
    return n;
#endif
}

} // namespace LegacyEncoding

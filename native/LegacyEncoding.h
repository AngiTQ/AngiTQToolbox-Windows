#pragma once

#include <cstddef>
#include <cstdint>
#include <cwchar>

namespace LegacyEncoding {

constexpr uint32_t CP_GBK = 936;
constexpr uint32_t CP_BIG5 = 950;
constexpr uint32_t CP_GB18030 = 54936;
constexpr uint32_t CP_OEM = 1;
constexpr uint32_t CP_UTF8_VAL = 65001;

// Global configured ZIP code page (0 = auto-detect)
void SetGlobalZipCodePage(uint32_t codePage);
uint32_t GetGlobalZipCodePage();

// Thread-local task-scoped code page (takes precedence over global code page)
void SetThreadZipCodePage(uint32_t codePage);
void ClearThreadZipCodePage();
uint32_t GetEffectiveCodePage();

class ScopedCodePage {
public:
    explicit ScopedCodePage(uint32_t codePage);
    ~ScopedCodePage();
    ScopedCodePage(const ScopedCodePage&) = delete;
    ScopedCodePage& operator=(const ScopedCodePage&) = delete;
private:
    bool hadPrevious_;
    uint32_t previousCodePage_;
};

// Single character decoding
uint32_t DecodeGBKChar(uint8_t b1, uint8_t b2);
uint32_t DecodeBig5Char(uint8_t b1, uint8_t b2);
uint32_t DecodeGB18030FourByte(uint8_t b1, uint8_t b2, uint8_t b3, uint8_t b4);

// String validations & charset detection
bool HasNonAscii(const char* data, size_t len);
bool IsValidUtf8(const char* data, size_t len);
bool IsLikelyBig5(const char* data, size_t len);
bool IsLikelyGBK(const char* data, size_t len);
uint32_t DetectChineseCodePage(const char* data, size_t len);

// Multi-byte to Unicode (UTF-16/32 in wchar_t) conversion
size_t ConvertToUnicode(uint32_t codePage, const char* src, size_t srcLen, wchar_t* dest, size_t destCap, bool utf16Surrogates = true);

} // namespace LegacyEncoding

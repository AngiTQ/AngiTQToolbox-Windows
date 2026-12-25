#include "angitq_core_capi.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cwchar>
#include <cwctype>
#include <filesystem>
#include <fstream>
#include <istream>
#include <limits>
#include <memory>
#include <mutex>
#include <streambuf>
#include <string>
#include <thread>
#include <unordered_set>
#include <vector>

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
#endif

#include "7zVersion.h"
#include "LegacyEncoding.h"
#include "bit7z/bit7z.hpp"
#include "bit7z/bitarchivereader.hpp"
#include "bit7z/bitfilecompressor.hpp"
#include "bit7z/bitfileextractor.hpp"
#include "bit7z/bitstreamextractor.hpp"
#include "bit7z/bitformat.hpp"
#include "bit7z/bitexception.hpp"
#include "unrar/dll.hpp"
#include "unrar/version.hpp"

extern int64_t g_unrarForcedStartOffset;

namespace {

static std::string safeCStr(const char* s) {
    return s ? std::string(s) : std::string();
}

static void writeErrorBuf(char* buf, size_t len, const std::string& msg) {
    if (!buf || len == 0) return;
    size_t n = (std::min)(len - 1, msg.size());
    if (n > 0) std::memcpy(buf, msg.data(), n);
    buf[n] = '\0';
}

#ifdef _WIN32
static const GUID kIID_IImageList = {
    0x46EB5926, 0x582E, 0x4017, { 0x9F, 0xDF, 0xE8, 0x99, 0x8D, 0xAA, 0x09, 0x50 }
};

struct ScopedComInit {
    bool shouldUninit = false;
    ScopedComInit() {
        HRESULT hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
        if (hr == S_OK || hr == S_FALSE) shouldUninit = true;
    }
    ~ScopedComInit() {
        if (shouldUninit) CoUninitialize();
    }
};

static std::wstring utf8ToWstring(const std::string& utf8) {
    if (utf8.empty()) return L"";
    int needed = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
    if (needed <= 0) return L"";
    std::wstring ws(static_cast<size_t>(needed), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), &ws[0], needed);
    return ws;
}

static std::string wstringToUtf8(const std::wstring& ws) {
    if (ws.empty()) return "";
    int needed = WideCharToMultiByte(CP_UTF8, 0, ws.data(), static_cast<int>(ws.size()), nullptr, 0, nullptr, nullptr);
    if (needed <= 0) return "";
    std::string out(static_cast<size_t>(needed), '\0');
    WideCharToMultiByte(CP_UTF8, 0, ws.data(), static_cast<int>(ws.size()), &out[0], needed, nullptr, nullptr);
    return out;
}

static std::wstring utf8ToWinWidePath(const std::string& utf8) {
    std::wstring wide = utf8ToWstring(utf8);
    if (wide.empty()) return wide;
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

static std::string getSelfDllPathUtf8() {
    HMODULE hMod = nullptr;
    if (GetModuleHandleExW(
            GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
            reinterpret_cast<LPCWSTR>(&getSelfDllPathUtf8),
            &hMod) && hMod) {
        std::wstring buf(1024, L'\0');
        DWORD len = GetModuleFileNameW(hMod, &buf[0], static_cast<DWORD>(buf.size()));
        if (len > 0 && len < buf.size()) {
            buf.resize(len);
            return wstringToUtf8(buf);
        }
    }
    return "angitq-core.dll";
}
#else
static std::string getSelfDllPathUtf8() { return "libangitq-core.so"; }
#endif

static std::mutex g_coreLibMutex;
static std::shared_ptr<bit7z::Bit7zLibrary> g_coreLib;

static std::shared_ptr<bit7z::Bit7zLibrary> getSelfBit7zLibrary() {
    std::lock_guard<std::mutex> lock(g_coreLibMutex);
    if (g_coreLib) return g_coreLib;
    g_coreLib = std::make_shared<bit7z::Bit7zLibrary>(getSelfDllPathUtf8());
    return g_coreLib;
}

static const bit7z::BitInFormat* resolveBitInFormat(const std::string& rawFmt) {
    std::string f = rawFmt;
    std::transform(f.begin(), f.end(), f.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (f == "auto" || f.empty()) return &bit7z::BitFormat::SevenZip;
    if (f == "7z") return &bit7z::BitFormat::SevenZip;
    if (f == "zip" || f == "apk" || f == "jar" || f == "docx" || f == "xlsx" || f == "pptx") return &bit7z::BitFormat::Zip;
    if (f == "tar") return &bit7z::BitFormat::Tar;
    if (f == "gz" || f == "gzip" || f == "tgz") return &bit7z::BitFormat::GZip;
    if (f == "bz2" || f == "bzip2" || f == "tbz2") return &bit7z::BitFormat::BZip2;
    if (f == "xz" || f == "txz") return &bit7z::BitFormat::Xz;
    if (f == "wim" || f == "esd" || f == "swm") return &bit7z::BitFormat::Wim;
    if (f == "cab") return &bit7z::BitFormat::Cab;
    if (f == "iso") return &bit7z::BitFormat::Iso;
    if (f == "udf") return &bit7z::BitFormat::Udf;
    if (f == "cpio") return &bit7z::BitFormat::Cpio;
    if (f == "rpm") return &bit7z::BitFormat::Rpm;
    if (f == "deb" || f == "ar") return &bit7z::BitFormat::Deb;
    if (f == "chm") return &bit7z::BitFormat::Chm;
    if (f == "nsis") return &bit7z::BitFormat::Nsis;
    if (f == "dmg") return &bit7z::BitFormat::Dmg;
    if (f == "xar" || f == "pkg") return &bit7z::BitFormat::Xar;
    if (f == "arj") return &bit7z::BitFormat::Arj;
    if (f == "lzh" || f == "lha") return &bit7z::BitFormat::Lzh;
    if (f == "z") return &bit7z::BitFormat::Z;
    if (f == "vhd") return &bit7z::BitFormat::Vhd;
    if (f == "vhdx") return &bit7z::BitFormat::Vhdx;
    if (f == "vmdk") return &bit7z::BitFormat::VMDK;
    if (f == "vdi") return &bit7z::BitFormat::VDI;
    if (f == "qcow" || f == "qcow2") return &bit7z::BitFormat::QCow;
    if (f == "ext" || f == "ext4") return &bit7z::BitFormat::Ext;
    if (f == "fat") return &bit7z::BitFormat::Fat;
    if (f == "ntfs") return &bit7z::BitFormat::Ntfs;
    if (f == "squashfs") return &bit7z::BitFormat::SquashFS;
    if (f == "gpt") return &bit7z::BitFormat::GPT;
    if (f == "mbr") return &bit7z::BitFormat::Mbr;
    if (f == "split" || f == "001") return &bit7z::BitFormat::Split;
    if (f == "lzma") return &bit7z::BitFormat::Lzma;
    return &bit7z::BitFormat::SevenZip;
}

static const bit7z::BitInOutFormat* resolveBitOutFormat(const std::string& rawFmt) {
    std::string f = rawFmt;
    std::transform(f.begin(), f.end(), f.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    if (f == "zip") return &bit7z::BitFormat::Zip;
    if (f == "tar") return &bit7z::BitFormat::Tar;
    if (f == "gz" || f == "gzip" || f == "tgz") return &bit7z::BitFormat::GZip;
    if (f == "bz2" || f == "bzip2" || f == "tbz2") return &bit7z::BitFormat::BZip2;
    if (f == "xz" || f == "txz") return &bit7z::BitFormat::Xz;
    if (f == "wim") return &bit7z::BitFormat::Wim;
    return &bit7z::BitFormat::SevenZip;
}

struct CoreCallbackState {
    angitq_progress_cb cb = nullptr;
    void* userData = nullptr;
    std::atomic<bool> cancelled{ false };
    uint64_t totalSize = 0;
    uint64_t processedSize = 0;
    uint64_t expectedItems = 0;
    uint64_t processedItems = 0;
    bool hasAuthoritativeTotal = false;
    float lastProgress = 0.0f;
    std::string currentFile;
    std::chrono::steady_clock::time_point lastEmit = std::chrono::steady_clock::now() - std::chrono::milliseconds(500);

    bool emit(bool force = false) {
        if (!cb) return true;
        auto now = std::chrono::steady_clock::now();
        if (!force && std::chrono::duration_cast<std::chrono::milliseconds>(now - lastEmit).count() < 60) {
            return !cancelled.load();
        }
        lastEmit = now;
        // Strictly byte-driven progress whenever totalSize > 0 so single large files or
        // single-folder compressions NEVER jump to 94% on file-start and freeze.
        float p = 0.0f;
        if (totalSize > 0) {
            p = static_cast<float>(static_cast<double>(processedSize) / static_cast<double>(totalSize));
        } else if (expectedItems > 0) {
            // setFileCallback fires at file START; use (processedItems - 1) completed items
            uint64_t completed = (processedItems > 0) ? (processedItems - 1) : 0;
            p = static_cast<float>(static_cast<double>(completed) / static_cast<double>(expectedItems));
        }
        if (p < lastProgress) p = lastProgress;
        if (p > 0.99f) p = 0.99f;
        lastProgress = p;
        int rc = cb(p, currentFile.c_str(), userData);
        if (rc != 0) {
            cancelled.store(true);
            return false;
        }
        return true;
    }
};

static void computeRecursiveInputStats(const std::vector<std::string>& inputs, uint64_t& outBytes, uint64_t& outFiles) {
    outBytes = 0;
    outFiles = 0;
    std::error_code ec;
    for (const auto& pStr : inputs) {
#ifdef _WIN32
        std::filesystem::path p(utf8ToWinWidePath(pStr));
#else
        std::filesystem::path p(pStr);
#endif
        if (std::filesystem::is_regular_file(p, ec)) {
            auto sz = std::filesystem::file_size(p, ec);
            if (!ec) outBytes += static_cast<uint64_t>(sz);
            outFiles++;
        } else if (std::filesystem::is_directory(p, ec)) {
            auto it = std::filesystem::recursive_directory_iterator(
                p, std::filesystem::directory_options::skip_permission_denied, ec);
            for (; !ec && it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
                if (it->is_regular_file(ec)) {
                    auto sz = it->file_size(ec);
                    if (!ec) outBytes += static_cast<uint64_t>(sz);
                    outFiles++;
                }
            }
        }
    }
}

// Zero-copy 64-bit multi-volume seekable std::streambuf with 1MB heap buffer & Win32 FILE_FLAG_SEQUENTIAL_SCAN
class CoreMultiVolumeStreamBuf final : public std::streambuf {
public:
    explicit CoreMultiVolumeStreamBuf(const std::vector<std::string>& partPaths)
        : mBuffer(BUF_SIZE) {
        openVolumes(partPaths);
    }
    ~CoreMultiVolumeStreamBuf() override { closeAll(); }
    CoreMultiVolumeStreamBuf(const CoreMultiVolumeStreamBuf&) = delete;
    CoreMultiVolumeStreamBuf& operator=(const CoreMultiVolumeStreamBuf&) = delete;

    bool isOpen() const { return !mVolumes.empty() && mTotalSize > 0; }
    uint64_t totalSize() const { return mTotalSize; }

protected:
    std::streamsize xsgetn(char* s, std::streamsize count) override {
        if (count <= 0) return 0;
        std::streamsize copied = 0;
        if (gptr() < egptr()) {
            std::streamsize avail = egptr() - gptr();
            std::streamsize take = (std::min)(avail, count);
            std::memcpy(s, gptr(), static_cast<size_t>(take));
            gbump(static_cast<int>(take));
            copied += take;
            if (copied == count) return copied;
        }
        std::streamsize remaining = count - copied;
        if (static_cast<size_t>(remaining) >= BUF_SIZE) {
            setg(mBuffer.data(), mBuffer.data(), mBuffer.data());
            while (remaining > 0 && mCurrentPos < mTotalSize) {
                size_t volIdx = findVolumeIndex(mCurrentPos);
                if (volIdx >= mVolumes.size()) break;
                Volume& vol = mVolumes[volIdx];
                uint64_t volOffset = mCurrentPos - vol.startOffset;
                uint64_t volAvail = vol.size - volOffset;
                constexpr uint64_t MAX_CHUNK = 64ULL * 1024ULL * 1024ULL;
                size_t toRead = static_cast<size_t>((std::min)((std::min)(static_cast<uint64_t>(remaining), volAvail), MAX_CHUNK));
                if (!ensureVolumeOpen(volIdx)) break;
                size_t got = readFromVolume(vol, volOffset, s + copied, toRead);
                if (got == 0) break;
                copied += static_cast<std::streamsize>(got);
                remaining -= static_cast<std::streamsize>(got);
                mCurrentPos += got;
            }
            return copied;
        }
        while (copied < count) {
            if (underflow() == traits_type::eof()) break;
            std::streamsize avail = egptr() - gptr();
            std::streamsize take = (std::min)(avail, count - copied);
            std::memcpy(s + copied, gptr(), static_cast<size_t>(take));
            gbump(static_cast<int>(take));
            copied += take;
        }
        return copied;
    }

    int_type underflow() override {
        if (gptr() < egptr()) return traits_type::to_int_type(*gptr());
        if (mCurrentPos >= mTotalSize) return traits_type::eof();
        size_t totalRead = 0;
        while (totalRead < BUF_SIZE && mCurrentPos < mTotalSize) {
            size_t volIdx = findVolumeIndex(mCurrentPos);
            if (volIdx >= mVolumes.size()) break;
            Volume& vol = mVolumes[volIdx];
            uint64_t volOffset = mCurrentPos - vol.startOffset;
            uint64_t volAvail = vol.size - volOffset;
            size_t toRead = static_cast<size_t>((std::min)(static_cast<uint64_t>(BUF_SIZE - totalRead), volAvail));
            if (!ensureVolumeOpen(volIdx)) break;
            size_t got = readFromVolume(vol, volOffset, mBuffer.data() + totalRead, toRead);
            if (got == 0) break;
            totalRead += got;
            mCurrentPos += got;
        }
        if (totalRead == 0) return traits_type::eof();
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data() + totalRead);
        return traits_type::to_int_type(*gptr());
    }

    pos_type seekoff(off_type off, std::ios_base::seekdir dir, std::ios_base::openmode which) override {
        if (!(which & std::ios_base::in)) return pos_type(off_type(-1));
        int64_t curLogical = static_cast<int64_t>(mCurrentPos) - static_cast<int64_t>(egptr() - gptr());
        int64_t target = 0;
        if (dir == std::ios_base::beg) target = static_cast<int64_t>(off);
        else if (dir == std::ios_base::cur) target = curLogical + static_cast<int64_t>(off);
        else if (dir == std::ios_base::end) target = static_cast<int64_t>(mTotalSize) + static_cast<int64_t>(off);
        else return pos_type(off_type(-1));
        if (target < 0 || static_cast<uint64_t>(target) > mTotalSize) return pos_type(off_type(-1));
        uint64_t bufEnd = mCurrentPos;
        uint64_t bufStart = mCurrentPos - static_cast<uint64_t>(egptr() - eback());
        uint64_t uTarget = static_cast<uint64_t>(target);
        if (eback() != egptr() && uTarget >= bufStart && uTarget <= bufEnd) {
            setg(eback(), eback() + static_cast<ptrdiff_t>(uTarget - bufStart), egptr());
            return pos_type(static_cast<off_type>(target));
        }
        mCurrentPos = uTarget;
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data());
        return pos_type(static_cast<off_type>(target));
    }

    pos_type seekpos(pos_type pos, std::ios_base::openmode which) override {
        return seekoff(static_cast<off_type>(pos), std::ios_base::beg, which);
    }

private:
    static constexpr size_t BUF_SIZE = 4 * 1024 * 1024;
    static constexpr size_t MAX_OPEN_HANDLES = 8;

    struct Volume {
        std::string path;
        uint64_t startOffset = 0;
        uint64_t size = 0;
        uint64_t lastUsedTick = 0;
#ifdef _WIN32
        HANDLE handle = INVALID_HANDLE_VALUE;
#else
        FILE* handle = nullptr;
#endif
    };

    std::vector<Volume> mVolumes;
    uint64_t mTotalSize = 0;
    uint64_t mCurrentPos = 0;
    uint64_t mTick = 0;
    size_t mOpenCount = 0;
    std::vector<char> mBuffer;

    static bool isOpenHandle(const Volume& v) {
#ifdef _WIN32
        return v.handle != INVALID_HANDLE_VALUE;
#else
        return v.handle != nullptr;
#endif
    }

    static void closeHandle(Volume& v) {
#ifdef _WIN32
        if (v.handle != INVALID_HANDLE_VALUE) {
            CloseHandle(v.handle);
            v.handle = INVALID_HANDLE_VALUE;
        }
#else
        if (v.handle) {
            std::fclose(v.handle);
            v.handle = nullptr;
        }
#endif
    }

    static size_t readFromVolume(Volume& vol, uint64_t offset, char* outBuf, size_t toRead) {
#ifdef _WIN32
        LARGE_INTEGER li{};
        li.QuadPart = static_cast<LONGLONG>(offset);
        if (!SetFilePointerEx(vol.handle, li, nullptr, FILE_BEGIN)) return 0;
        DWORD bytesRead = 0;
        if (!ReadFile(vol.handle, outBuf, static_cast<DWORD>(toRead), &bytesRead, nullptr)) return 0;
        return static_cast<size_t>(bytesRead);
#else
        if (std::fseek(vol.handle, static_cast<long>(offset), SEEK_SET) != 0) return 0;
        return std::fread(outBuf, 1, toRead, vol.handle);
#endif
    }

    bool ensureVolumeOpen(size_t idx) {
        Volume& v = mVolumes[idx];
        v.lastUsedTick = ++mTick;
        if (isOpenHandle(v)) return true;
        if (mOpenCount >= MAX_OPEN_HANDLES) {
            size_t victim = SIZE_MAX;
            uint64_t oldest = (std::numeric_limits<uint64_t>::max)();
            for (size_t i = 0; i < mVolumes.size(); ++i) {
                if (isOpenHandle(mVolumes[i]) && mVolumes[i].lastUsedTick < oldest) {
                    oldest = mVolumes[i].lastUsedTick;
                    victim = i;
                }
            }
            if (victim != SIZE_MAX) {
                closeHandle(mVolumes[victim]);
                if (mOpenCount > 0) --mOpenCount;
            }
        }
#ifdef _WIN32
        std::wstring wp = utf8ToWinWidePath(v.path);
        v.handle = CreateFileW(wp.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                               nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL | FILE_FLAG_SEQUENTIAL_SCAN, nullptr);
        if (v.handle == INVALID_HANDLE_VALUE) return false;
#else
        v.handle = std::fopen(v.path.c_str(), "rb");
        if (!v.handle) return false;
#endif
        ++mOpenCount;
        return true;
    }

    size_t findVolumeIndex(uint64_t pos) const {
        size_t lo = 0, hi = mVolumes.size();
        while (lo < hi) {
            size_t mid = lo + (hi - lo) / 2;
            if (pos < mVolumes[mid].startOffset) hi = mid;
            else if (pos >= mVolumes[mid].startOffset + mVolumes[mid].size) lo = mid + 1;
            else return mid;
        }
        return mVolumes.size();
    }

    void openVolumes(const std::vector<std::string>& partPaths) {
        uint64_t offset = 0;
        mVolumes.reserve(partPaths.size());
        for (const auto& p : partPaths) {
            Volume v{};
            v.path = p;
            v.startOffset = offset;
#ifdef _WIN32
            std::wstring wp = utf8ToWinWidePath(p);
            WIN32_FILE_ATTRIBUTE_DATA fad{};
            if (!GetFileAttributesExW(wp.c_str(), GetFileExInfoStandard, &fad) ||
                (fad.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
                closeAll();
                mVolumes.clear();
                mTotalSize = 0;
                return;
            }
            ULARGE_INTEGER sz{};
            sz.HighPart = fad.nFileSizeHigh;
            sz.LowPart = fad.nFileSizeLow;
            v.size = sz.QuadPart;
#else
            std::error_code ec;
            auto sz = std::filesystem::file_size(p, ec);
            if (ec) { closeAll(); mVolumes.clear(); mTotalSize = 0; return; }
            v.size = static_cast<uint64_t>(sz);
#endif
            offset += v.size;
            mVolumes.push_back(std::move(v));
        }
        mTotalSize = offset;
        setg(mBuffer.data(), mBuffer.data(), mBuffer.data());
    }

    void closeAll() {
        for (auto& v : mVolumes) closeHandle(v);
        mOpenCount = 0;
    }
};

static bool isPasswordErrorMsg(const std::string& rawMsg) {
    std::string lower = rawMsg;
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return lower.find("password") != std::string::npos ||
           lower.find("wrong") != std::string::npos ||
           lower.find("encrypted") != std::string::npos ||
           lower.find("crc") != std::string::npos ||
           lower.find("data error") != std::string::npos;
}

// UnRAR helpers
struct ScopedRarStartOffset {
    int64_t prev;
    explicit ScopedRarStartOffset(int64_t offset) : prev(g_unrarForcedStartOffset) {
        g_unrarForcedStartOffset = offset;
    }
    ~ScopedRarStartOffset() { g_unrarForcedStartOffset = prev; }
};

static std::string normalizeEntryPath(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    for (char c : raw) out.push_back(c == '\\' ? '/' : c);
    while (!out.empty() && out.front() == '/') out.erase(out.begin());
    while (!out.empty() && out.back() == '/') out.pop_back();
    std::transform(out.begin(), out.end(), out.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return out;
}

static bool matchesSelectedEntries(const std::string& entryPath, const std::unordered_set<std::string>& selectedNormalized) {
    if (selectedNormalized.empty()) return true;
    std::string norm = normalizeEntryPath(entryPath);
    if (selectedNormalized.find(norm) != selectedNormalized.end()) return true;
    size_t slash = norm.find('/');
    while (slash != std::string::npos) {
        if (selectedNormalized.find(norm.substr(0, slash)) != selectedNormalized.end()) return true;
        slash = norm.find('/', slash + 1);
    }
    return false;
}

static bool equalsIgnoreCaseW(const std::wstring& a, const std::wstring& b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i) {
        wchar_t ca = a[i] == L'/' ? L'\\' : static_cast<wchar_t>(std::towlower(a[i]));
        wchar_t cb = b[i] == L'/' ? L'\\' : static_cast<wchar_t>(std::towlower(b[i]));
        if (ca != cb) return false;
    }
    return true;
}

struct CoreUnrarUserData {
    std::wstring password;
    std::vector<std::wstring> orderedVolumes;
    size_t nextVolumeIndex = 1;
    angitq_progress_cb cb = nullptr;
    void* userData = nullptr;
    uint64_t totalExpectedBytes = 0;
    uint64_t extractedBytes = 0;
    uint64_t totalExpectedFiles = 0;
    uint64_t processedFiles = 0;
    float lastProgress = 0.0f;
    std::string currentFileUtf8;
    std::atomic<bool> cancelled{ false };
    int volumeChangeAttempts = 0;
    std::chrono::steady_clock::time_point lastEmit = std::chrono::steady_clock::now() - std::chrono::milliseconds(500);
};

static int CALLBACK coreUnrarCallback(UINT msg, LPARAM userData, LPARAM p1, LPARAM p2) {
    auto* ud = reinterpret_cast<CoreUnrarUserData*>(userData);
    if (msg == UCM_NEEDPASSWORDW && p1 != 0 && ud != nullptr) {
        if (ud->password.empty()) return -1;
        wchar_t* buf = reinterpret_cast<wchar_t*>(p1);
        int bufLen = static_cast<int>(p2);
        if (bufLen > 0) {
            std::wcsncpy(buf, ud->password.c_str(), static_cast<size_t>(bufLen - 1));
            buf[bufLen - 1] = L'\0';
        }
        return 0;
    }
    if (msg == UCM_CHANGEVOLUMEW && p1 != 0) {
        int maxAttempts = ud ? static_cast<int>((std::max)(static_cast<size_t>(64), ud->orderedVolumes.size() * 4)) : 64;
        if (ud && ++ud->volumeChangeAttempts > maxAttempts) return -1;
        wchar_t* volBuf = reinterpret_cast<wchar_t*>(p1);
        if (p2 == RAR_VOL_NOTIFY) {
            if (ud && !ud->orderedVolumes.empty() && ud->nextVolumeIndex < ud->orderedVolumes.size()) {
                std::wstring notified(volBuf);
                if (equalsIgnoreCaseW(notified, ud->orderedVolumes[ud->nextVolumeIndex])) {
                    ud->nextVolumeIndex++;
                } else {
                    for (size_t idx = ud->nextVolumeIndex; idx < ud->orderedVolumes.size(); ++idx) {
                        if (equalsIgnoreCaseW(notified, ud->orderedVolumes[idx])) {
                            ud->nextVolumeIndex = idx + 1;
                            break;
                        }
                    }
                }
            }
            return 1;
        }
        if (p2 == RAR_VOL_ASK) {
            if (ud && !ud->orderedVolumes.empty() && ud->nextVolumeIndex < ud->orderedVolumes.size()) {
                const std::wstring& nextVol = ud->orderedVolumes[ud->nextVolumeIndex++];
                constexpr size_t kMaxVolBuf = 2047;
                std::wcsncpy(volBuf, nextVol.c_str(), kMaxVolBuf);
                volBuf[kMaxVolBuf] = L'\0';
                return 1;
            }
            return -1;
        }
        return 1;
    }
    if (msg == UCM_PROCESSDATA && ud != nullptr && p2 > 0) {
        if (ud->cancelled.load()) return -1;
        ud->extractedBytes += static_cast<uint64_t>(p2);
        if (ud->cb) {
            auto now = std::chrono::steady_clock::now();
            if (std::chrono::duration_cast<std::chrono::milliseconds>(now - ud->lastEmit).count() >= 60) {
                ud->lastEmit = now;
                float p = 0.0f;
                if (ud->totalExpectedBytes > 0) {
                    p = static_cast<float>(static_cast<double>(ud->extractedBytes) / static_cast<double>(ud->totalExpectedBytes));
                } else if (ud->totalExpectedFiles > 0) {
                    p = static_cast<float>(static_cast<double>(ud->processedFiles) / static_cast<double>(ud->totalExpectedFiles));
                }
                if (p < ud->lastProgress) p = ud->lastProgress;
                if (p > 0.99f) p = 0.99f;
                ud->lastProgress = p;
                if (ud->cb(p, ud->currentFileUtf8.c_str(), ud->userData) != 0) {
                    ud->cancelled.store(true);
                    return -1;
                }
            }
        }
        return 1;
    }
    return 1;
}

#ifdef _WIN32
static HICON extractShellExtraLargeIcon(const std::wstring& wPath) {
    SHFILEINFOW sfi{};
    if (SHGetFileInfoW(wPath.c_str(), 0, &sfi, sizeof(sfi), SHGFI_SYSICONINDEX) != 0) {
        IImageList* pImgList = nullptr;
        HRESULT hr = SHGetImageList(SHIL_EXTRALARGE, kIID_IImageList, reinterpret_cast<void**>(&pImgList));
        if (SUCCEEDED(hr) && pImgList) {
            HICON hIcon = nullptr;
            HRESULT hrIcon = pImgList->GetIcon(sfi.iIcon, ILD_TRANSPARENT, &hIcon);
            pImgList->Release();
            if (SUCCEEDED(hrIcon) && hIcon) return hIcon;
        }
    }
    SHFILEINFOW sfiFallback{};
    if (SHGetFileInfoW(wPath.c_str(), 0, &sfiFallback, sizeof(sfiFallback), SHGFI_ICON | SHGFI_LARGEICON) != 0) {
        return sfiFallback.hIcon;
    }
    return nullptr;
}

static bool renderHIconToArgb(HICON hIcon, int size, uint32_t* outPixels) {
    if (!hIcon || !outPixels || size <= 0 || size > 256) return false;
    BITMAPINFO bmi{};
    bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bmi.bmiHeader.biWidth = size;
    bmi.bmiHeader.biHeight = -size;
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    bmi.bmiHeader.biCompression = BI_RGB;

    HDC screenDc = GetDC(nullptr);
    if (!screenDc) return false;
    HDC memDc = CreateCompatibleDC(screenDc);
    if (!memDc) { ReleaseDC(nullptr, screenDc); return false; }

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

    bool hasAlpha = false, hasColor = false;
    for (size_t i = 0; i < pixelCount; ++i) {
        if ((px[i] & 0xFF000000u) != 0) hasAlpha = true;
        if ((px[i] & 0x00FFFFFFu) != 0) hasColor = true;
    }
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
                px[i] = ((mpx[i] & 0x00FFFFFFu) == 0x00FFFFFFu) ? 0x00000000u : (0xFF000000u | (px[i] & 0x00FFFFFFu));
            }
            DeleteObject(hMaskDib);
        }
    }
    std::memcpy(outPixels, px, pixelCount * sizeof(uint32_t));
    DeleteObject(hDib);
    DeleteDC(memDc);
    ReleaseDC(nullptr, screenDc);
    return drawn != FALSE && (hasAlpha || hasColor);
}
#endif

} // namespace

extern "C" {

ANGITQ_API const char* ANGITQ_CALL angitq_get_7z_version(void) {
    return MY_VERSION_NUMBERS;
}

ANGITQ_API const char* ANGITQ_CALL angitq_get_bit7z_version(void) {
    return "4.1.0";
}

ANGITQ_API const char* ANGITQ_CALL angitq_get_unrar_version(void) {
    static char verBuf[64];
    std::snprintf(verBuf, sizeof(verBuf), "%d.%02d", RARVER_MAJOR, RARVER_MINOR);
    return verBuf;
}

ANGITQ_API void ANGITQ_CALL angitq_set_zip_codepage(uint32_t codepage) {
    LegacyEncoding::SetGlobalZipCodePage(codepage);
}

static uint32_t getArchOptimalThreads(bool heavyLzma) {
    unsigned int hw = std::thread::hardware_concurrency();
    if (hw == 0) hw = 4;
#if defined(_M_ARM64) || defined(__aarch64__)
    // Snapdragon X / Windows ARM64: optimal thread cap prevents L3/memory-bus contention
    unsigned int cap = heavyLzma ? 8u : 12u;
#else
    // x64 multi-core CPUs: scale cleanly across P/E cores
    unsigned int cap = heavyLzma ? 12u : 16u;
#endif
    unsigned int res = (std::min)(hw, cap);
    return res < 1u ? 1u : static_cast<uint32_t>(res);
}

static bool supportsMultiThreadDecode(const bit7z::BitInFormat* fmt) {
    return fmt == &bit7z::BitFormat::SevenZip ||
           fmt == &bit7z::BitFormat::Xz ||
           fmt == &bit7z::BitFormat::BZip2;
}

static bool isZipEncToken(const std::string& s) {
    return s == "AES256" || s == "AES-256" || s == "aes256" ||
           s == "AES128" || s == "AES-128" || s == "aes128" ||
           s == "ZipCrypto" || s == "zipcrypto" || s == "STANDARD" || s == "standard";
}

ANGITQ_API int ANGITQ_CALL angitq_decompress(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string archivePath = safeCStr(archive_path_utf8);
        std::string destDir = safeCStr(dest_dir_utf8);
        std::string pwd = safeCStr(password_utf8);

        CoreCallbackState st{};
        st.cb = progress_cb;
        st.userData = user_data;

        // Single-open extraction via BitArchiveReader avoids opening archive headers twice
        // and allows enabling multi-threaded decoding (mt) for 7z/XZ/BZip2 on x64 & ARM64.
        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, archivePath, *fmt, pwd);
        } else {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, archivePath, *fmt);
        }
        try {
            st.expectedItems = reader->filesCount() > 0 ? reader->filesCount() : reader->itemsCount();
            st.totalSize = reader->size();
        } catch (...) {}

        if (supportsMultiThreadDecode(fmt)) {
            uint32_t decThreads = getArchOptimalThreads(fmt != &bit7z::BitFormat::BZip2);
            try { reader->useFormatProperty(L"mt", decThreads); } catch (...) {}
        }

        reader->setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        reader->setTotalCallback([&](uint64_t total) {
            if (total > 0) {
                st.totalSize = total;
                st.hasAuthoritativeTotal = true;
            }
        });
        reader->setProgressCallback([&](uint64_t processed) -> bool {
            st.processedSize = processed;
            return st.emit(false);
        });
        reader->setFileCallback([&](const std::string& file) {
            st.processedItems++;
            st.currentFile = file;
            st.emit(false);
        });
        reader->extractTo(destDir);
        if (st.cancelled.load()) return 1;
        if (progress_cb) progress_cb(1.0f, "", user_data);
        return 0;
    } catch (const bit7z::BitException& ex) {
        if (ex.code().value() == static_cast<int>(E_ABORT)) return 1;
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown native decompression error");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_compress(
    const char* const* src_paths_utf8,
    int src_count,
    const char* dest_archive_utf8,
    const char* format_name_utf8,
    int level,
    const char* password_utf8,
    int solid,
    uint64_t volume_size,
    uint32_t dict_size,
    const char* method_hint_utf8,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    try {
        if (!src_paths_utf8 || src_count <= 0) {
            writeErrorBuf(err_buf, err_buf_len, "No input files provided");
            return -1;
        }
        auto lib = getSelfBit7zLibrary();
        std::string fmtStr = safeCStr(format_name_utf8);
        const bit7z::BitInOutFormat* fmt = resolveBitOutFormat(fmtStr);
        std::string destPath = safeCStr(dest_archive_utf8);
        std::string pwd = safeCStr(password_utf8);
        std::string methodHint = safeCStr(method_hint_utf8);

        std::string parsedMethod;
        std::string parsedZipEnc;
        size_t pipePos = methodHint.find('|');
        if (pipePos != std::string::npos) {
            parsedMethod = methodHint.substr(0, pipePos);
            parsedZipEnc = methodHint.substr(pipePos + 1);
        } else if (isZipEncToken(methodHint)) {
            parsedZipEnc = methodHint;
        } else {
            parsedMethod = methodHint;
        }

        bit7z::BitFileCompressor compressor{ *lib, *fmt };
        compressor.setOverwriteMode(bit7z::OverwriteMode::Overwrite);

        const bool isTarOrWim = (fmt == &bit7z::BitFormat::Tar || fmt == &bit7z::BitFormat::Wim);
        const bool isGZip = (fmt == &bit7z::BitFormat::GZip);
        const bool isBZip2 = (fmt == &bit7z::BitFormat::BZip2);
        const bool isXz = (fmt == &bit7z::BitFormat::Xz);
        const bool isZip = (fmt == &bit7z::BitFormat::Zip);
        const bool is7z = (fmt == &bit7z::BitFormat::SevenZip);

        // Only apply multi-threading (mt) to formats whose 7-Zip encoder supports it (never GZip/Tar/Wim).
        if (is7z || isZip || isBZip2 || isXz) {
            compressor.setThreadsCount(getArchOptimalThreads(is7z || isXz));
        }

        if (!isTarOrWim && !pwd.empty()) {
            if (fmt->hasFeature(bit7z::FormatFeatures::HeaderEncryption)) {
                compressor.setPassword(pwd, bit7z::EncryptionScope::DataAndHeaders);
            } else if (fmt->hasFeature(bit7z::FormatFeatures::Encryption)) {
                compressor.setPassword(pwd, bit7z::EncryptionScope::DataOnly);
            }
            if (isZip) {
                if (parsedZipEnc == "STANDARD" || parsedZipEnc == "standard" || parsedZipEnc == "ZipCrypto" || parsedZipEnc == "zipcrypto") {
                    compressor.setFormatProperty(L"em", L"ZipCrypto");
                } else if (parsedZipEnc == "AES-128" || parsedZipEnc == "AES128" || parsedZipEnc == "aes128") {
                    compressor.setFormatProperty(L"em", L"AES128");
                } else {
                    compressor.setFormatProperty(L"em", L"AES256");
                }
            }
        }

        int effLevel = level;
        if (effLevel < 0) effLevel = 0;
        if (effLevel > 9) effLevel = 9;
        if (!isTarOrWim && fmt->hasFeature(bit7z::FormatFeatures::CompressionLevel)) {
            const bool isStream = (isGZip || isBZip2 || isXz);
            if (isStream && effLevel <= 0) effLevel = 1;
            bit7z::BitCompressionLevel cl = bit7z::BitCompressionLevel::Normal;
            switch (effLevel) {
                case 0: cl = bit7z::BitCompressionLevel::None; break;
                case 1: case 2: cl = bit7z::BitCompressionLevel::Fastest; break;
                case 3: case 4: cl = bit7z::BitCompressionLevel::Fast; break;
                case 5: case 6: cl = bit7z::BitCompressionLevel::Normal; break;
                case 7: case 8: cl = bit7z::BitCompressionLevel::Max; break;
                case 9: cl = bit7z::BitCompressionLevel::Ultra; break;
                default: cl = bit7z::BitCompressionLevel::Normal; break;
            }
            compressor.setCompressionLevel(cl);
        }

        bit7z::BitCompressionMethod chosenMethod = isZip
            ? (effLevel == 0 ? bit7z::BitCompressionMethod::Copy : bit7z::BitCompressionMethod::Deflate)
            : (effLevel == 0 ? bit7z::BitCompressionMethod::Copy : bit7z::BitCompressionMethod::Lzma2);

        if ((is7z || isZip) && !parsedMethod.empty() && effLevel > 0) {
            std::string ml = parsedMethod;
            std::transform(ml.begin(), ml.end(), ml.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
            if (isZip) {
                if (ml == "deflate") chosenMethod = bit7z::BitCompressionMethod::Deflate;
                else if (ml == "deflate64") chosenMethod = bit7z::BitCompressionMethod::Deflate64;
                else if (ml == "bzip2") chosenMethod = bit7z::BitCompressionMethod::BZip2;
                else if (ml == "lzma") chosenMethod = bit7z::BitCompressionMethod::Lzma;
                else if (ml == "copy" || ml == "store") chosenMethod = bit7z::BitCompressionMethod::Copy;
                // Note: ZIP never accepts LZMA2 or PPMd
            } else if (is7z) {
                if (ml == "lzma2") chosenMethod = bit7z::BitCompressionMethod::Lzma2;
                else if (ml == "lzma") chosenMethod = bit7z::BitCompressionMethod::Lzma;
                else if (ml == "ppmd") chosenMethod = bit7z::BitCompressionMethod::Ppmd;
                else if (ml == "bzip2") chosenMethod = bit7z::BitCompressionMethod::BZip2;
                else if (ml == "deflate") chosenMethod = bit7z::BitCompressionMethod::Deflate;
                else if (ml == "copy" || ml == "store") chosenMethod = bit7z::BitCompressionMethod::Copy;
            }
            try { compressor.setCompressionMethod(chosenMethod); } catch (...) {}
        }

        // Dictionary tuning: only on 7z/XZ with LZMA2/LZMA/PPMd when level > 0
        if (effLevel > 0) {
            const bool methodSupportsDict =
                chosenMethod == bit7z::BitCompressionMethod::Lzma2 ||
                chosenMethod == bit7z::BitCompressionMethod::Lzma ||
                chosenMethod == bit7z::BitCompressionMethod::Ppmd;
            if (is7z && methodSupportsDict) {
                uint32_t effDict = dict_size;
                if (effDict == 0 && chosenMethod != bit7z::BitCompressionMethod::Ppmd) {
                    // Balanced x64/ARM64 defaults prevent slow multi-hundred-MB dict stalls
                    switch (effLevel) {
                        case 1: case 2: effDict = 1u * 1024u * 1024u; break;
                        case 3: case 4: effDict = 4u * 1024u * 1024u; break;
                        case 5: case 6: effDict = 16u * 1024u * 1024u; break;
                        case 7: case 8: effDict = 32u * 1024u * 1024u; break;
                        default:        effDict = 64u * 1024u * 1024u; break;
                    }
                }
                if (effDict >= 65536u) {
                    try { compressor.setDictionarySize(effDict); } catch (...) {}
                }
            } else if (isXz && dict_size >= 65536u && dict_size <= (256u * 1024u * 1024u)) {
                try { compressor.setDictionarySize(dict_size); } catch (...) {}
            }
        }

        if (is7z && fmt->hasFeature(bit7z::FormatFeatures::SolidArchive)) {
            compressor.setSolidMode(solid != 0);
        }
        if (volume_size > 0 && (is7z || isZip)) {
            compressor.setVolumeSize(volume_size);
        }

        std::vector<std::string> inputs;
        inputs.reserve(static_cast<size_t>(src_count));
        for (int i = 0; i < src_count; ++i) {
            if (src_paths_utf8[i]) inputs.emplace_back(src_paths_utf8[i]);
        }

        CoreCallbackState st{};
        st.cb = progress_cb;
        st.userData = user_data;
        computeRecursiveInputStats(inputs, st.totalSize, st.expectedItems);
        if (st.expectedItems == 0) st.expectedItems = inputs.size();
        compressor.setTotalCallback([&](uint64_t total) {
            if (total > 0) {
                st.totalSize = total;
                st.hasAuthoritativeTotal = true;
            }
        });
        compressor.setProgressCallback([&](uint64_t processed) -> bool {
            st.processedSize = processed;
            return st.emit(false);
        });
        compressor.setFileCallback([&](const std::string& file) {
            st.processedItems++;
            st.currentFile = file;
            st.emit(false);
        });

        compressor.compress(inputs, destPath);
        if (st.cancelled.load()) return 1;
        if (progress_cb) progress_cb(1.0f, "", user_data);
        return 0;
    } catch (const bit7z::BitException& ex) {
        if (ex.code().value() == static_cast<int>(E_ABORT)) return 1;
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown native compression error");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_list_entries(
    const char* archive_path_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string pwd = safeCStr(password_utf8);
        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, safeCStr(archive_path_utf8), *fmt, pwd);
        } else {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, safeCStr(archive_path_utf8), *fmt);
        }
        if (entry_cb) {
            for (const auto& item : reader->items()) {
                if (entry_cb(item.path().c_str(), item.size(), item.isDir() ? 1 : 0, user_data) != 0) break;
            }
        }
        return 0;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown error listing archive");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_is_7z_encrypted(const char* archive_path_utf8) {
    try {
        auto lib = getSelfBit7zLibrary();
        bit7z::BitArchiveReader reader{ *lib, safeCStr(archive_path_utf8), bit7z::BitFormat::SevenZip };
        if (reader.hasEncryptedItems()) return 1;
        return 0;
    } catch (const std::exception& ex) {
        return isPasswordErrorMsg(ex.what()) ? 1 : -1;
    } catch (...) {
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_verify_password_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* format_name_utf8,
    const char* password_utf8) {
    try {
        if (!volume_paths_utf8 || volume_count <= 0) return 2;
        std::vector<std::string> parts;
        parts.reserve(static_cast<size_t>(volume_count));
        for (int i = 0; i < volume_count; ++i) {
            if (volume_paths_utf8[i]) parts.emplace_back(volume_paths_utf8[i]);
        }
        CoreMultiVolumeStreamBuf mvBuf(parts);
        if (!mvBuf.isOpen()) return 2;
        std::istream mvStream(&mvBuf);
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string pwd = safeCStr(password_utf8);

        std::unique_ptr<bit7z::BitArchiveReader> reader;
        try {
            if (!pwd.empty()) {
                reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt, pwd);
            } else {
                reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt);
            }
        } catch (const bit7z::BitException& ex) {
            if (isPasswordErrorMsg(ex.what()) || isPasswordErrorMsg(ex.code().message())) {
                return 1;
            }
            mvStream.clear();
            mvStream.seekg(0, std::ios::beg);
            if (bit7z::BitArchiveReader::isHeaderEncrypted(*lib, mvStream, *fmt)) {
                return 1;
            }
            return 2;
        }
        if (!reader->hasEncryptedItems()) return 0;
        if (pwd.empty()) return 1;
        uint32_t probeIdx = UINT32_MAX;
        uint64_t bestSize = UINT64_MAX;
        const bool isSolid = reader->isSolid();
        for (const auto& item : reader->items()) {
            if (item.isDir() || !item.isEncrypted() || item.size() == 0) continue;
            if (isSolid) {
                probeIdx = item.index();
                break;
            }
            if (item.size() < bestSize) {
                bestSize = item.size();
                probeIdx = item.index();
                if (bestSize <= 65536) break;
            }
        }
        if (probeIdx == UINT32_MAX) return 0;
        bool abortedEarly = false;
        reader->setProgressCallback([&abortedEarly](uint64_t processed) -> bool {
            if (processed >= (2ULL * 1024ULL * 1024ULL)) {
                abortedEarly = true;
                return false;
            }
            return true;
        });
        try {
            reader->testItem(probeIdx);
            return 0;
        } catch (const bit7z::BitException& ex) {
            if (abortedEarly) return 0;
            return (isPasswordErrorMsg(ex.what()) || isPasswordErrorMsg(ex.code().message())) ? 1 : 2;
        }
    } catch (const std::exception& ex) {
        return isPasswordErrorMsg(ex.what()) ? 1 : 2;
    } catch (...) {
        return 2;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_decompress_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        if (!volume_paths_utf8 || volume_count <= 0) {
            writeErrorBuf(err_buf, err_buf_len, "No volume paths provided");
            return -1;
        }
        std::vector<std::string> parts;
        parts.reserve(static_cast<size_t>(volume_count));
        for (int i = 0; i < volume_count; ++i) {
            if (volume_paths_utf8[i]) parts.emplace_back(volume_paths_utf8[i]);
        }
        CoreMultiVolumeStreamBuf mvBuf(parts);
        if (!mvBuf.isOpen()) {
            writeErrorBuf(err_buf, err_buf_len, "Failed to open multi-volume files");
            return -1;
        }
        std::istream mvStream(&mvBuf);
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string pwd = safeCStr(password_utf8);

        CoreCallbackState st{};
        st.cb = progress_cb;
        st.userData = user_data;
        st.totalSize = mvBuf.totalSize();

        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt, pwd);
        } else {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt);
        }
        try {
            st.expectedItems = reader->filesCount() > 0 ? reader->filesCount() : reader->itemsCount();
            if (reader->size() > 0) st.totalSize = reader->size();
        } catch (...) {}

        if (supportsMultiThreadDecode(fmt)) {
            uint32_t decThreads = getArchOptimalThreads(fmt != &bit7z::BitFormat::BZip2);
            try { reader->useFormatProperty(L"mt", decThreads); } catch (...) {}
        }

        reader->setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        reader->setTotalCallback([&](uint64_t total) {
            if (total > 0) {
                st.totalSize = total;
                st.hasAuthoritativeTotal = true;
            }
        });
        reader->setProgressCallback([&](uint64_t processed) -> bool {
            st.processedSize = processed;
            return st.emit(false);
        });
        reader->setFileCallback([&](const std::string& file) {
            st.processedItems++;
            st.currentFile = file;
            st.emit(false);
        });

        reader->extractTo(safeCStr(dest_dir_utf8));
        if (st.cancelled.load()) return 1;
        if (progress_cb) progress_cb(1.0f, "", user_data);
        return 0;
    } catch (const bit7z::BitException& ex) {
        if (ex.code().value() == static_cast<int>(E_ABORT)) return 1;
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown multi-volume decompression error");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_list_entries_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        if (!volume_paths_utf8 || volume_count <= 0) return -1;
        std::vector<std::string> parts;
        for (int i = 0; i < volume_count; ++i) {
            if (volume_paths_utf8[i]) parts.emplace_back(volume_paths_utf8[i]);
        }
        CoreMultiVolumeStreamBuf mvBuf(parts);
        if (!mvBuf.isOpen()) return -1;
        std::istream mvStream(&mvBuf);
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string pwd = safeCStr(password_utf8);
        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt, pwd);
        } else {
            reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt);
        }
        if (entry_cb) {
            for (const auto& item : reader->items()) {
                if (entry_cb(item.path().c_str(), item.size(), item.isDir() ? 1 : 0, user_data) != 0) break;
            }
        }
        return 0;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown error listing multi-volume archive");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_extract_selected(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    if (!selected_names_utf8 || selected_count <= 0) {
        return angitq_decompress(archive_path_utf8, dest_dir_utf8, format_name_utf8, password_utf8, codepage, progress_cb, user_data, err_buf, err_buf_len);
    }
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        std::unordered_set<std::string> selectedSet;
        selectedSet.reserve(static_cast<size_t>(selected_count));
        for (int i = 0; i < selected_count; ++i) {
            if (selected_names_utf8[i]) {
                std::string norm = normalizeEntryPath(selected_names_utf8[i]);
                if (!norm.empty()) selectedSet.insert(std::move(norm));
            }
        }
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string archivePath = safeCStr(archive_path_utf8);
        std::string destDir = safeCStr(dest_dir_utf8);
        std::string pwd = safeCStr(password_utf8);

        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) reader = std::make_unique<bit7z::BitArchiveReader>(*lib, archivePath, *fmt, pwd);
        else reader = std::make_unique<bit7z::BitArchiveReader>(*lib, archivePath, *fmt);

        std::vector<uint32_t> indices;
        CoreCallbackState st{};
        st.cb = progress_cb;
        st.userData = user_data;
        for (const auto& item : reader->items()) {
            if (matchesSelectedEntries(item.path(), selectedSet)) {
                indices.push_back(item.index());
                if (!item.isDir()) { st.expectedItems++; st.totalSize += item.size(); }
            }
        }
        if (indices.empty()) {
            writeErrorBuf(err_buf, err_buf_len, "No matching entries found in archive");
            return -1;
        }
        if (supportsMultiThreadDecode(fmt)) {
            uint32_t decThreads = getArchOptimalThreads(fmt != &bit7z::BitFormat::BZip2);
            try { reader->useFormatProperty(L"mt", decThreads); } catch (...) {}
        }
        reader->setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        reader->setTotalCallback([&](uint64_t total) { if (total > 0) { st.totalSize = total; st.hasAuthoritativeTotal = true; } });
        reader->setProgressCallback([&](uint64_t processed) -> bool { st.processedSize = processed; return st.emit(false); });
        reader->setFileCallback([&](const std::string& file) { st.processedItems++; st.currentFile = file; st.emit(false); });
        reader->extractTo(destDir, indices);
        if (st.cancelled.load()) return 1;
        if (progress_cb) progress_cb(1.0f, "", user_data);
        return 0;
    } catch (const bit7z::BitException& ex) {
        if (ex.code().value() == static_cast<int>(E_ABORT)) return 1;
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown selective extraction error");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_extract_selected_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
    if (!selected_names_utf8 || selected_count <= 0) {
        return angitq_decompress_multivolume(volume_paths_utf8, volume_count, dest_dir_utf8, format_name_utf8, password_utf8, codepage, progress_cb, user_data, err_buf, err_buf_len);
    }
    LegacyEncoding::ScopedCodePage scopedCp(codepage);
    try {
        if (!volume_paths_utf8 || volume_count <= 0) { writeErrorBuf(err_buf, err_buf_len, "No volume paths provided"); return -1; }
        std::vector<std::string> parts;
        parts.reserve(static_cast<size_t>(volume_count));
        for (int i = 0; i < volume_count; ++i) if (volume_paths_utf8[i]) parts.emplace_back(volume_paths_utf8[i]);
        std::unordered_set<std::string> selectedSet;
        selectedSet.reserve(static_cast<size_t>(selected_count));
        for (int i = 0; i < selected_count; ++i) {
            if (selected_names_utf8[i]) {
                std::string norm = normalizeEntryPath(selected_names_utf8[i]);
                if (!norm.empty()) selectedSet.insert(std::move(norm));
            }
        }
        CoreMultiVolumeStreamBuf mvBuf(parts);
        if (!mvBuf.isOpen()) { writeErrorBuf(err_buf, err_buf_len, "Failed to open multi-volume files"); return -1; }
        std::istream mvStream(&mvBuf);
        auto lib = getSelfBit7zLibrary();
        const bit7z::BitInFormat* fmt = resolveBitInFormat(safeCStr(format_name_utf8));
        std::string pwd = safeCStr(password_utf8);

        std::unique_ptr<bit7z::BitArchiveReader> reader;
        if (!pwd.empty()) reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt, pwd);
        else reader = std::make_unique<bit7z::BitArchiveReader>(*lib, mvStream, *fmt);

        std::vector<uint32_t> indices;
        CoreCallbackState st{};
        st.cb = progress_cb;
        st.userData = user_data;
        for (const auto& item : reader->items()) {
            if (matchesSelectedEntries(item.path(), selectedSet)) {
                indices.push_back(item.index());
                if (!item.isDir()) { st.expectedItems++; st.totalSize += item.size(); }
            }
        }
        if (indices.empty()) { writeErrorBuf(err_buf, err_buf_len, "No matching entries found in multi-volume archive"); return -1; }
        if (supportsMultiThreadDecode(fmt)) {
            uint32_t decThreads = getArchOptimalThreads(fmt != &bit7z::BitFormat::BZip2);
            try { reader->useFormatProperty(L"mt", decThreads); } catch (...) {}
        }
        reader->setOverwriteMode(bit7z::OverwriteMode::Overwrite);
        reader->setTotalCallback([&](uint64_t total) { if (total > 0) { st.totalSize = total; st.hasAuthoritativeTotal = true; } });
        reader->setProgressCallback([&](uint64_t processed) -> bool { st.processedSize = processed; return st.emit(false); });
        reader->setFileCallback([&](const std::string& file) { st.processedItems++; st.currentFile = file; st.emit(false); });
        reader->extractTo(safeCStr(dest_dir_utf8), indices);
        if (st.cancelled.load()) return 1;
        if (progress_cb) progress_cb(1.0f, "", user_data);
        return 0;
    } catch (const bit7z::BitException& ex) {
        if (ex.code().value() == static_cast<int>(E_ABORT)) return 1;
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (const std::exception& ex) {
        writeErrorBuf(err_buf, err_buf_len, ex.what());
        return -1;
    } catch (...) {
        writeErrorBuf(err_buf, err_buf_len, "Unknown multi-volume selective extraction error");
        return -1;
    }
}

ANGITQ_API int ANGITQ_CALL angitq_rar_is_encrypted(const char* archive_path_utf8, int64_t start_offset) {
#ifdef _WIN32
    ScopedRarStartOffset guard(start_offset);
    std::wstring wPath = utf8ToWstring(safeCStr(archive_path_utf8));
    CoreUnrarUserData ud{};
    RAROpenArchiveDataEx od{};
    od.ArcNameW = const_cast<wchar_t*>(wPath.c_str());
    od.OpenMode = RAR_OM_LIST;
    od.Callback = coreUnrarCallback;
    od.UserData = reinterpret_cast<LPARAM>(&ud);
    HANDLE h = RAROpenArchiveEx(&od);
    if (!h) {
        return (od.OpenResult == ERAR_MISSING_PASSWORD || od.OpenResult == ERAR_BAD_PASSWORD) ? 1 : 0;
    }
    if ((od.Flags & ROADF_ENCHEADERS) != 0) {
        RARCloseArchive(h);
        return 1;
    }
    RARHeaderDataEx hdr{};
    int res;
    int encrypted = 0;
    while ((res = RARReadHeaderEx(h, &hdr)) == 0) {
        if ((hdr.Flags & RHDF_ENCRYPTED) != 0) { encrypted = 1; break; }
        int pr = RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
        if (pr == ERAR_MISSING_PASSWORD || pr == ERAR_BAD_PASSWORD) { encrypted = 1; break; }
        if (pr != 0) break;
    }
    if (res == ERAR_MISSING_PASSWORD || res == ERAR_BAD_PASSWORD) encrypted = 1;
    RARCloseArchive(h);
    return encrypted;
#else
    (void)archive_path_utf8; (void)start_offset; return 0;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_rar_list_entries(
    const char* archive_path_utf8,
    const char* password_utf8,
    int64_t start_offset,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
#ifdef _WIN32
    ScopedRarStartOffset guard(start_offset);
    std::wstring wPath = utf8ToWstring(safeCStr(archive_path_utf8));
    CoreUnrarUserData ud{};
    ud.password = utf8ToWstring(safeCStr(password_utf8));
    RAROpenArchiveDataEx od{};
    od.ArcNameW = const_cast<wchar_t*>(wPath.c_str());
    od.OpenMode = RAR_OM_LIST;
    od.Callback = coreUnrarCallback;
    od.UserData = reinterpret_cast<LPARAM>(&ud);
    HANDLE h = RAROpenArchiveEx(&od);
    if (!h) {
        writeErrorBuf(err_buf, err_buf_len, "RAROpenArchiveEx failed code=" + std::to_string(od.OpenResult));
        return od.OpenResult;
    }
    RARHeaderDataEx hdr{};
    int res;
    while ((res = RARReadHeaderEx(h, &hdr)) == 0) {
        uint64_t sz = (static_cast<uint64_t>(hdr.UnpSizeHigh) << 32) | static_cast<uint64_t>(hdr.UnpSize);
        int isDir = ((hdr.Flags & RHDF_DIRECTORY) != 0) ? 1 : 0;
        std::string nameUtf8 = wstringToUtf8(hdr.FileNameW);
        if (entry_cb && entry_cb(nameUtf8.c_str(), sz, isDir, user_data) != 0) break;
        RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
    }
    RARCloseArchive(h);
    return (res == ERAR_END_ARCHIVE || res == 0) ? 0 : res;
#else
    (void)archive_path_utf8; (void)password_utf8; (void)start_offset; (void)entry_cb; (void)user_data; (void)err_buf; (void)err_buf_len;
    return -1;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_rar_extract(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* password_utf8,
    int64_t start_offset,
    angitq_progress_cb progress_cb,
    void* user_data) {
#ifdef _WIN32
    ScopedRarStartOffset guard(start_offset);
    std::wstring wPath = utf8ToWstring(safeCStr(archive_path_utf8));
    std::wstring wDest = utf8ToWstring(safeCStr(dest_dir_utf8));
    CoreUnrarUserData ud{};
    ud.password = utf8ToWstring(safeCStr(password_utf8));
    ud.cb = progress_cb;
    ud.userData = user_data;

    // Quick pre-scan for total uncompressed bytes & file count
    {
        RAROpenArchiveDataEx scanOd{};
        scanOd.ArcNameW = const_cast<wchar_t*>(wPath.c_str());
        scanOd.OpenMode = RAR_OM_LIST;
        scanOd.Callback = coreUnrarCallback;
        scanOd.UserData = reinterpret_cast<LPARAM>(&ud);
        if (HANDLE sh = RAROpenArchiveEx(&scanOd)) {
            RARHeaderDataEx shdr{};
            while (RARReadHeaderEx(sh, &shdr) == 0) {
                if ((shdr.Flags & RHDF_DIRECTORY) == 0) {
                    ud.totalExpectedFiles++;
                    ud.totalExpectedBytes += (static_cast<uint64_t>(shdr.UnpSizeHigh) << 32) | static_cast<uint64_t>(shdr.UnpSize);
                }
                RARProcessFile(sh, RAR_SKIP, nullptr, nullptr);
            }
            RARCloseArchive(sh);
        }
    }

    RAROpenArchiveDataEx od{};
    od.ArcNameW = const_cast<wchar_t*>(wPath.c_str());
    od.OpenMode = RAR_OM_EXTRACT;
    od.Callback = coreUnrarCallback;
    od.UserData = reinterpret_cast<LPARAM>(&ud);
    HANDLE h = RAROpenArchiveEx(&od);
    if (!h) return od.OpenResult;

    RARHeaderDataEx hdr{};
    int res = 0;
    int procRes = 0;
    while ((res = RARReadHeaderEx(h, &hdr)) == 0) {
        ud.currentFileUtf8 = wstringToUtf8(hdr.FileNameW);
        procRes = RARProcessFileW(h, RAR_EXTRACT, const_cast<wchar_t*>(wDest.c_str()), nullptr);
        if (ud.cancelled.load()) {
            RARCloseArchive(h);
            return -999;
        }
        if (procRes != 0) break;
        if ((hdr.Flags & RHDF_DIRECTORY) == 0) {
            ud.processedFiles++;
            if (ud.cb) {
                auto now = std::chrono::steady_clock::now();
                if (std::chrono::duration_cast<std::chrono::milliseconds>(now - ud.lastEmit).count() >= 60) {
                    ud.lastEmit = now;
                    float p = 0.0f;
                    if (ud.totalExpectedBytes > 0)
                        p = static_cast<float>(static_cast<double>(ud.extractedBytes) / static_cast<double>(ud.totalExpectedBytes));
                    else if (ud.totalExpectedFiles > 0)
                        p = static_cast<float>(static_cast<double>(ud.processedFiles) / static_cast<double>(ud.totalExpectedFiles));
                    if (p < ud.lastProgress) p = ud.lastProgress;
                    if (p > 0.99f) p = 0.99f;
                    ud.lastProgress = p;
                    if (ud.cb(p, ud.currentFileUtf8.c_str(), ud.userData) != 0) {
                        ud.cancelled.store(true);
                        RARCloseArchive(h);
                        return -999;
                    }
                }
            }
        }
    }
    RARCloseArchive(h);
    if (procRes != 0) return procRes;
    if (res != 0 && res != ERAR_END_ARCHIVE) return res;
    if (progress_cb) progress_cb(1.0f, "", user_data);
    return 0;
#else
    (void)archive_path_utf8; (void)dest_dir_utf8; (void)password_utf8; (void)start_offset; (void)progress_cb; (void)user_data;
    return -1;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_rar_list_entries_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* password_utf8,
    int64_t start_offset,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len) {
#ifdef _WIN32
    if (!volume_paths_utf8 || volume_count <= 0 || !volume_paths_utf8[0]) { writeErrorBuf(err_buf, err_buf_len, "No RAR volume paths provided"); return -1; }
    ScopedRarStartOffset guard(start_offset);
    CoreUnrarUserData ud{};
    ud.password = utf8ToWstring(safeCStr(password_utf8));
    ud.orderedVolumes.reserve(static_cast<size_t>(volume_count));
    for (int i = 0; i < volume_count; ++i) if (volume_paths_utf8[i]) ud.orderedVolumes.push_back(utf8ToWstring(volume_paths_utf8[i]));
    if (ud.orderedVolumes.empty()) return -1;
    ud.nextVolumeIndex = 1;

    RAROpenArchiveDataEx od{};
    od.ArcNameW = const_cast<wchar_t*>(ud.orderedVolumes[0].c_str());
    od.OpenMode = RAR_OM_LIST;
    od.Callback = coreUnrarCallback;
    od.UserData = reinterpret_cast<LPARAM>(&ud);
    HANDLE h = RAROpenArchiveEx(&od);
    if (!h) { writeErrorBuf(err_buf, err_buf_len, "RAROpenArchiveEx failed code=" + std::to_string(od.OpenResult)); return od.OpenResult; }
    RARHeaderDataEx hdr{};
    int res;
    while ((res = RARReadHeaderEx(h, &hdr)) == 0) {
        uint64_t sz = (static_cast<uint64_t>(hdr.UnpSizeHigh) << 32) | static_cast<uint64_t>(hdr.UnpSize);
        int isDir = ((hdr.Flags & RHDF_DIRECTORY) != 0) ? 1 : 0;
        std::string nameUtf8 = wstringToUtf8(hdr.FileNameW);
        if (entry_cb && entry_cb(nameUtf8.c_str(), sz, isDir, user_data) != 0) break;
        RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
    }
    RARCloseArchive(h);
    return (res == ERAR_END_ARCHIVE || res == 0) ? 0 : res;
#else
    (void)volume_paths_utf8; (void)volume_count; (void)password_utf8; (void)start_offset; (void)entry_cb; (void)user_data; (void)err_buf; (void)err_buf_len;
    return -1;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_rar_extract_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* password_utf8,
    int64_t start_offset,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data) {
#ifdef _WIN32
    if (!volume_paths_utf8 || volume_count <= 0 || !volume_paths_utf8[0]) return -1;
    ScopedRarStartOffset guard(start_offset);
    std::wstring wDest = utf8ToWstring(safeCStr(dest_dir_utf8));
    CoreUnrarUserData ud{};
    ud.password = utf8ToWstring(safeCStr(password_utf8));
    ud.cb = progress_cb;
    ud.userData = user_data;
    ud.orderedVolumes.reserve(static_cast<size_t>(volume_count));
    for (int i = 0; i < volume_count; ++i) if (volume_paths_utf8[i]) ud.orderedVolumes.push_back(utf8ToWstring(volume_paths_utf8[i]));
    if (ud.orderedVolumes.empty()) return -1;

    std::unordered_set<std::string> selectedSet;
    if (selected_names_utf8 && selected_count > 0) {
        selectedSet.reserve(static_cast<size_t>(selected_count));
        for (int i = 0; i < selected_count; ++i) {
            if (selected_names_utf8[i]) {
                std::string norm = normalizeEntryPath(selected_names_utf8[i]);
                if (!norm.empty()) selectedSet.insert(std::move(norm));
            }
        }
    }

    {
        ud.nextVolumeIndex = 1;
        ud.volumeChangeAttempts = 0;
        RAROpenArchiveDataEx scanOd{};
        scanOd.ArcNameW = const_cast<wchar_t*>(ud.orderedVolumes[0].c_str());
        scanOd.OpenMode = RAR_OM_LIST;
        scanOd.Callback = coreUnrarCallback;
        scanOd.UserData = reinterpret_cast<LPARAM>(&ud);
        if (HANDLE sh = RAROpenArchiveEx(&scanOd)) {
            RARHeaderDataEx shdr{};
            while (RARReadHeaderEx(sh, &shdr) == 0) {
                std::string nameUtf8 = wstringToUtf8(shdr.FileNameW);
                if ((shdr.Flags & RHDF_DIRECTORY) == 0 && matchesSelectedEntries(nameUtf8, selectedSet)) {
                    ud.totalExpectedFiles++;
                    ud.totalExpectedBytes += (static_cast<uint64_t>(shdr.UnpSizeHigh) << 32) | static_cast<uint64_t>(shdr.UnpSize);
                }
                RARProcessFile(sh, RAR_SKIP, nullptr, nullptr);
            }
            RARCloseArchive(sh);
        }
    }

    ud.nextVolumeIndex = 1;
    ud.volumeChangeAttempts = 0;
    RAROpenArchiveDataEx od{};
    od.ArcNameW = const_cast<wchar_t*>(ud.orderedVolumes[0].c_str());
    od.OpenMode = RAR_OM_EXTRACT;
    od.Callback = coreUnrarCallback;
    od.UserData = reinterpret_cast<LPARAM>(&ud);
    HANDLE h = RAROpenArchiveEx(&od);
    if (!h) return od.OpenResult;

    RARHeaderDataEx hdr{};
    int res = 0, procRes = 0;
    while ((res = RARReadHeaderEx(h, &hdr)) == 0) {
        ud.currentFileUtf8 = wstringToUtf8(hdr.FileNameW);
        bool want = matchesSelectedEntries(ud.currentFileUtf8, selectedSet);
        procRes = want
            ? RARProcessFileW(h, RAR_EXTRACT, const_cast<wchar_t*>(wDest.c_str()), nullptr)
            : RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
        if (ud.cancelled.load()) { RARCloseArchive(h); return -999; }
        if (procRes != 0) break;
        if (want && (hdr.Flags & RHDF_DIRECTORY) == 0) {
            ud.processedFiles++;
            if (ud.cb) {
                auto now = std::chrono::steady_clock::now();
                if (std::chrono::duration_cast<std::chrono::milliseconds>(now - ud.lastEmit).count() >= 60) {
                    ud.lastEmit = now;
                    float p = 0.0f;
                    if (ud.totalExpectedBytes > 0) p = static_cast<float>(static_cast<double>(ud.extractedBytes) / static_cast<double>(ud.totalExpectedBytes));
                    else if (ud.totalExpectedFiles > 0) p = static_cast<float>(static_cast<double>(ud.processedFiles) / static_cast<double>(ud.totalExpectedFiles));
                    if (p < ud.lastProgress) p = ud.lastProgress;
                    if (p > 0.99f) p = 0.99f;
                    ud.lastProgress = p;
                    if (ud.cb(p, ud.currentFileUtf8.c_str(), ud.userData) != 0) { ud.cancelled.store(true); RARCloseArchive(h); return -999; }
                }
            }
        }
    }
    RARCloseArchive(h);
    if (procRes != 0) return procRes;
    if (res != 0 && res != ERAR_END_ARCHIVE) return res;
    if (progress_cb) progress_cb(1.0f, "", user_data);
    return 0;
#else
    (void)volume_paths_utf8; (void)volume_count; (void)dest_dir_utf8; (void)password_utf8; (void)start_offset; (void)selected_names_utf8; (void)selected_count; (void)progress_cb; (void)user_data;
    return -1;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_win_extract_icon_argb(
    const char* file_path_utf8,
    int icon_index,
    int size,
    uint32_t* out_argb) {
#ifdef _WIN32
    if (!file_path_utf8 || !out_argb) return 0;
    int clamped = size < 16 ? 16 : (size > 256 ? 256 : size);
    std::wstring wPath = utf8ToWstring(safeCStr(file_path_utf8));
    if (wPath.empty()) return 0;
    ScopedComInit comInit;
    HICON hIcon = nullptr;
    UINT extracted = PrivateExtractIconsW(wPath.c_str(), icon_index, clamped, clamped, &hIcon, nullptr, 1, LR_DEFAULTCOLOR);
    if (extracted == 0 || !hIcon) {
        hIcon = extractShellExtraLargeIcon(wPath);
    }
    if (!hIcon) return 0;
    bool ok = renderHIconToArgb(hIcon, clamped, out_argb);
    DestroyIcon(hIcon);
    return ok ? 1 : 0;
#else
    (void)file_path_utf8; (void)icon_index; (void)size; (void)out_argb; return 0;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_win_extract_shell_thumbnail_argb(
    const char* file_path_utf8,
    int max_size,
    int* out_width,
    int* out_height,
    uint32_t** out_argb) {
#ifdef _WIN32
    if (!file_path_utf8 || !out_width || !out_height || !out_argb) return 0;
    *out_width = 0; *out_height = 0; *out_argb = nullptr;
    int clamped = max_size < 32 ? 32 : (max_size > 512 ? 512 : max_size);
    std::wstring wPath = utf8ToWstring(safeCStr(file_path_utf8));
    if (wPath.empty()) return 0;
    ScopedComInit comInit;
    IShellItemImageFactory* factory = nullptr;
    HRESULT hr = SHCreateItemFromParsingName(wPath.c_str(), nullptr, IID_PPV_ARGS(&factory));
    if (FAILED(hr) || !factory) return 0;
    SIZE sz{ clamped, clamped };
    HBITMAP hBmp = nullptr;
    hr = factory->GetImage(sz, SIIGBF_THUMBNAILONLY | SIIGBF_BIGGERSIZEOK, &hBmp);
    factory->Release();
    if (FAILED(hr) || !hBmp) return 0;
    BITMAP bm{};
    if (!GetObjectW(hBmp, sizeof(bm), &bm) || bm.bmWidth <= 0 || bm.bmHeight <= 0) {
        DeleteObject(hBmp);
        return 0;
    }
    int w = bm.bmWidth, h = bm.bmHeight;
    size_t count = static_cast<size_t>(w) * static_cast<size_t>(h);
    uint32_t* buf = static_cast<uint32_t*>(std::malloc(count * sizeof(uint32_t)));
    if (!buf) { DeleteObject(hBmp); return 0; }
    BITMAPINFO bmi{};
    bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bmi.bmiHeader.biWidth = w;
    bmi.bmiHeader.biHeight = -h;
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    bmi.bmiHeader.biCompression = BI_RGB;
    HDC hdc = GetDC(nullptr);
    int got = GetDIBits(hdc, hBmp, 0, static_cast<UINT>(h), buf, &bmi, DIB_RGB_COLORS);
    ReleaseDC(nullptr, hdc);
    DeleteObject(hBmp);
    if (got <= 0) { std::free(buf); return 0; }
    bool hasAlpha = false;
    for (size_t i = 0; i < count; ++i) {
        if ((buf[i] & 0xFF000000u) != 0) { hasAlpha = true; break; }
    }
    if (!hasAlpha) {
        for (size_t i = 0; i < count; ++i) buf[i] |= 0xFF000000u;
    }
    *out_width = w;
    *out_height = h;
    *out_argb = buf;
    return 1;
#else
    (void)file_path_utf8; (void)max_size; (void)out_width; (void)out_height; (void)out_argb; return 0;
#endif
}

ANGITQ_API void ANGITQ_CALL angitq_free_buffer(void* ptr) {
    if (ptr) std::free(ptr);
}

ANGITQ_API int ANGITQ_CALL angitq_win_shell_execute_open(const char* file_path_utf8, const char* working_dir_utf8) {
#ifdef _WIN32
    if (!file_path_utf8) return 0;
    std::wstring wPath = utf8ToWstring(safeCStr(file_path_utf8));
    if (wPath.empty()) return 0;
    std::wstring wDir = working_dir_utf8 ? utf8ToWstring(safeCStr(working_dir_utf8)) : L"";
    ScopedComInit comInit;
    auto tryExec = [&](const wchar_t* verb) -> int {
        SHELLEXECUTEINFOW sei{};
        sei.cbSize = sizeof(SHELLEXECUTEINFOW);
        sei.fMask = SEE_MASK_NOASYNC;
        sei.lpVerb = verb;
        sei.lpFile = wPath.c_str();
        sei.lpDirectory = wDir.empty() ? nullptr : wDir.c_str();
        sei.nShow = SW_SHOWNORMAL;
        if (ShellExecuteExW(&sei)) return 1;
        return (GetLastError() == ERROR_CANCELLED) ? 2 : 0;
    };
    int r = tryExec(nullptr);
    return r != 0 ? r : tryExec(L"open");
#else
    (void)file_path_utf8; (void)working_dir_utf8; return 0;
#endif
}

ANGITQ_API int ANGITQ_CALL angitq_win_is_dark_mode(void) {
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
        &size);
    if (st == ERROR_SUCCESS) return (value == 0) ? 1 : 0;
    return -1;
#else
    return -1;
#endif
}

} // extern "C"

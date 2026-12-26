#include "SetupFormat.h"

#include <windows.h>
#include <windowsx.h>
#include <dwmapi.h>
#include <shlobj.h>
#include <shobjidl.h>
#include <shellapi.h>
#include <tlhelp32.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace Gdiplus {
    using std::min;
    using std::max;
}
#include <gdiplus.h>

extern "C" {
#include "7zCrc.h"
#include "Alloc.h"
#include "Bra.h"
#include "Lzma2Dec.h"
}

#define IDI_APPICON     101
#define IDR_APPICON_PNG 102

namespace fs = std::filesystem;
using namespace angitq_setup;

static constexpr const wchar_t* kAppDisplayName = L"AngiTQ工具箱";
static constexpr const wchar_t* kAppVersion     = L"3.0.2";
static constexpr const wchar_t* kAppExeName     = L"AngiTQToolbox.exe";
static constexpr const wchar_t* kUninstallKey   = L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\AngiTQToolbox";
static constexpr const wchar_t* kWndClassName   = L"AngiTQToolboxLiquidGlassSetupWnd";

static constexpr UINT_PTR kAnimTimerId = 1;
static constexpr UINT WM_APP_WORK_DONE = WM_APP + 101;

enum class AppMode {
    Install,
    Uninstall
};

enum class ScreenState {
    InstallWelcome,
    Installing,
    InstallDone,
    UninstallConfirm,
    Uninstalling,
    UninstallDone,
    Error
};

enum class HitId {
    None,
    CloseBtn,
    MinBtn,
    PrimaryBtn,
    SecondaryBtn,
    ToggleCustom,
    BrowseBtn,
    CheckDesktop,
    CheckStartMenu,
    CheckLaunch,
    CheckCleanData
};

struct HitZone {
    HitId id = HitId::None;
    Gdiplus::RectF rect{};
};

// ============================================================================
// Utilities: UTF-8 <-> UTF-16, formatting, file paths, process stop, shortcuts
// ============================================================================

static std::wstring utf8ToWide(const std::string& s) {
    if (s.empty()) return {};
    int needed = MultiByteToWideChar(CP_UTF8, 0, s.data(), (int)s.size(), nullptr, 0);
    std::wstring out(needed, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), (int)s.size(), out.data(), needed);
    return out;
}

static std::wstring formatSizeMB(uint64_t bytes) {
    wchar_t buf[64];
    double mb = (double)bytes / (1024.0 * 1024.0);
    if (mb >= 1024.0) {
        std::swprintf(buf, 64, L"%.2f GB", mb / 1024.0);
    } else if (mb >= 1.0) {
        std::swprintf(buf, 64, L"%.1f MB", mb);
    } else {
        std::swprintf(buf, 64, L"%.0f KB", (double)bytes / 1024.0);
    }
    return buf;
}

static std::wstring getSelfExePath() {
    wchar_t buf[32768];
    DWORD len = GetModuleFileNameW(nullptr, buf, 32768);
    return std::wstring(buf, len);
}

static std::wstring getKnownFolder(REFKNOWNFOLDERID id) {
    PWSTR path = nullptr;
    std::wstring res;
    if (SUCCEEDED(SHGetKnownFolderPath(id, 0, nullptr, &path)) && path) {
        res = path;
        CoTaskMemFree(path);
    }
    return res;
}

static std::wstring getDefaultInstallDir() {
    // Check existing registry InstallLocation first (smooth upgrade!)
    HKEY hKey = nullptr;
    if (RegOpenKeyExW(HKEY_CURRENT_USER, kUninstallKey, 0, KEY_READ, &hKey) == ERROR_SUCCESS) {
        wchar_t val[MAX_PATH * 2]{};
        DWORD sz = sizeof(val);
        DWORD type = 0;
        if (RegQueryValueExW(hKey, L"InstallLocation", nullptr, &type, reinterpret_cast<LPBYTE>(val), &sz) == ERROR_SUCCESS &&
            type == REG_SZ && val[0] != L'\0') {
            RegCloseKey(hKey);
            return std::wstring(val);
        }
        RegCloseKey(hKey);
    }
    std::wstring localApp = getKnownFolder(FOLDERID_LocalAppData);
    if (localApp.empty()) {
        wchar_t envBuf[MAX_PATH]{};
        if (GetEnvironmentVariableW(L"LOCALAPPDATA", envBuf, MAX_PATH) > 0) {
            localApp = envBuf;
        } else {
            localApp = L"C:\\Users\\Public";
        }
    }
    return (fs::path(localApp) / L"AngiTQToolbox").wstring();
}

static bool browseForFolder(HWND owner, const std::wstring& initialPath, std::wstring& outPath) {
    IFileOpenDialog* dlg = nullptr;
    HRESULT hr = CoCreateInstance(CLSID_FileOpenDialog, nullptr, CLSCTX_ALL, IID_PPV_ARGS(&dlg));
    if (FAILED(hr) || !dlg) return false;

    DWORD opts = 0;
    dlg->GetOptions(&opts);
    dlg->SetOptions(opts | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST);
    dlg->SetTitle(L"选择 AngiTQ工具箱 安装位置");

    if (!initialPath.empty()) {
        fs::path p(initialPath);
        while (!p.empty() && !fs::exists(p)) {
            p = p.parent_path();
        }
        if (!p.empty()) {
            IShellItem* initItem = nullptr;
            if (SUCCEEDED(SHCreateItemFromParsingName(p.c_str(), nullptr, IID_PPV_ARGS(&initItem)))) {
                dlg->SetFolder(initItem);
                initItem->Release();
            }
        }
    }

    bool ok = false;
    if (SUCCEEDED(dlg->Show(owner))) {
        IShellItem* item = nullptr;
        if (SUCCEEDED(dlg->GetResult(&item)) && item) {
            PWSTR pszPath = nullptr;
            if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &pszPath)) && pszPath) {
                fs::path chosen(pszPath);
                // Append AngiTQToolbox subfolder if user chose a non-empty root/parent folder
                std::wstring leaf = chosen.filename().wstring();
                std::wstring leafLower = leaf;
                std::transform(leafLower.begin(), leafLower.end(), leafLower.begin(), ::towlower);
                if (leafLower != L"angitqtoolbox") {
                    chosen /= L"AngiTQToolbox";
                }
                outPath = chosen.wstring();
                ok = true;
                CoTaskMemFree(pszPath);
            }
            item->Release();
        }
    }
    dlg->Release();
    return ok;
}

static void terminateRunningApp(const fs::path& installDir) {
    std::wstring targetLower = (installDir / kAppExeName).wstring();
    std::transform(targetLower.begin(), targetLower.end(), targetLower.begin(), ::towlower);

    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return;

    PROCESSENTRY32W pe{};
    pe.dwSize = sizeof(pe);
    if (Process32FirstW(snap, &pe)) {
        do {
            std::wstring exeName = pe.szExeFile;
            std::transform(exeName.begin(), exeName.end(), exeName.begin(), ::towlower);
            if (exeName == L"angitqtoolbox.exe") {
                HANDLE hProc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE | SYNCHRONIZE, FALSE, pe.th32ProcessID);
                if (hProc) {
                    wchar_t fullPath[MAX_PATH * 2]{};
                    DWORD len = MAX_PATH * 2;
                    bool matches = true;
                    if (QueryFullProcessImageNameW(hProc, 0, fullPath, &len)) {
                        std::wstring fullLower(fullPath, len);
                        std::transform(fullLower.begin(), fullLower.end(), fullLower.begin(), ::towlower);
                        matches = (fullLower == targetLower || fullLower.find(L"angitqtoolbox") != std::wstring::npos);
                    }
                    if (matches) {
                        TerminateProcess(hProc, 0);
                        WaitForSingleObject(hProc, 2500);
                    }
                    CloseHandle(hProc);
                }
            }
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
}

static bool createShortcut(
    const fs::path& lnkPath,
    const fs::path& targetPath,
    const std::wstring& args,
    const fs::path& workDir,
    const std::wstring& description,
    const fs::path& iconPath
) {
    IShellLinkW* link = nullptr;
    HRESULT hr = CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&link));
    if (FAILED(hr) || !link) return false;

    link->SetPath(targetPath.c_str());
    if (!args.empty()) link->SetArguments(args.c_str());
    if (!workDir.empty()) link->SetWorkingDirectory(workDir.c_str());
    if (!description.empty()) link->SetDescription(description.c_str());
    if (!iconPath.empty()) link->SetIconLocation(iconPath.c_str(), 0);

    IPersistFile* pf = nullptr;
    bool ok = false;
    if (SUCCEEDED(link->QueryInterface(IID_PPV_ARGS(&pf))) && pf) {
        std::error_code ec;
        if (lnkPath.has_parent_path()) fs::create_directories(lnkPath.parent_path(), ec);
        ok = SUCCEEDED(pf->Save(lnkPath.c_str(), TRUE));
        pf->Release();
    }
    link->Release();
    return ok;
}

static constexpr const wchar_t* kAppPathsKey = L"Software\\Microsoft\\Windows\\CurrentVersion\\App Paths\\AngiTQToolbox.exe";

static std::wstring formatTodayYYYYMMDD() {
    SYSTEMTIME st{};
    GetLocalTime(&st);
    wchar_t buf[16];
    std::swprintf(buf, 16, L"%04u%02u%02u", st.wYear, st.wMonth, st.wDay);
    return buf;
}

static void writeUninstallKeyToHive(HKEY rootHive, REGSAM extraFlags, const fs::path& installDir, uint64_t totalRawBytes) {
    HKEY hKey = nullptr;
    if (RegCreateKeyExW(rootHive, kUninstallKey, 0, nullptr, 0, KEY_WRITE | extraFlags, nullptr, &hKey, nullptr) != ERROR_SUCCESS) {
        return;
    }
    auto writeStr = [&](const wchar_t* name, const std::wstring& val) {
        RegSetValueExW(hKey, name, 0, REG_SZ, reinterpret_cast<const BYTE*>(val.c_str()),
                       static_cast<DWORD>((val.size() + 1) * sizeof(wchar_t)));
    };
    auto writeDword = [&](const wchar_t* name, DWORD val) {
        RegSetValueExW(hKey, name, 0, REG_DWORD, reinterpret_cast<const BYTE*>(&val), sizeof(val));
    };

    fs::path mainExe = installDir / kAppExeName;
    fs::path uninstExe = installDir / L"Uninstall.exe";
    std::wstring uninstPathStr = uninstExe.wstring();
    // Standard Windows UninstallString: quoted executable path with NO extra custom arguments
    // so Windows Settings, Control Panel (appwiz.cpl), Tencent PC Manager, 360, Geek/Revo Uninstaller
    // can all validate and invoke it reliably via CreateProcess or ShellExecute.
    std::wstring quotedUninst = L"\"" + uninstPathStr + L"\"";
    std::wstring quietUninst = quotedUninst + L" /S";

    writeStr(L"DisplayName", kAppDisplayName);
    writeStr(L"DisplayVersion", kAppVersion);
    writeStr(L"Publisher", L"AngiTQ");
    writeStr(L"InstallLocation", installDir.wstring());
    writeStr(L"InstallSource", installDir.wstring());
    writeStr(L"InstallDate", formatTodayYYYYMMDD());
    writeStr(L"DisplayIcon", mainExe.wstring() + L",0");
    writeStr(L"UninstallString", quotedUninst);
    writeStr(L"QuietUninstallString", quietUninst);
    writeStr(L"URLInfoAbout", L"https://github.com/AngiTQ/AngiTQToolbox-Windows");
    writeStr(L"HelpLink", L"https://github.com/AngiTQ/AngiTQToolbox-Windows");
    writeStr(L"Comments", L"AngiTQ工具箱 — 全功能液态玻璃 Windows 桌面套件");
    writeDword(L"VersionMajor", 2);
    writeDword(L"VersionMinor", 0);
    writeDword(L"NoModify", 1);
    writeDword(L"NoRepair", 1);
    writeDword(L"EstimatedSize", std::max<DWORD>(1, static_cast<DWORD>((totalRawBytes + 1023) / 1024)));

    RegCloseKey(hKey);
}

static void registerUninstallEntry(const fs::path& installDir, uint64_t totalRawBytes) {
    // Primary per-user registration (visible to both 32-bit and 64-bit PC managers & Windows Apps)
    writeUninstallKeyToHive(HKEY_CURRENT_USER, 0, installDir, totalRawBytes);
    // Best-effort machine-wide registration if installer was run elevated
    writeUninstallKeyToHive(HKEY_LOCAL_MACHINE, KEY_WOW64_64KEY, installDir, totalRawBytes);
    writeUninstallKeyToHive(HKEY_LOCAL_MACHINE, KEY_WOW64_32KEY, installDir, totalRawBytes);

    // Register standard App Paths entry so Windows Shell & software managers locate the executable cleanly
    HKEY hApp = nullptr;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, kAppPathsKey, 0, nullptr, 0, KEY_WRITE, nullptr, &hApp, nullptr) == ERROR_SUCCESS) {
        std::wstring mainExe = (installDir / kAppExeName).wstring();
        std::wstring dirStr = installDir.wstring();
        RegSetValueExW(hApp, nullptr, 0, REG_SZ, reinterpret_cast<const BYTE*>(mainExe.c_str()),
                       static_cast<DWORD>((mainExe.size() + 1) * sizeof(wchar_t)));
        RegSetValueExW(hApp, L"Path", 0, REG_SZ, reinterpret_cast<const BYTE*>(dirStr.c_str()),
                       static_cast<DWORD>((dirStr.size() + 1) * sizeof(wchar_t)));
        RegCloseKey(hApp);
    }
}

static void removeUninstallEntry() {
    RegDeleteKeyW(HKEY_CURRENT_USER, kUninstallKey);
    RegDeleteKeyW(HKEY_CURRENT_USER, kAppPathsKey);
    RegDeleteKeyExW(HKEY_LOCAL_MACHINE, kUninstallKey, KEY_WOW64_64KEY, 0);
    RegDeleteKeyExW(HKEY_LOCAL_MACHINE, kUninstallKey, KEY_WOW64_32KEY, 0);
}

static std::wstring resolveInstalledDirForUninstall(const std::wstring& selfExe) {
    fs::path selfParent = fs::path(selfExe).parent_path();
    std::error_code ec;
    // If Uninstall.exe resides directly in the install directory, prefer its parent directory
    if (fs::exists(selfParent / kAppExeName, ec) || fs::exists(selfParent / L"app", ec)) {
        return selfParent.wstring();
    }
    // Otherwise (e.g., if a PC manager copied Uninstall.exe to %TEMP% before executing), read InstallLocation from registry
    for (HKEY hive : { HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE }) {
        HKEY hKey = nullptr;
        if (RegOpenKeyExW(hive, kUninstallKey, 0, KEY_READ, &hKey) == ERROR_SUCCESS) {
            wchar_t val[MAX_PATH * 2]{};
            DWORD sz = sizeof(val);
            DWORD type = 0;
            if (RegQueryValueExW(hKey, L"InstallLocation", nullptr, &type, reinterpret_cast<LPBYTE>(val), &sz) == ERROR_SUCCESS &&
                type == REG_SZ && val[0] != L'\0') {
                RegCloseKey(hKey);
                return std::wstring(val);
            }
            RegCloseKey(hKey);
        }
    }
    return selfParent.wstring();
}

static int runSilentUninstall(const std::wstring& selfExe, const std::wstring& targetDir, bool wipeData) {
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    // Move CWD out of targetDir so our own process never locks the directory during deletion
    wchar_t tmpDir[MAX_PATH]{};
    if (GetTempPathW(MAX_PATH, tmpDir) > 0) {
        SetCurrentDirectoryW(tmpDir);
    }

    fs::path root(targetDir);
    fs::path selfP(selfExe);
    std::wstring selfLower = selfP.wstring();
    std::transform(selfLower.begin(), selfLower.end(), selfLower.begin(), ::towlower);

    terminateRunningApp(root);

    std::error_code ec;
    std::vector<fs::path> filesToDelete;
    std::vector<fs::path> dirsToDelete;
    if (fs::exists(root, ec)) {
        for (auto it = fs::recursive_directory_iterator(root, fs::directory_options::skip_permission_denied, ec);
             it != fs::recursive_directory_iterator(); it.increment(ec)) {
            fs::path p = it->path();
            std::wstring pLower = p.wstring();
            std::transform(pLower.begin(), pLower.end(), pLower.begin(), ::towlower);
            if (pLower == selfLower) continue;
            if (it->is_directory(ec)) dirsToDelete.push_back(p);
            else filesToDelete.push_back(p);
        }
    }
    if (wipeData) {
        std::wstring profile = getKnownFolder(FOLDERID_Profile);
        if (!profile.empty()) {
            fs::path cfgDir = fs::path(profile) / L".angitq_toolbox";
            if (fs::exists(cfgDir, ec)) {
                fs::remove_all(cfgDir, ec);
            }
        }
    }
    for (const auto& fp : filesToDelete) {
        fs::permissions(fp, fs::perms::owner_write, fs::perm_options::add, ec);
        fs::remove(fp, ec);
    }
    std::sort(dirsToDelete.begin(), dirsToDelete.end(), [](const fs::path& a, const fs::path& b) {
        return a.wstring().size() > b.wstring().size();
    });
    for (const auto& d : dirsToDelete) {
        fs::remove(d, ec);
    }

    std::wstring desktop = getKnownFolder(FOLDERID_Desktop);
    if (!desktop.empty()) {
        fs::remove(fs::path(desktop) / L"AngiTQ工具箱.lnk", ec);
        fs::remove(fs::path(desktop) / L"AngiTQToolbox.lnk", ec);
    }
    std::wstring programs = getKnownFolder(FOLDERID_Programs);
    if (!programs.empty()) {
        fs::remove_all(fs::path(programs) / L"AngiTQ工具箱", ec);
        fs::remove_all(fs::path(programs) / L"AngiTQToolbox", ec);
    }
    removeUninstallEntry();

    // Schedule detached self-cleanup of Uninstall.exe & empty install directory
    std::wstring cmd = L"/c ping 127.0.0.1 -n 2 >nul & del /f /q \"" + selfExe +
                       L"\" >nul 2>&1 & rmdir /s /q \"" + targetDir + L"\" >nul 2>&1";
    ShellExecuteW(nullptr, L"open", L"cmd.exe", cmd.c_str(), nullptr, SW_HIDE);

    CoUninitialize();
    return 0;
}

static Gdiplus::Bitmap* loadEmbeddedPng(HINSTANCE hInst, UINT resId) {
    HRSRC hRes = FindResourceW(hInst, MAKEINTRESOURCEW(resId), RT_RCDATA);
    if (!hRes) return nullptr;
    DWORD sz = SizeofResource(hInst, hRes);
    if (sz == 0) return nullptr;
    HGLOBAL hMem = LoadResource(hInst, hRes);
    if (!hMem) return nullptr;
    void* pData = LockResource(hMem);
    if (!pData) return nullptr;

    HGLOBAL hBuf = GlobalAlloc(GMEM_MOVEABLE, sz);
    if (!hBuf) return nullptr;
    void* pBuf = GlobalLock(hBuf);
    if (!pBuf) {
        GlobalFree(hBuf);
        return nullptr;
    }
    std::memcpy(pBuf, pData, sz);
    GlobalUnlock(hBuf);

    IStream* stream = nullptr;
    if (FAILED(CreateStreamOnHGlobal(hBuf, TRUE, &stream))) {
        GlobalFree(hBuf);
        return nullptr;
    }
    Gdiplus::Bitmap* rawBmp = Gdiplus::Bitmap::FromStream(stream);
    stream->Release();
    if (!rawBmp || rawBmp->GetLastStatus() != Gdiplus::Ok) {
        delete rawBmp;
        return nullptr;
    }
    return rawBmp;
}

// ============================================================================
// Streaming LZMA2 Payload Reader + Verifier / Extractor
// ============================================================================

static bool readFooterFromSelf(const std::wstring& exePath, SetupFooter& outFooter, uint64_t& outExeSize) {
    std::ifstream in(exePath, std::ios::binary | std::ios::ate);
    if (!in.is_open()) return false;
    std::streamoff total = in.tellg();
    if (total < (std::streamoff)sizeof(SetupFooter)) return false;
    outExeSize = (uint64_t)total;
    in.seekg(total - (std::streamoff)sizeof(SetupFooter), std::ios::beg);
    in.read(reinterpret_cast<char*>(&outFooter), sizeof(SetupFooter));
    if (!in.good()) return false;
    return isValidFooter(outFooter, outExeSize);
}

struct Lzma2StreamReader {
    std::ifstream* file = nullptr;
    uint64_t compRemaining = 0;
    CLzma2Dec dec{};
    bool allocated = false;
    std::vector<Byte> inBuf;
    size_t inPos = 0;
    size_t inSize = 0;
    std::vector<Byte> outBuf;
    size_t outPos = 0;
    size_t outSize = 0;
    bool finished = false;

    bool init(std::ifstream* f, uint64_t offset, uint64_t payloadSize, Byte prop) {
        file = f;
        compRemaining = payloadSize;
        file->clear();
        file->seekg((std::streamoff)offset, std::ios::beg);
        if (!file->good()) return false;

        Lzma2Dec_Construct(&dec);
        if (Lzma2Dec_Allocate(&dec, prop, &g_Alloc) != SZ_OK) return false;
        allocated = true;
        Lzma2Dec_Init(&dec);

        inBuf.resize(128 * 1024);
        outBuf.resize(256 * 1024);
        inPos = inSize = 0;
        outPos = outSize = 0;
        finished = false;
        return true;
    }

    ~Lzma2StreamReader() {
        if (allocated) {
            Lzma2Dec_Free(&dec, &g_Alloc);
            allocated = false;
        }
    }

    bool refillOut() {
        outPos = 0;
        outSize = 0;
        while (outSize == 0) {
            if (inPos == inSize && compRemaining > 0) {
                size_t toRead = (size_t)std::min<uint64_t>(inBuf.size(), compRemaining);
                file->read(reinterpret_cast<char*>(inBuf.data()), (std::streamsize)toRead);
                std::streamsize got = file->gcount();
                if (got <= 0) return false;
                inPos = 0;
                inSize = (size_t)got;
                compRemaining -= (uint64_t)got;
            }
            SizeT destLen = outBuf.size();
            SizeT srcLen = inSize - inPos;
            ELzmaStatus status = LZMA_STATUS_NOT_SPECIFIED;
            SRes res = Lzma2Dec_DecodeToBuf(
                &dec,
                outBuf.data(), &destLen,
                inBuf.data() + inPos, &srcLen,
                LZMA_FINISH_ANY,
                &status
            );
            inPos += srcLen;
            if (res != SZ_OK) return false;
            outSize = destLen;
            if (status == LZMA_STATUS_FINISHED_WITH_MARK) {
                finished = true;
                if (outSize == 0) return false;
            }
            if (outSize == 0 && srcLen == 0 && compRemaining == 0) {
                return false;
            }
        }
        return true;
    }

    bool readExact(void* dst, size_t n) {
        uint8_t* p = static_cast<uint8_t*>(dst);
        size_t done = 0;
        while (done < n) {
            if (outPos == outSize) {
                if (!refillOut()) return false;
            }
            size_t take = std::min(n - done, outSize - outPos);
            std::memcpy(p + done, outBuf.data() + outPos, take);
            outPos += take;
            done += take;
        }
        return true;
    }
};

static bool verifyCrc32(
    std::ifstream& in,
    const SetupFooter& footer,
    const std::function<void(double)>& onRatio
) {
    CrcGenerateTable();
    in.clear();
    in.seekg((std::streamoff)footer.stubSize, std::ios::beg);
    if (!in.good()) return false;
    std::vector<uint8_t> buf(256 * 1024);
    uint64_t rem = footer.payloadSize;
    uint64_t done = 0;
    uint32_t crc = CRC_INIT_VAL;
    while (rem > 0) {
        size_t chunk = (size_t)std::min<uint64_t>(buf.size(), rem);
        in.read(reinterpret_cast<char*>(buf.data()), (std::streamsize)chunk);
        std::streamsize got = in.gcount();
        if (got <= 0) return false;
        crc = CrcUpdate(crc, buf.data(), (size_t)got);
        rem -= (uint64_t)got;
        done += (uint64_t)got;
        if (onRatio && footer.payloadSize > 0) {
            onRatio((double)done / (double)footer.payloadSize);
        }
    }
    return CRC_GET_DIGEST(crc) == footer.payloadCrc32;
}

static int runVerifyPayloadCli(const std::wstring& exePath) {
    SetupFooter footer{};
    uint64_t exeSize = 0;
    if (!readFooterFromSelf(exePath, footer, exeSize)) {
        std::fprintf(stderr, "[VERIFY] Invalid or missing SetupFooter!\n");
        return 10;
    }
    std::ifstream in(exePath, std::ios::binary);
    if (!in.is_open()) {
        std::fprintf(stderr, "[VERIFY] Cannot open installer EXE\n");
        return 11;
    }
    if (!verifyCrc32(in, footer, nullptr)) {
        std::fprintf(stderr, "[VERIFY] Payload CRC32 mismatch!\n");
        return 12;
    }

    Lzma2StreamReader reader;
    if (!reader.init(&in, footer.stubSize, footer.payloadSize, footer.lzma2Prop)) {
        std::fprintf(stderr, "[VERIFY] Lzma2Dec init failed!\n");
        return 13;
    }

    uint32_t dirsCount = 0;
    uint32_t filesCount = 0;
    uint64_t rawSum = 0;
    std::vector<uint8_t> discardBuf(256 * 1024);

    while (true) {
        uint8_t tag = 0;
        if (!reader.readExact(&tag, 1)) {
            std::fprintf(stderr, "[VERIFY] Unexpected EOF reading tag\n");
            return 14;
        }
        if (tag == kTagEof) break;
        if (tag != kTagDir && !isFileTag(tag)) {
            std::fprintf(stderr, "[VERIFY] Unknown stream tag: %u\n", (unsigned)tag);
            return 15;
        }
        uint16_t pathLen = 0;
        if (!reader.readExact(&pathLen, 2) || pathLen == 0) {
            std::fprintf(stderr, "[VERIFY] Invalid path length\n");
            return 16;
        }
        std::string relPath(pathLen, '\0');
        if (!reader.readExact(relPath.data(), pathLen)) {
            std::fprintf(stderr, "[VERIFY] Truncated path\n");
            return 17;
        }
        if (tag == kTagDir) {
            dirsCount++;
        } else {
            uint64_t fsz = 0;
            if (!reader.readExact(&fsz, 8)) {
                std::fprintf(stderr, "[VERIFY] Truncated file size\n");
                return 18;
            }
            uint32_t expectedCrc = 0;
            bool useBcj = isBcjFileTag(tag);
            if (useBcj && !reader.readExact(&expectedCrc, 4)) {
                std::fprintf(stderr, "[VERIFY] Truncated BCJ CRC32 for %s\n", relPath.c_str());
                return 18;
            }
            uint32_t decCrc = CRC_INIT_VAL;
            UInt32 bcjPc = 0;
            UInt32 bcjState = Z7_BRANCH_CONV_ST_X86_STATE_INIT_VAL;
            size_t carry = 0;
            uint64_t rem = fsz;
            while (rem > 0) {
                size_t chunk = (size_t)std::min<uint64_t>(discardBuf.size() - carry, rem);
                if (!reader.readExact(discardBuf.data() + carry, chunk)) {
                    std::fprintf(stderr, "[VERIFY] Truncated file body for %s\n", relPath.c_str());
                    return 19;
                }
                rem -= chunk;
                if (useBcj) {
                    size_t avail = carry + chunk;
                    Byte* endPtr = (tag == kTagFileBcjX86)
                        ? z7_BranchConvSt_X86_Dec(discardBuf.data(), avail, bcjPc, &bcjState)
                        : z7_BranchConv_ARM64_Dec(discardBuf.data(), avail, bcjPc);
                    size_t processed = (size_t)(endPtr - discardBuf.data());
                    if (processed > 0) {
                        decCrc = CrcUpdate(decCrc, discardBuf.data(), processed);
                        bcjPc += (UInt32)processed;
                    }
                    carry = avail - processed;
                    if (carry > 0 && processed > 0) {
                        std::memmove(discardBuf.data(), discardBuf.data() + processed, carry);
                    }
                    if (rem == 0 && carry > 0) {
                        decCrc = CrcUpdate(decCrc, discardBuf.data(), carry);
                        carry = 0;
                    }
                }
            }
            if (useBcj && CRC_GET_DIGEST(decCrc) != expectedCrc) {
                std::fprintf(stderr, "[VERIFY] BCJ bit-exact CRC32 mismatch for %s! got=0x%08X expected=0x%08X\n",
                             relPath.c_str(), CRC_GET_DIGEST(decCrc), expectedCrc);
                return 21;
            }
            rawSum += fsz;
            filesCount++;
        }
    }

    if (filesCount != footer.totalFiles || rawSum != footer.totalRawBytes) {
        std::fprintf(stderr, "[VERIFY] Count/size mismatch! files=%u/%u bytes=%llu/%llu\n",
                     filesCount, footer.totalFiles,
                     (unsigned long long)rawSum, (unsigned long long)footer.totalRawBytes);
        return 20;
    }

    std::printf("[VERIFY] PASSED! %u files, %u dirs, %.2f MB raw, %.2f MB compressed, CRC32=0x%08X\n",
                filesCount, dirsCount,
                (double)rawSum / (1024.0 * 1024.0),
                (double)footer.payloadSize / (1024.0 * 1024.0),
                footer.payloadCrc32);
    return 0;
}

// ============================================================================
// GDI+ Rounded Path & LiquidGlass Rendering Helpers
// ============================================================================

static void addRoundedRect(Gdiplus::GraphicsPath& path, const Gdiplus::RectF& r, float radius) {
    float d = std::min(radius * 2.0f, std::min(r.Width, r.Height));
    if (d <= 0.5f) {
        path.AddRectangle(r);
        return;
    }
    path.AddArc(r.X, r.Y, d, d, 180.0f, 90.0f);
    path.AddArc(r.X + r.Width - d, r.Y, d, d, 270.0f, 90.0f);
    path.AddArc(r.X + r.Width - d, r.Y + r.Height - d, d, d, 0.0f, 90.0f);
    path.AddArc(r.X, r.Y + r.Height - d, d, d, 90.0f, 90.0f);
    path.CloseFigure();
}

static void drawRadialOrb(Gdiplus::Graphics& g, float cx, float cy, float radius, Gdiplus::Color centerColor) {
    Gdiplus::GraphicsPath gp;
    gp.AddEllipse(cx - radius, cy - radius, radius * 2.0f, radius * 2.0f);
    Gdiplus::PathGradientBrush pgb(&gp);
    pgb.SetCenterPoint(Gdiplus::PointF(cx, cy));
    pgb.SetCenterColor(centerColor);
    Gdiplus::Color edgeColors[1] = { Gdiplus::Color(0, centerColor.GetR(), centerColor.GetG(), centerColor.GetB()) };
    INT count = 1;
    pgb.SetSurroundColors(edgeColors, &count);
    g.FillEllipse(&pgb, cx - radius, cy - radius, radius * 2.0f, radius * 2.0f);
}

static std::wstring truncateMiddle(const std::wstring& s, size_t maxChars) {
    if (s.size() <= maxChars || maxChars < 12) return s;
    size_t head = (maxChars - 3) / 2;
    size_t tail = maxChars - 3 - head;
    return s.substr(0, head) + L"..." + s.substr(s.size() - tail);
}

// ============================================================================
// Setup Window Application State
// ============================================================================

struct SetupApp {
    HINSTANCE hInst = nullptr;
    HWND hwnd = nullptr;
    float dpiScale = 1.0f;
    AppMode mode = AppMode::Install;
    ScreenState screen = ScreenState::InstallWelcome;

    std::wstring selfExePath;
    SetupFooter footer{};
    bool hasPayload = false;

    // Install options
    std::wstring installDir;
    bool customExpanded = false;
    bool createDesktopLnk = true;
    bool createStartMenuLnk = true;
    bool launchAfterInstall = true;

    // Uninstall options & scan stats
    std::wstring uninstallDir;
    uint64_t uninstallTotalBytes = 0;
    uint32_t uninstallTotalFiles = 0;
    bool cleanUserData = false;
    bool scheduleSelfDelete = false;

    // UI interaction & animation
    float animPhase = 0.0f;
    HitId hoveredHit = HitId::None;
    HitId pressedHit = HitId::None;
    std::vector<HitZone> hitZones;
    Gdiplus::Bitmap* appIconPng = nullptr;

    // Worker progress (protected by mtx)
    std::mutex mtx;
    double progressPercent = 0.0; // 0.0 .. 100.0
    double displayPercent = 0.0;  // smoothly eased UI percentage
    std::wstring stageTitle;
    std::wstring detailLine;
    std::wstring currentFileLine;
    std::wstring errorMsg;
    std::atomic<bool> workerRunning{ false };
    std::thread workerThread;

    float S(float logicalPx) const { return logicalPx * dpiScale; }
    int Si(float logicalPx) const { return static_cast<int>(std::lround(logicalPx * dpiScale)); }

    int targetLogicalHeight() const {
        if (mode == AppMode::Install && screen == ScreenState::InstallWelcome && customExpanded) {
            return 566;
        }
        return 452;
    }

    void updateWindowGeometry(bool recenter) {
        int w = Si(660.0f);
        int h = Si((float)targetLogicalHeight());
        RECT rc{};
        GetWindowRect(hwnd, &rc);
        int x = rc.left;
        int y = rc.top;
        if (recenter) {
            RECT wa{};
            SystemParametersInfoW(SPI_GETWORKAREA, 0, &wa, 0);
            x = wa.left + ((wa.right - wa.left) - w) / 2;
            y = wa.top + ((wa.bottom - wa.top) - h) / 2;
        }
        SetWindowPos(hwnd, nullptr, x, y, w, h, SWP_NOZORDER | SWP_NOACTIVATE);
        // Apply crisp rounded clipping region (Win10 + Win11 fallback)
        int r = Si(20.0f);
        HRGN rgn = CreateRoundRectRgn(0, 0, w + 1, h + 1, r * 2, r * 2);
        SetWindowRgn(hwnd, rgn, TRUE);
    }

    void scanUninstallDirectory() {
        uninstallTotalBytes = 0;
        uninstallTotalFiles = 0;
        std::error_code ec;
        fs::path root(uninstallDir);
        if (!fs::exists(root, ec)) return;
        for (auto it = fs::recursive_directory_iterator(root, fs::directory_options::skip_permission_denied, ec);
             it != fs::recursive_directory_iterator(); it.increment(ec)) {
            if (it->is_regular_file(ec)) {
                uninstallTotalFiles++;
                uninstallTotalBytes += it->file_size(ec);
            }
        }
    }

    void startInstallWorker() {
        if (workerRunning.exchange(true)) return;
        screen = ScreenState::Installing;
        {
            std::lock_guard<std::mutex> lk(mtx);
            progressPercent = 0.0;
            displayPercent = 0.0;
            stageTitle = L"正在准备安装环境...";
            detailLine = L"正在校验安装包完整性";
            currentFileLine = L"";
            errorMsg.clear();
        }
        updateWindowGeometry(false);
        InvalidateRect(hwnd, nullptr, FALSE);

        std::wstring targetDirCopy = installDir;
        bool mkDesktop = createDesktopLnk;
        bool mkStartMenu = createStartMenuLnk;
        std::wstring selfPathCopy = selfExePath;
        SetupFooter footerCopy = footer;

        if (workerThread.joinable()) workerThread.join();
        workerThread = std::thread([this, targetDirCopy, mkDesktop, mkStartMenu, selfPathCopy, footerCopy]() {
            CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
            bool ok = false;
            std::wstring err;

            auto setProgress = [&](double pct, const std::wstring& stage, const std::wstring& detail, const std::wstring& curFile) {
                std::lock_guard<std::mutex> lk(mtx);
                progressPercent = std::clamp(pct, 0.0, 100.0);
                stageTitle = stage;
                detailLine = detail;
                currentFileLine = curFile;
            };

            try {
                fs::path dstRoot(targetDirCopy);
                setProgress(1.0, L"正在检查旧版本进程...", L"确保核心文件可安全更新", L"");
                terminateRunningApp(dstRoot);

                std::error_code ec;
                fs::create_directories(dstRoot, ec);
                if (ec) {
                    throw std::runtime_error("无法创建安装目录，请检查磁盘权限或更换安装路径。");
                }

                std::ifstream in(selfPathCopy, std::ios::binary);
                if (!in.is_open()) {
                    throw std::runtime_error("无法读取安装包数据。");
                }

                // Step 1: CRC32 integrity verification (1% -> 6%)
                bool crcOk = verifyCrc32(in, footerCopy, [&](double ratio) {
                    setProgress(1.0 + ratio * 5.0, L"正在校验安装包完整性...",
                                L"CRC32 校验 " + std::to_wstring((int)(ratio * 100.0)) + L"%",
                                L"");
                });
                if (!crcOk) {
                    throw std::runtime_error("安装包校验失败（CRC32 不匹配），文件可能已损坏，请重新下载。");
                }

                // Step 2: Streaming LZMA2 extraction (6% -> 95% exact byte progress!)
                Lzma2StreamReader reader;
                if (!reader.init(&in, footerCopy.stubSize, footerCopy.payloadSize, footerCopy.lzma2Prop)) {
                    throw std::runtime_error("LZMA2 解压引擎初始化失败。");
                }

                uint64_t extractedBytes = 0;
                uint32_t extractedFiles = 0;
                const uint64_t totalRaw = std::max<uint64_t>(1, footerCopy.totalRawBytes);
                std::vector<uint8_t> ioBuf(256 * 1024);

                while (true) {
                    uint8_t tag = 0;
                    if (!reader.readExact(&tag, 1)) {
                        throw std::runtime_error("解压数据流意外中断。");
                    }
                    if (tag == kTagEof) break;

                    uint16_t pathLen = 0;
                    if (!reader.readExact(&pathLen, 2) || pathLen == 0) {
                        throw std::runtime_error("安装包路径元数据损坏。");
                    }
                    std::string relUtf8(pathLen, '\0');
                    if (!reader.readExact(relUtf8.data(), pathLen)) {
                        throw std::runtime_error("读取文件路径失败。");
                    }
                    std::wstring relW = utf8ToWide(relUtf8);
                    for (wchar_t& c : relW) if (c == L'/') c = L'\\';
                    fs::path outPath = dstRoot / relW;

                    if (tag == kTagDir) {
                        fs::create_directories(outPath, ec);
                    } else if (isFileTag(tag)) {
                        uint64_t fsz = 0;
                        if (!reader.readExact(&fsz, 8)) {
                            throw std::runtime_error("读取文件体积信息失败。");
                        }
                        uint32_t expectedCrc = 0;
                        bool useBcj = isBcjFileTag(tag);
                        if (useBcj && !reader.readExact(&expectedCrc, 4)) {
                            throw std::runtime_error("读取可执行文件校验头失败：" + relUtf8);
                        }
                        if (outPath.has_parent_path()) {
                            fs::create_directories(outPath.parent_path(), ec);
                        }
                        std::ofstream outFile(outPath, std::ios::binary | std::ios::trunc);
                        if (!outFile.is_open()) {
                            throw std::runtime_error("写入文件失败（可能正被占用）：" + relUtf8);
                        }
                        uint32_t decCrc = CRC_INIT_VAL;
                        UInt32 bcjPc = 0;
                        UInt32 bcjState = Z7_BRANCH_CONV_ST_X86_STATE_INIT_VAL;
                        size_t carry = 0;
                        uint64_t rem = fsz;
                        while (rem > 0) {
                            size_t chunk = (size_t)std::min<uint64_t>(ioBuf.size() - carry, rem);
                            if (!reader.readExact(ioBuf.data() + carry, chunk)) {
                                throw std::runtime_error("解压文件数据时出错：" + relUtf8);
                            }
                            rem -= chunk;
                            if (useBcj) {
                                size_t avail = carry + chunk;
                                Byte* endPtr = (tag == kTagFileBcjX86)
                                    ? z7_BranchConvSt_X86_Dec(ioBuf.data(), avail, bcjPc, &bcjState)
                                    : z7_BranchConv_ARM64_Dec(ioBuf.data(), avail, bcjPc);
                                size_t processed = (size_t)(endPtr - ioBuf.data());
                                if (processed > 0) {
                                    outFile.write(reinterpret_cast<const char*>(ioBuf.data()), (std::streamsize)processed);
                                    decCrc = CrcUpdate(decCrc, ioBuf.data(), processed);
                                    bcjPc += (UInt32)processed;
                                }
                                carry = avail - processed;
                                if (carry > 0 && processed > 0) {
                                    std::memmove(ioBuf.data(), ioBuf.data() + processed, carry);
                                }
                                if (rem == 0 && carry > 0) {
                                    outFile.write(reinterpret_cast<const char*>(ioBuf.data()), (std::streamsize)carry);
                                    decCrc = CrcUpdate(decCrc, ioBuf.data(), carry);
                                    carry = 0;
                                }
                            } else {
                                outFile.write(reinterpret_cast<const char*>(ioBuf.data()), (std::streamsize)chunk);
                            }
                            if (!outFile.good()) {
                                throw std::runtime_error("磁盘写入失败，请检查剩余空间：" + relUtf8);
                            }
                            extractedBytes += chunk;
                            double pct = 6.0 + (double)extractedBytes / (double)totalRaw * 89.0;
                            std::wstring det = formatSizeMB(extractedBytes) + L" / " + formatSizeMB(totalRaw) +
                                               L"  ·  " + std::to_wstring(extractedFiles + 1) + L" / " +
                                               std::to_wstring(footerCopy.totalFiles) + L" 项";
                            setProgress(pct, L"正在高速解压安装组件...", det, relW);
                        }
                        outFile.close();
                        if (useBcj && CRC_GET_DIGEST(decCrc) != expectedCrc) {
                            throw std::runtime_error("安装包组件完整性校验失败：" + relUtf8);
                        }
                        extractedFiles++;
                        if (fsz == 0) {
                            double pct = 6.0 + (double)extractedBytes / (double)totalRaw * 89.0;
                            std::wstring det = formatSizeMB(extractedBytes) + L" / " + formatSizeMB(totalRaw) +
                                               L"  ·  " + std::to_wstring(extractedFiles) + L" / " +
                                               std::to_wstring(footerCopy.totalFiles) + L" 项";
                            setProgress(pct, L"正在高速解压安装组件...", det, relW);
                        }
                    } else {
                        throw std::runtime_error("未知的安装包数据格式标签。");
                    }
                }

                // Step 3: Copy stub portion [0..stubSize) to <InstallDir>\Uninstall.exe (96%)
                setProgress(96.0, L"正在生成液态玻璃卸载程序...", L"写入 Uninstall.exe", L"Uninstall.exe");
                {
                    fs::path uninstPath = dstRoot / L"Uninstall.exe";
                    in.clear();
                    in.seekg(0, std::ios::beg);
                    std::ofstream unOut(uninstPath, std::ios::binary | std::ios::trunc);
                    if (unOut.is_open()) {
                        uint64_t rem = footerCopy.stubSize;
                        while (rem > 0) {
                            size_t chunk = (size_t)std::min<uint64_t>(ioBuf.size(), rem);
                            in.read(reinterpret_cast<char*>(ioBuf.data()), (std::streamsize)chunk);
                            std::streamsize got = in.gcount();
                            if (got <= 0) break;
                            unOut.write(reinterpret_cast<const char*>(ioBuf.data()), got);
                            rem -= (uint64_t)got;
                        }
                        unOut.close();
                    }
                }
                in.close();

                // Step 4: Create Desktop & Start Menu shortcuts (98%)
                setProgress(98.0, L"正在创建快捷方式...", L"配置桌面与开始菜单入口", L"AngiTQ工具箱.lnk");
                fs::path mainExe = dstRoot / kAppExeName;
                fs::path uninstExe = dstRoot / L"Uninstall.exe";

                if (mkDesktop) {
                    std::wstring desktop = getKnownFolder(FOLDERID_Desktop);
                    if (!desktop.empty()) {
                        createShortcut(fs::path(desktop) / L"AngiTQ工具箱.lnk", mainExe, L"", dstRoot,
                                       L"AngiTQ工具箱 — 全功能液态玻璃桌面套件", mainExe);
                    }
                }
                if (mkStartMenu) {
                    std::wstring programs = getKnownFolder(FOLDERID_Programs);
                    if (!programs.empty()) {
                        fs::path menuDir = fs::path(programs) / L"AngiTQ工具箱";
                        createShortcut(menuDir / L"AngiTQ工具箱.lnk", mainExe, L"", dstRoot,
                                       L"AngiTQ工具箱 — 全功能液态玻璃桌面套件", mainExe);
                        createShortcut(menuDir / L"卸载 AngiTQ工具箱.lnk", uninstExe, L"", dstRoot,
                                       L"卸载 AngiTQ工具箱", uninstExe);
                    }
                }

                // Step 5: Register Windows Apps & Features Uninstall entry (99% -> 100%)
                setProgress(99.5, L"正在注册系统应用信息...", L"写入 Windows 设置 -> 应用与功能卸载入口", L"");
                registerUninstallEntry(dstRoot, footerCopy.totalRawBytes);

                setProgress(100.0, L"安装完成！",
                            L"共安装 " + std::to_wstring(extractedFiles) + L" 个文件 · " + formatSizeMB(totalRaw),
                            dstRoot.wstring());
                ok = true;
            } catch (const std::exception& ex) {
                err = utf8ToWide(ex.what());
            }

            CoUninitialize();
            {
                std::lock_guard<std::mutex> lk(mtx);
                if (!ok) errorMsg = err.empty() ? L"安装过程中发生未知错误。" : err;
            }
            workerRunning = false;
            PostMessageW(hwnd, WM_APP_WORK_DONE, ok ? 1 : 0, 0);
        });
    }

    void startUninstallWorker() {
        if (workerRunning.exchange(true)) return;
        screen = ScreenState::Uninstalling;
        {
            std::lock_guard<std::mutex> lk(mtx);
            progressPercent = 0.0;
            displayPercent = 0.0;
            stageTitle = L"正在准备卸载...";
            detailLine = L"正在停止运行中的程序实例";
            currentFileLine = L"";
            errorMsg.clear();
        }
        InvalidateRect(hwnd, nullptr, FALSE);

        std::wstring targetDirCopy = uninstallDir;
        std::wstring selfPathCopy = selfExePath;
        bool wipeData = cleanUserData;

        if (workerThread.joinable()) workerThread.join();
        workerThread = std::thread([this, targetDirCopy, selfPathCopy, wipeData]() {
            CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
            bool ok = false;
            std::wstring err;

            auto setProgress = [&](double pct, const std::wstring& stage, const std::wstring& detail, const std::wstring& curFile) {
                std::lock_guard<std::mutex> lk(mtx);
                progressPercent = std::clamp(pct, 0.0, 100.0);
                stageTitle = stage;
                detailLine = detail;
                currentFileLine = curFile;
            };

            try {
                fs::path root(targetDirCopy);
                fs::path selfP(selfPathCopy);
                std::wstring selfLower = selfP.wstring();
                std::transform(selfLower.begin(), selfLower.end(), selfLower.begin(), ::towlower);

                setProgress(2.0, L"正在关闭运行中的 AngiTQ工具箱...", L"释放已加载的核心组件", L"");
                terminateRunningApp(root);

                // Collect files & directories to remove
                std::vector<std::pair<fs::path, uint64_t>> filesToDelete;
                std::vector<fs::path> dirsToDelete;
                uint64_t totalBytes = 0;

                std::error_code ec;
                if (fs::exists(root, ec)) {
                    for (auto it = fs::recursive_directory_iterator(root, fs::directory_options::skip_permission_denied, ec);
                         it != fs::recursive_directory_iterator(); it.increment(ec)) {
                        fs::path p = it->path();
                        std::wstring pLower = p.wstring();
                        std::transform(pLower.begin(), pLower.end(), pLower.begin(), ::towlower);
                        if (pLower == selfLower) continue; // Self-deleted after UI closes

                        if (it->is_directory(ec)) {
                            dirsToDelete.push_back(p);
                        } else {
                            uint64_t fsz = it->is_regular_file(ec) ? it->file_size(ec) : 0;
                            filesToDelete.push_back({ p, fsz });
                            totalBytes += fsz;
                        }
                    }
                }

                // Optional user data directory (%USERPROFILE%\.angitq_toolbox)
                if (wipeData) {
                    std::wstring profile = getKnownFolder(FOLDERID_Profile);
                    if (!profile.empty()) {
                        fs::path cfgDir = fs::path(profile) / L".angitq_toolbox";
                        if (fs::exists(cfgDir, ec)) {
                            for (auto it = fs::recursive_directory_iterator(cfgDir, fs::directory_options::skip_permission_denied, ec);
                                 it != fs::recursive_directory_iterator(); it.increment(ec)) {
                                if (it->is_directory(ec)) dirsToDelete.push_back(it->path());
                                else {
                                    uint64_t fsz = it->is_regular_file(ec) ? it->file_size(ec) : 0;
                                    filesToDelete.push_back({ it->path(), fsz });
                                    totalBytes += fsz;
                                }
                            }
                            dirsToDelete.push_back(cfgDir);
                        }
                    }
                }

                uint64_t removedBytes = 0;
                const uint64_t denomBytes = std::max<uint64_t>(1, totalBytes);
                const size_t totalCount = std::max<size_t>(1, filesToDelete.size());

                for (size_t i = 0; i < filesToDelete.size(); ++i) {
                    const auto& [fp, fsz] = filesToDelete[i];
                    fs::permissions(fp, fs::perms::owner_write, fs::perm_options::add, ec);
                    fs::remove(fp, ec);
                    removedBytes += fsz;

                    double byteRatio = (double)removedBytes / (double)denomBytes;
                    double countRatio = (double)(i + 1) / (double)totalCount;
                    double blended = totalBytes > 0 ? (byteRatio * 0.7 + countRatio * 0.3) : countRatio;
                    double pct = 4.0 + blended * 86.0;
                    std::wstring det = L"已清理 " + formatSizeMB(removedBytes) + L" / " + formatSizeMB(totalBytes) +
                                       L"  ·  " + std::to_wstring(i + 1) + L" / " + std::to_wstring(filesToDelete.size()) + L" 项";
                    setProgress(pct, L"正在卸载程序文件...", det, fp.filename().wstring());
                }

                // Remove subdirectories deepest-first
                std::sort(dirsToDelete.begin(), dirsToDelete.end(), [](const fs::path& a, const fs::path& b) {
                    return a.wstring().size() > b.wstring().size();
                });
                setProgress(92.0, L"正在清理空目录...", L"移除残留文件夹结构", L"");
                for (const auto& d : dirsToDelete) {
                    fs::remove(d, ec);
                }

                // Remove Desktop & Start Menu shortcuts
                setProgress(96.0, L"正在移除桌面与开始菜单快捷方式...", L"清理系统入口", L"AngiTQ工具箱.lnk");
                std::wstring desktop = getKnownFolder(FOLDERID_Desktop);
                if (!desktop.empty()) {
                    fs::remove(fs::path(desktop) / L"AngiTQ工具箱.lnk", ec);
                    fs::remove(fs::path(desktop) / L"AngiTQToolbox.lnk", ec);
                }
                std::wstring programs = getKnownFolder(FOLDERID_Programs);
                if (!programs.empty()) {
                    fs::remove_all(fs::path(programs) / L"AngiTQ工具箱", ec);
                    fs::remove_all(fs::path(programs) / L"AngiTQToolbox", ec);
                }

                // Remove Uninstall registry entry
                setProgress(99.0, L"正在清理系统注册表...", L"移除应用卸载记录", L"");
                removeUninstallEntry();

                setProgress(100.0, L"卸载完成！",
                            L"共清理 " + std::to_wstring(filesToDelete.size()) + L" 个文件 · 释放 " + formatSizeMB(totalBytes),
                            L"");
                scheduleSelfDelete = true;
                ok = true;
            } catch (const std::exception& ex) {
                err = utf8ToWide(ex.what());
            }

            CoUninitialize();
            {
                std::lock_guard<std::mutex> lk(mtx);
                if (!ok) errorMsg = err.empty() ? L"卸载过程中发生错误。" : err;
            }
            workerRunning = false;
            PostMessageW(hwnd, WM_APP_WORK_DONE, ok ? 1 : 0, 0);
        });
    }

    void launchInstalledApp() {
        fs::path mainExe = fs::path(installDir) / kAppExeName;
        ShellExecuteW(nullptr, L"open", mainExe.c_str(), nullptr, installDir.c_str(), SW_SHOWNORMAL);
    }

    void triggerSelfDeleteOnExit() {
        if (!scheduleSelfDelete) return;
        std::wstring cmd = L"/c ping 127.0.0.1 -n 2 >nul & del /f /q \"" + selfExePath +
                           L"\" >nul 2>&1 & rmdir /s /q \"" + uninstallDir + L"\" >nul 2>&1";
        ShellExecuteW(nullptr, L"open", L"cmd.exe", cmd.c_str(), nullptr, SW_HIDE);
    }

    // ========================================================================
    // Rendering: 60 FPS Double-Buffered LiquidGlass UI (QQ / 腾讯电脑管家 Style)
    // ========================================================================

    void drawGlassButton(
        Gdiplus::Graphics& g,
        HitId id,
        const Gdiplus::RectF& rc,
        const std::wstring& label,
        bool primary,
        bool danger = false
    ) {
        hitZones.push_back(HitZone{ id, rc });
        bool hov = (hoveredHit == id);
        bool prs = (pressedHit == id);

        Gdiplus::RectF drawRc = rc;
        if (prs) {
            drawRc.Y += S(1.0f);
        }

        float rad = drawRc.Height * 0.5f;
        Gdiplus::GraphicsPath path;
        addRoundedRect(path, drawRc, rad);

        if (primary) {
            // Soft outer glow under primary pill button
            Gdiplus::RectF glowRc(drawRc.X - S(2), drawRc.Y + S(3), drawRc.Width + S(4), drawRc.Height + S(4));
            Gdiplus::GraphicsPath glowPath;
            addRoundedRect(glowPath, glowRc, rad);
            Gdiplus::SolidBrush glowBr(danger
                ? Gdiplus::Color(hov ? 64 : 42, 225, 29, 72)
                : Gdiplus::Color(hov ? 70 : 45, 79, 70, 229));
            g.FillPath(&glowBr, &glowPath);

            Gdiplus::Color c1, c2;
            if (danger) {
                c1 = hov ? Gdiplus::Color(255, 244, 63, 94) : Gdiplus::Color(255, 225, 29, 72);
                c2 = hov ? Gdiplus::Color(255, 239, 68, 68) : Gdiplus::Color(255, 190, 18, 60);
            } else {
                c1 = hov ? Gdiplus::Color(255, 99, 102, 241) : Gdiplus::Color(255, 79, 70, 229);
                c2 = hov ? Gdiplus::Color(255, 59, 130, 246) : Gdiplus::Color(255, 37, 99, 235);
            }
            Gdiplus::LinearGradientBrush grad(
                Gdiplus::PointF(drawRc.X, drawRc.Y),
                Gdiplus::PointF(drawRc.X + drawRc.Width, drawRc.Y + drawRc.Height),
                c1, c2
            );
            g.FillPath(&grad, &path);

            // Top specular glass highlight inside pill
            Gdiplus::RectF sheenRc(drawRc.X + S(2), drawRc.Y + S(1), drawRc.Width - S(4), drawRc.Height * 0.48f);
            Gdiplus::GraphicsPath sheenPath;
            addRoundedRect(sheenPath, sheenRc, sheenRc.Height * 0.5f);
            Gdiplus::LinearGradientBrush sheenBr(
                Gdiplus::PointF(sheenRc.X, sheenRc.Y),
                Gdiplus::PointF(sheenRc.X, sheenRc.Y + sheenRc.Height),
                Gdiplus::Color(92, 255, 255, 255),
                Gdiplus::Color(0, 255, 255, 255)
            );
            g.FillPath(&sheenBr, &sheenPath);

            Gdiplus::Pen borderPen(Gdiplus::Color(110, 255, 255, 255), S(1.0f));
            g.DrawPath(&borderPen, &path);

            Gdiplus::Font font(L"Microsoft YaHei UI", S(14.5f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
            Gdiplus::SolidBrush txtBr(Gdiplus::Color(255, 255, 255, 255));
            Gdiplus::StringFormat sf;
            sf.SetAlignment(Gdiplus::StringAlignmentCenter);
            sf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
            g.DrawString(label.c_str(), -1, &font, drawRc, &sf, &txtBr);
        } else {
            Gdiplus::SolidBrush fillBr(hov ? Gdiplus::Color(235, 255, 255, 255) : Gdiplus::Color(185, 255, 255, 255));
            g.FillPath(&fillBr, &path);
            Gdiplus::Pen borderPen(
                hov ? Gdiplus::Color(180, 79, 70, 229) : Gdiplus::Color(135, 148, 163, 184),
                S(1.1f)
            );
            g.DrawPath(&borderPen, &path);

            Gdiplus::Font font(L"Microsoft YaHei UI", S(13.5f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
            Gdiplus::SolidBrush txtBr(hov ? Gdiplus::Color(255, 55, 48, 163) : Gdiplus::Color(255, 51, 65, 85));
            Gdiplus::StringFormat sf;
            sf.SetAlignment(Gdiplus::StringAlignmentCenter);
            sf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
            g.DrawString(label.c_str(), -1, &font, drawRc, &sf, &txtBr);
        }
    }

    void drawGlassCheckbox(
        Gdiplus::Graphics& g,
        HitId id,
        float x,
        float y,
        float w,
        bool checked,
        const std::wstring& text,
        bool dangerTint = false,
        bool centerOnX = false
    ) {
        float rowH = S(32.0f);
        float boxSz = S(17.0f);
        float gap = S(9.0f);

        Gdiplus::Font font(L"Microsoft YaHei UI", S(13.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
        Gdiplus::StringFormat sf;
        sf.SetAlignment(Gdiplus::StringAlignmentNear);
        sf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
        sf.SetFormatFlags(Gdiplus::StringFormatFlagsNoWrap | Gdiplus::StringFormatFlagsNoClip);

        Gdiplus::RectF measured{};
        g.MeasureString(text.c_str(), -1, &font, Gdiplus::PointF(0.0f, 0.0f), &sf, &measured);
        float textW = measured.Width + S(12.0f);
        float contentW = boxSz + gap + textW;
        float zoneW = std::max(w, contentW);
        float startX = centerOnX ? (x - contentW * 0.5f) : x;

        Gdiplus::RectF zone(startX - S(4.0f), y, (centerOnX ? contentW : zoneW) + S(8.0f), rowH);
        hitZones.push_back(HitZone{ id, zone });
        bool hov = (hoveredHit == id);

        Gdiplus::RectF boxRc(startX, y + (rowH - boxSz) * 0.5f, boxSz, boxSz);
        Gdiplus::GraphicsPath bp;
        addRoundedRect(bp, boxRc, S(5.0f));

        if (checked) {
            Gdiplus::Color accent = dangerTint ? Gdiplus::Color(255, 225, 29, 72) : Gdiplus::Color(255, 79, 70, 229);
            Gdiplus::SolidBrush fill(accent);
            g.FillPath(&fill, &bp);
            Gdiplus::Pen checkPen(Gdiplus::Color(255, 255, 255, 255), S(2.0f));
            checkPen.SetStartCap(Gdiplus::LineCapRound);
            checkPen.SetEndCap(Gdiplus::LineCapRound);
            checkPen.SetLineJoin(Gdiplus::LineJoinRound);
            Gdiplus::PointF pts[3] = {
                { boxRc.X + boxSz * 0.24f, boxRc.Y + boxSz * 0.53f },
                { boxRc.X + boxSz * 0.44f, boxRc.Y + boxSz * 0.73f },
                { boxRc.X + boxSz * 0.78f, boxRc.Y + boxSz * 0.30f }
            };
            g.DrawLines(&checkPen, pts, 3);
        } else {
            Gdiplus::SolidBrush fill(Gdiplus::Color(215, 255, 255, 255));
            g.FillPath(&fill, &bp);
            Gdiplus::Pen pen(hov ? (dangerTint ? Gdiplus::Color(220, 225, 29, 72) : Gdiplus::Color(220, 79, 70, 229))
                                 : Gdiplus::Color(150, 100, 116, 139), S(1.2f));
            g.DrawPath(&pen, &bp);
        }

        Gdiplus::SolidBrush txtBr(hov ? Gdiplus::Color(255, 15, 23, 42) : Gdiplus::Color(255, 51, 65, 85));
        Gdiplus::RectF txtRc(startX + boxSz + gap, y, textW + S(16.0f), rowH);
        g.DrawString(text.c_str(), -1, &font, txtRc, &sf, &txtBr);
    }

    void drawLiquidProgressBar(Gdiplus::Graphics& g, const Gdiplus::RectF& barRc, double pct, bool uninstallTheme) {
        float rad = barRc.Height * 0.5f;
        Gdiplus::GraphicsPath trackPath;
        addRoundedRect(trackPath, barRc, rad);

        // Frosted recessed glass track
        Gdiplus::SolidBrush trackBr(Gdiplus::Color(165, 226, 232, 240));
        g.FillPath(&trackBr, &trackPath);
        Gdiplus::Pen trackPen(Gdiplus::Color(160, 255, 255, 255), S(1.0f));
        g.DrawPath(&trackPen, &trackPath);

        double clamped = std::clamp(pct, 0.0, 100.0);
        float fillW = static_cast<float>(barRc.Width * (clamped / 100.0));
        if (fillW > S(2.0f)) {
            fillW = std::max(fillW, barRc.Height);
            fillW = std::min(fillW, barRc.Width);
            Gdiplus::RectF fillRc(barRc.X, barRc.Y, fillW, barRc.Height);
            Gdiplus::GraphicsPath fillPath;
            addRoundedRect(fillPath, fillRc, rad);

            Gdiplus::Color c1 = uninstallTheme ? Gdiplus::Color(255, 244, 63, 94) : Gdiplus::Color(255, 79, 70, 229);
            Gdiplus::Color c2 = uninstallTheme ? Gdiplus::Color(255, 251, 146, 60) : Gdiplus::Color(255, 37, 99, 235);
            Gdiplus::LinearGradientBrush fillBr(
                Gdiplus::PointF(barRc.X, barRc.Y),
                Gdiplus::PointF(barRc.X + barRc.Width, barRc.Y),
                c1, c2
            );
            g.FillPath(&fillBr, &fillPath);

            // Animated diagonal LiquidGlass shimmer sweep clipped to filled bar
            Gdiplus::GraphicsState st = g.Save();
            g.SetClip(&fillPath);
            float sweepSpan = barRc.Width + S(140.0f);
            float sweepX = barRc.X - S(70.0f) + std::fmod(animPhase * S(150.0f), sweepSpan);
            Gdiplus::RectF shimRc(sweepX, barRc.Y, S(76.0f), barRc.Height);
            Gdiplus::LinearGradientBrush shimBr(
                Gdiplus::PointF(shimRc.X, shimRc.Y),
                Gdiplus::PointF(shimRc.X + shimRc.Width, shimRc.Y),
                Gdiplus::Color(0, 255, 255, 255),
                Gdiplus::Color(0, 255, 255, 255)
            );
            Gdiplus::Color shimCols[3] = {
                Gdiplus::Color(0, 255, 255, 255),
                Gdiplus::Color(125, 255, 255, 255),
                Gdiplus::Color(0, 255, 255, 255)
            };
            Gdiplus::REAL shimPos[3] = { 0.0f, 0.5f, 1.0f };
            shimBr.SetInterpolationColors(shimCols, shimPos, 3);
            g.FillRectangle(&shimBr, shimRc);

            // Top thin specular gloss
            Gdiplus::SolidBrush topGloss(Gdiplus::Color(70, 255, 255, 255));
            g.FillRectangle(&topGloss, barRc.X, barRc.Y, fillW, barRc.Height * 0.42f);
            g.Restore(st);
        }
    }

    void drawHeroIcon(Gdiplus::Graphics& g, float cx, float cy, float size, bool spinningHalo, bool uninstallTheme) {
        // Outer luminous ambient halo
        float pulse = 1.0f + 0.05f * std::sin(animPhase * 2.4f);
        drawRadialOrb(g, cx, cy, size * 0.85f * pulse,
                      uninstallTheme ? Gdiplus::Color(58, 244, 63, 94) : Gdiplus::Color(62, 79, 70, 229));

        // Frosted glass squircle cradle
        Gdiplus::RectF cradle(cx - size * 0.5f, cy - size * 0.5f, size, size);
        Gdiplus::GraphicsPath cp;
        addRoundedRect(cp, cradle, size * 0.26f);
        Gdiplus::LinearGradientBrush cradleBr(
            Gdiplus::PointF(cradle.X, cradle.Y),
            Gdiplus::PointF(cradle.X, cradle.Y + cradle.Height),
            Gdiplus::Color(235, 255, 255, 255),
            Gdiplus::Color(185, 238, 242, 255)
        );
        g.FillPath(&cradleBr, &cp);
        Gdiplus::Pen cradlePen(Gdiplus::Color(215, 255, 255, 255), S(1.4f));
        g.DrawPath(&cradlePen, &cp);

        if (spinningHalo) {
            float ringR = size * 0.62f;
            Gdiplus::Pen arcPen(uninstallTheme ? Gdiplus::Color(210, 225, 29, 72) : Gdiplus::Color(210, 79, 70, 229), S(2.6f));
            arcPen.SetStartCap(Gdiplus::LineCapRound);
            arcPen.SetEndCap(Gdiplus::LineCapRound);
            float startDeg = std::fmod(animPhase * 150.0f, 360.0f);
            g.DrawArc(&arcPen, cx - ringR, cy - ringR, ringR * 2.0f, ringR * 2.0f, startDeg, 115.0f);
        }

        if (appIconPng) {
            float pad = size * 0.13f;
            Gdiplus::RectF imgRc(cradle.X + pad, cradle.Y + pad, size - pad * 2.0f, size - pad * 2.0f);
            g.SetInterpolationMode(Gdiplus::InterpolationModeHighQualityBicubic);
            g.DrawImage(appIconPng, imgRc);
        }
    }

    void render(HDC hdc) {
        RECT clientRc{};
        GetClientRect(hwnd, &clientRc);
        int W = clientRc.right - clientRc.left;
        int H = clientRc.bottom - clientRc.top;
        if (W <= 0 || H <= 0) return;

        // Smooth double-buffering via compatible bitmap
        HDC memDC = CreateCompatibleDC(hdc);
        HBITMAP memBmp = CreateCompatibleBitmap(hdc, W, H);
        HGDIOBJ oldBmp = SelectObject(memDC, memBmp);

        {
            Gdiplus::Graphics g(memDC);
            g.SetSmoothingMode(Gdiplus::SmoothingModeHighQuality);
            g.SetTextRenderingHint(Gdiplus::TextRenderingHintClearTypeGridFit);
            g.SetPixelOffsetMode(Gdiplus::PixelOffsetModeHighQuality);

            hitZones.clear();
            bool isUninstall = (mode == AppMode::Uninstall);

            // 1. Pearlescent LiquidGlass Base Gradient
            Gdiplus::RectF fullRc(0.0f, 0.0f, (float)W, (float)H);
            Gdiplus::LinearGradientBrush bgGrad(
                Gdiplus::PointF(0, 0),
                Gdiplus::PointF((float)W, (float)H),
                isUninstall ? Gdiplus::Color(255, 255, 245, 247) : Gdiplus::Color(255, 244, 247, 255),
                isUninstall ? Gdiplus::Color(255, 243, 238, 255) : Gdiplus::Color(255, 234, 240, 255)
            );
            g.FillRectangle(&bgGrad, fullRc);

            // 2. Animated LiquidGlass Ambient Aurora Orbs
            float ox1 = (float)W * (0.16f + 0.04f * std::sin(animPhase * 0.7f));
            float oy1 = (float)H * (0.18f + 0.04f * std::cos(animPhase * 0.6f));
            float ox2 = (float)W * (0.85f + 0.04f * std::cos(animPhase * 0.8f));
            float oy2 = (float)H * (0.24f + 0.05f * std::sin(animPhase * 0.5f));
            float ox3 = (float)W * (0.55f + 0.05f * std::sin(animPhase * 0.65f));
            float oy3 = (float)H * (0.88f + 0.03f * std::cos(animPhase * 0.75f));

            if (isUninstall) {
                drawRadialOrb(g, ox1, oy1, S(230.0f), Gdiplus::Color(72, 244, 63, 94));
                drawRadialOrb(g, ox2, oy2, S(210.0f), Gdiplus::Color(62, 168, 85, 247));
                drawRadialOrb(g, ox3, oy3, S(200.0f), Gdiplus::Color(52, 251, 146, 60));
            } else {
                drawRadialOrb(g, ox1, oy1, S(240.0f), Gdiplus::Color(74, 79, 70, 229));
                drawRadialOrb(g, ox2, oy2, S(220.0f), Gdiplus::Color(68, 37, 99, 235));
                drawRadialOrb(g, ox3, oy3, S(210.0f), Gdiplus::Color(55, 6, 182, 212));
            }

            // 3. Frosted Translucent Glass Inner Card
            Gdiplus::RectF cardRc(S(14.0f), S(14.0f), (float)W - S(28.0f), (float)H - S(28.0f));
            Gdiplus::GraphicsPath cardPath;
            addRoundedRect(cardPath, cardRc, S(18.0f));
            Gdiplus::LinearGradientBrush cardGrad(
                Gdiplus::PointF(cardRc.X, cardRc.Y),
                Gdiplus::PointF(cardRc.X, cardRc.Y + cardRc.Height),
                Gdiplus::Color(208, 255, 255, 255),
                Gdiplus::Color(178, 248, 250, 255)
            );
            g.FillPath(&cardGrad, &cardPath);

            // Top specular sheen inside glass card
            Gdiplus::RectF topSheen(cardRc.X + S(1), cardRc.Y + S(1), cardRc.Width - S(2), S(78.0f));
            Gdiplus::GraphicsPath topSheenPath;
            addRoundedRect(topSheenPath, topSheen, S(17.0f));
            Gdiplus::LinearGradientBrush sheenGrad(
                Gdiplus::PointF(topSheen.X, topSheen.Y),
                Gdiplus::PointF(topSheen.X, topSheen.Y + topSheen.Height),
                Gdiplus::Color(115, 255, 255, 255),
                Gdiplus::Color(0, 255, 255, 255)
            );
            g.FillPath(&sheenGrad, &topSheenPath);

            // Luminous specular glass border
            Gdiplus::LinearGradientBrush borderGrad(
                Gdiplus::PointF(cardRc.X, cardRc.Y),
                Gdiplus::PointF(cardRc.X + cardRc.Width, cardRc.Y + cardRc.Height),
                Gdiplus::Color(235, 255, 255, 255),
                isUninstall ? Gdiplus::Color(115, 244, 63, 94) : Gdiplus::Color(115, 79, 70, 229)
            );
            Gdiplus::Pen cardBorder(&borderGrad, S(1.3f));
            g.DrawPath(&cardBorder, &cardPath);

            // Outer window hairline edge
            Gdiplus::RectF outerBorderRc(0.5f, 0.5f, (float)W - 1.0f, (float)H - 1.0f);
            Gdiplus::GraphicsPath outerPath;
            addRoundedRect(outerPath, outerBorderRc, S(20.0f));
            Gdiplus::Pen outerPen(Gdiplus::Color(85, 79, 70, 229), S(1.0f));
            g.DrawPath(&outerPen, &outerPath);

            // 4. Custom Frameless Header Bar
            float hdrY = S(26.0f);
            if (appIconPng) {
                g.SetInterpolationMode(Gdiplus::InterpolationModeHighQualityBicubic);
                g.DrawImage(appIconPng, Gdiplus::RectF(S(28.0f), hdrY, S(22.0f), S(22.0f)));
            }
            {
                Gdiplus::Font hdrFont(L"Microsoft YaHei UI", S(13.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush hdrBr(Gdiplus::Color(255, 30, 41, 59));
                std::wstring hdrTitle = isUninstall ? L"AngiTQ工具箱 卸载程序" : L"AngiTQ工具箱 安装向导";
                g.DrawString(hdrTitle.c_str(), -1, &hdrFont, Gdiplus::PointF(S(56.0f), hdrY + S(2.0f)), &hdrBr);

                // Frosted version pill badge
                Gdiplus::RectF verRc(S(202.0f), hdrY + S(2.0f), S(52.0f), S(19.0f));
                Gdiplus::GraphicsPath vp;
                addRoundedRect(vp, verRc, S(9.5f));
                Gdiplus::SolidBrush verBg(isUninstall ? Gdiplus::Color(35, 225, 29, 72) : Gdiplus::Color(32, 79, 70, 229));
                g.FillPath(&verBg, &vp);
                Gdiplus::Font verFont(L"Microsoft YaHei UI", S(10.5f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush verTxt(isUninstall ? Gdiplus::Color(255, 190, 18, 60) : Gdiplus::Color(255, 79, 70, 229));
                Gdiplus::StringFormat sf;
                sf.SetAlignment(Gdiplus::StringAlignmentCenter);
                sf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
                std::wstring vStr = std::wstring(L"v") + kAppVersion;
                g.DrawString(vStr.c_str(), -1, &verFont, verRc, &sf, &verTxt);
            }

            // Minimize & Close Circular Glass Buttons
            float btnSz = S(28.0f);
            Gdiplus::RectF closeRc((float)W - S(26.0f) - btnSz, S(22.0f), btnSz, btnSz);
            Gdiplus::RectF minRc(closeRc.X - btnSz - S(6.0f), S(22.0f), btnSz, btnSz);
            bool busy = (screen == ScreenState::Installing || screen == ScreenState::Uninstalling);

            hitZones.push_back(HitZone{ HitId::MinBtn, minRc });
            if (hoveredHit == HitId::MinBtn) {
                Gdiplus::SolidBrush hb(Gdiplus::Color(40, 79, 70, 229));
                g.FillEllipse(&hb, minRc);
            }
            {
                Gdiplus::Pen mp(Gdiplus::Color(220, 71, 85, 105), S(1.6f));
                mp.SetStartCap(Gdiplus::LineCapRound);
                mp.SetEndCap(Gdiplus::LineCapRound);
                g.DrawLine(&mp, minRc.X + S(9.0f), minRc.Y + btnSz * 0.5f, minRc.X + btnSz - S(9.0f), minRc.Y + btnSz * 0.5f);
            }

            if (!busy) {
                hitZones.push_back(HitZone{ HitId::CloseBtn, closeRc });
                bool chov = (hoveredHit == HitId::CloseBtn);
                if (chov) {
                    Gdiplus::SolidBrush hb(Gdiplus::Color(235, 239, 68, 68));
                    g.FillEllipse(&hb, closeRc);
                }
                Gdiplus::Pen cp(chov ? Gdiplus::Color(255, 255, 255, 255) : Gdiplus::Color(220, 71, 85, 105), S(1.6f));
                cp.SetStartCap(Gdiplus::LineCapRound);
                cp.SetEndCap(Gdiplus::LineCapRound);
                float m = S(9.5f);
                g.DrawLine(&cp, closeRc.X + m, closeRc.Y + m, closeRc.X + btnSz - m, closeRc.Y + btnSz - m);
                g.DrawLine(&cp, closeRc.X + btnSz - m, closeRc.Y + m, closeRc.X + m, closeRc.Y + btnSz - m);
            }

            // 5. Screen-Specific Content
            float cx = (float)W * 0.5f;
            Gdiplus::StringFormat centerSf;
            centerSf.SetAlignment(Gdiplus::StringAlignmentCenter);
            centerSf.SetLineAlignment(Gdiplus::StringAlignmentCenter);

            if (screen == ScreenState::InstallWelcome) {
                drawHeroIcon(g, cx, S(130.0f), S(90.0f), false, false);

                Gdiplus::Font titleFont(L"Microsoft YaHei UI", S(25.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush titleBr(Gdiplus::Color(255, 15, 23, 42));
                g.DrawString(kAppDisplayName, -1, &titleFont,
                             Gdiplus::RectF(S(30), S(190), (float)W - S(60), S(36)), &centerSf, &titleBr);

                Gdiplus::Font subFont(L"Microsoft YaHei UI", S(13.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush subBr(Gdiplus::Color(255, 71, 85, 105));
                std::wstring sub = L"全功能液态玻璃桌面套件 · 极速压缩 · 文件管理 · 图片混淆 · 音视频工具";
                g.DrawString(sub.c_str(), -1, &subFont,
                             Gdiplus::RectF(S(40), S(228), (float)W - S(80), S(24)), &centerSf, &subBr);

                // Big QQ-style glowing LiquidGlass "立即安装" Pill Button
                drawGlassButton(g, HitId::PrimaryBtn,
                                Gdiplus::RectF(cx - S(122.0f), S(276.0f), S(244.0f), S(48.0f)),
                                L"立即安装", true, false);

                // Required space subtle caption
                std::wstring meta = L"版本 v" + std::wstring(kAppVersion) + L"  ·  约需 " +
                                    formatSizeMB(footer.totalRawBytes) + L" 空间（" +
                                    std::to_wstring(footer.totalFiles) + L" 个文件）";
                Gdiplus::Font metaFont(L"Microsoft YaHei UI", S(11.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush metaBr(Gdiplus::Color(255, 100, 116, 139));
                g.DrawString(meta.c_str(), -1, &metaFont,
                             Gdiplus::RectF(S(40), S(336), (float)W - S(80), S(20)), &centerSf, &metaBr);

                // Expandable "自定义安装选项" toggle
                Gdiplus::RectF toggleRc(cx - S(82.0f), S(380.0f), S(164.0f), S(30.0f));
                hitZones.push_back(HitZone{ HitId::ToggleCustom, toggleRc });
                if (hoveredHit == HitId::ToggleCustom) {
                    Gdiplus::GraphicsPath tp;
                    addRoundedRect(tp, toggleRc, S(15.0f));
                    Gdiplus::SolidBrush tb(Gdiplus::Color(28, 79, 70, 229));
                    g.FillPath(&tb, &tp);
                }
                Gdiplus::Font togFont(L"Microsoft YaHei UI", S(12.5f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush togBr(Gdiplus::Color(255, 79, 70, 229));
                std::wstring togText = customExpanded ? L"收起自定义选项  ▴" : L"自定义安装选项  ▾";
                g.DrawString(togText.c_str(), -1, &togFont, toggleRc, &centerSf, &togBr);

                // Expanded Frosted Custom Options Tray
                if (customExpanded) {
                    Gdiplus::RectF trayRc(S(38.0f), S(422.0f), (float)W - S(76.0f), S(114.0f));
                    Gdiplus::GraphicsPath trayPath;
                    addRoundedRect(trayPath, trayRc, S(14.0f));
                    Gdiplus::SolidBrush trayBr(Gdiplus::Color(168, 255, 255, 255));
                    g.FillPath(&trayBr, &trayPath);
                    Gdiplus::Pen trayPen(Gdiplus::Color(150, 203, 213, 225), S(1.0f));
                    g.DrawPath(&trayPen, &trayPath);

                    // Path box + Browse button
                    Gdiplus::RectF pathRc(trayRc.X + S(14.0f), trayRc.Y + S(14.0f), trayRc.Width - S(114.0f), S(34.0f));
                    Gdiplus::GraphicsPath pp;
                    addRoundedRect(pp, pathRc, S(10.0f));
                    Gdiplus::SolidBrush pb(Gdiplus::Color(220, 241, 245, 249));
                    g.FillPath(&pb, &pp);
                    Gdiplus::Pen ppen(Gdiplus::Color(160, 148, 163, 184), S(1.0f));
                    g.DrawPath(&ppen, &pp);

                    Gdiplus::Font pathFont(L"Microsoft YaHei UI", S(12.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                    Gdiplus::SolidBrush pathTxtBr(Gdiplus::Color(255, 30, 41, 59));
                    Gdiplus::StringFormat leftSf;
                    leftSf.SetAlignment(Gdiplus::StringAlignmentNear);
                    leftSf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
                    leftSf.SetTrimming(Gdiplus::StringTrimmingEllipsisPath);
                    leftSf.SetFormatFlags(Gdiplus::StringFormatFlagsNoWrap);
                    Gdiplus::RectF pathTxtRc(pathRc.X + S(10.0f), pathRc.Y, pathRc.Width - S(16.0f), pathRc.Height);
                    g.DrawString(installDir.c_str(), -1, &pathFont, pathTxtRc, &leftSf, &pathTxtBr);

                    drawGlassButton(g, HitId::BrowseBtn,
                                    Gdiplus::RectF(pathRc.X + pathRc.Width + S(8.0f), pathRc.Y, S(78.0f), S(34.0f)),
                                    L"浏览...", false, false);

                    // Three LiquidGlass checkboxes with generous vertical room (zero clipping at any DPI)
                    float cy1 = trayRc.Y + S(52.0f);
                    float cy2 = trayRc.Y + S(81.0f);
                    drawGlassCheckbox(g, HitId::CheckDesktop, trayRc.X + S(16.0f), cy1, S(190.0f), createDesktopLnk, L"创建桌面快捷方式");
                    drawGlassCheckbox(g, HitId::CheckStartMenu, trayRc.X + S(226.0f), cy1, S(260.0f), createStartMenuLnk, L"添加到开始菜单（含卸载入口）");
                    drawGlassCheckbox(g, HitId::CheckLaunch, trayRc.X + S(16.0f), cy2, S(280.0f), launchAfterInstall, L"安装完成后立即启动 AngiTQ工具箱");
                }
            } else if (screen == ScreenState::Installing || screen == ScreenState::Uninstalling) {
                bool uninst = (screen == ScreenState::Uninstalling);
                std::wstring stTitle, stDetail, stFile;
                double pct = 0.0;
                {
                    std::lock_guard<std::mutex> lk(mtx);
                    stTitle = stageTitle;
                    stDetail = detailLine;
                    stFile = currentFileLine;
                    pct = displayPercent;
                }

                drawHeroIcon(g, cx, S(124.0f), S(82.0f), true, uninst);

                // Giant crisp tabular percentage (e.g. "64.8%")
                wchar_t pctBuf[32];
                std::swprintf(pctBuf, 32, L"%.1f%%", std::clamp(pct, 0.0, 100.0));
                Gdiplus::Font pctFont(L"Microsoft YaHei UI", S(34.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush pctBr(uninst ? Gdiplus::Color(255, 225, 29, 72) : Gdiplus::Color(255, 79, 70, 229));
                g.DrawString(pctBuf, -1, &pctFont,
                             Gdiplus::RectF(S(40), S(186), (float)W - S(80), S(46)), &centerSf, &pctBr);

                // Stage title
                Gdiplus::Font stFont(L"Microsoft YaHei UI", S(15.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush stBr(Gdiplus::Color(255, 15, 23, 42));
                g.DrawString(stTitle.c_str(), -1, &stFont,
                             Gdiplus::RectF(S(40), S(238), (float)W - S(80), S(24)), &centerSf, &stBr);

                // Shimmering LiquidGlass Progress Bar
                drawLiquidProgressBar(g, Gdiplus::RectF(S(56.0f), S(282.0f), (float)W - S(112.0f), S(16.0f)), pct, uninst);

                // Byte & File Counter Line
                Gdiplus::Font detFont(L"Microsoft YaHei UI", S(12.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush detBr(Gdiplus::Color(255, 51, 65, 85));
                g.DrawString(stDetail.c_str(), -1, &detFont,
                             Gdiplus::RectF(S(48), S(312), (float)W - S(96), S(22)), &centerSf, &detBr);

                // Live Current File Path
                if (!stFile.empty()) {
                    std::wstring shortFile = truncateMiddle(stFile, 64);
                    Gdiplus::Font fFont(L"Microsoft YaHei UI", S(11.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                    Gdiplus::SolidBrush fBr(Gdiplus::Color(255, 100, 116, 139));
                    g.DrawString(shortFile.c_str(), -1, &fFont,
                                 Gdiplus::RectF(S(48), S(340), (float)W - S(96), S(20)), &centerSf, &fBr);
                }

                // Bottom reassurance note
                Gdiplus::Font noteFont(L"Microsoft YaHei UI", S(11.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush noteBr(Gdiplus::Color(255, 148, 163, 184));
                std::wstring note = uninst ? L"正在安全移除文件，请稍候..." : L"正在高速释放原生组件，请勿关闭窗口...";
                g.DrawString(note.c_str(), -1, &noteFont,
                             Gdiplus::RectF(S(40), S(390), (float)W - S(80), S(20)), &centerSf, &noteBr);
            } else if (screen == ScreenState::InstallDone) {
                drawHeroIcon(g, cx, S(124.0f), S(86.0f), false, false);

                // Emerald check badge overlapping bottom-right of hero icon
                Gdiplus::RectF badgeRc(cx + S(20.0f), S(142.0f), S(30.0f), S(30.0f));
                Gdiplus::SolidBrush bFill(Gdiplus::Color(255, 16, 185, 129));
                g.FillEllipse(&bFill, badgeRc);
                Gdiplus::Pen bBorder(Gdiplus::Color(255, 255, 255, 255), S(2.4f));
                g.DrawEllipse(&bBorder, badgeRc);
                Gdiplus::Pen chkPen(Gdiplus::Color(255, 255, 255, 255), S(2.6f));
                chkPen.SetStartCap(Gdiplus::LineCapRound);
                chkPen.SetEndCap(Gdiplus::LineCapRound);
                Gdiplus::PointF pts[3] = {
                    { badgeRc.X + S(8.0f), badgeRc.Y + S(15.5f) },
                    { badgeRc.X + S(13.0f), badgeRc.Y + S(20.5f) },
                    { badgeRc.X + S(22.0f), badgeRc.Y + S(10.5f) }
                };
                g.DrawLines(&chkPen, pts, 3);

                Gdiplus::Font titleFont(L"Microsoft YaHei UI", S(24.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush titleBr(Gdiplus::Color(255, 15, 23, 42));
                g.DrawString(L"安装完成！", -1, &titleFont,
                             Gdiplus::RectF(S(40), S(186), (float)W - S(80), S(36)), &centerSf, &titleBr);

                Gdiplus::Font subFont(L"Microsoft YaHei UI", S(12.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush subBr(Gdiplus::Color(255, 71, 85, 105));
                std::wstring loc = L"已成功安装至：" + truncateMiddle(installDir, 54);
                g.DrawString(loc.c_str(), -1, &subFont,
                             Gdiplus::RectF(S(40), S(228), (float)W - S(80), S(22)), &centerSf, &subBr);

                std::wstring unHint = L"随时可通过「Windows 设置 -> 应用」或开始菜单中的「卸载 AngiTQ工具箱」进行卸载";
                Gdiplus::Font hintFont(L"Microsoft YaHei UI", S(11.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush hintBr(Gdiplus::Color(255, 100, 116, 139));
                g.DrawString(unHint.c_str(), -1, &hintFont,
                             Gdiplus::RectF(S(40), S(254), (float)W - S(80), S(20)), &centerSf, &hintBr);

                drawGlassButton(g, HitId::PrimaryBtn,
                                Gdiplus::RectF(cx - S(164.0f), S(312.0f), S(188.0f), S(46.0f)),
                                L"立即体验", true, false);
                drawGlassButton(g, HitId::SecondaryBtn,
                                Gdiplus::RectF(cx + S(38.0f), S(312.0f), S(126.0f), S(46.0f)),
                                L"完成", false, false);
            } else if (screen == ScreenState::UninstallConfirm) {
                drawHeroIcon(g, cx, S(116.0f), S(82.0f), false, true);

                Gdiplus::StringFormat noClipCenterSf;
                noClipCenterSf.SetAlignment(Gdiplus::StringAlignmentCenter);
                noClipCenterSf.SetLineAlignment(Gdiplus::StringAlignmentCenter);
                noClipCenterSf.SetFormatFlags(Gdiplus::StringFormatFlagsNoWrap | Gdiplus::StringFormatFlagsNoClip);

                Gdiplus::Font titleFont(L"Microsoft YaHei UI", S(23.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush titleBr(Gdiplus::Color(255, 15, 23, 42));
                g.DrawString(L"确定要卸载 AngiTQ工具箱 吗？", -1, &titleFont,
                             Gdiplus::RectF(S(24), S(174), (float)W - S(48), S(38)), &noClipCenterSf, &titleBr);

                Gdiplus::Font subFont(L"Microsoft YaHei UI", S(12.5f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush subBr(Gdiplus::Color(255, 71, 85, 105));
                std::wstring info = L"安装位置：" + truncateMiddle(uninstallDir, 50);
                g.DrawString(info.c_str(), -1, &subFont,
                             Gdiplus::RectF(S(24), S(214), (float)W - S(48), S(26)), &noClipCenterSf, &subBr);

                std::wstring stats = L"将释放约 " + formatSizeMB(uninstallTotalBytes) + L" 磁盘空间（共 " +
                                     std::to_wstring(uninstallTotalFiles) + L" 个文件）并移除快捷方式";
                Gdiplus::Font stFont(L"Microsoft YaHei UI", S(12.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush stBr(Gdiplus::Color(255, 100, 116, 139));
                g.DrawString(stats.c_str(), -1, &stFont,
                             Gdiplus::RectF(S(24), S(242), (float)W - S(48), S(26)), &noClipCenterSf, &stBr);

                drawGlassCheckbox(g, HitId::CheckCleanData, cx, S(280.0f), S(260.0f),
                                  cleanUserData, L"同时清除用户偏好配置与本地缓存", true, true);

                drawGlassButton(g, HitId::PrimaryBtn,
                                Gdiplus::RectF(cx - S(160.0f), S(334.0f), S(164.0f), S(46.0f)),
                                L"开始卸载", true, true);
                drawGlassButton(g, HitId::SecondaryBtn,
                                Gdiplus::RectF(cx + S(18.0f), S(334.0f), S(142.0f), S(46.0f)),
                                L"暂不卸载", false, false);
            } else if (screen == ScreenState::UninstallDone) {
                drawHeroIcon(g, cx, S(124.0f), S(84.0f), false, true);

                Gdiplus::Font titleFont(L"Microsoft YaHei UI", S(24.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush titleBr(Gdiplus::Color(255, 15, 23, 42));
                g.DrawString(L"卸载完成", -1, &titleFont,
                             Gdiplus::RectF(S(40), S(188), (float)W - S(80), S(36)), &centerSf, &titleBr);

                std::wstring det;
                {
                    std::lock_guard<std::mutex> lk(mtx);
                    det = detailLine;
                }
                Gdiplus::Font subFont(L"Microsoft YaHei UI", S(13.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush subBr(Gdiplus::Color(255, 71, 85, 105));
                g.DrawString(L"感谢您使用 AngiTQ工具箱，已为您彻底清理程序、快捷方式与注册表项。", -1, &subFont,
                             Gdiplus::RectF(S(40), S(230), (float)W - S(80), S(24)), &centerSf, &subBr);

                if (!det.empty()) {
                    Gdiplus::Font dFont(L"Microsoft YaHei UI", S(12.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                    Gdiplus::SolidBrush dBr(Gdiplus::Color(255, 100, 116, 139));
                    g.DrawString(det.c_str(), -1, &dFont,
                                 Gdiplus::RectF(S(40), S(258), (float)W - S(80), S(22)), &centerSf, &dBr);
                }

                drawGlassButton(g, HitId::PrimaryBtn,
                                Gdiplus::RectF(cx - S(96.0f), S(316.0f), S(192.0f), S(46.0f)),
                                L"完成", true, false);
            } else if (screen == ScreenState::Error) {
                drawHeroIcon(g, cx, S(120.0f), S(80.0f), false, true);

                Gdiplus::Font titleFont(L"Microsoft YaHei UI", S(22.0f), Gdiplus::FontStyleBold, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush titleBr(Gdiplus::Color(255, 225, 29, 72));
                g.DrawString(mode == AppMode::Uninstall ? L"卸载未能完成" : L"安装未能完成", -1, &titleFont,
                             Gdiplus::RectF(S(40), S(182), (float)W - S(80), S(34)), &centerSf, &titleBr);

                std::wstring err;
                {
                    std::lock_guard<std::mutex> lk(mtx);
                    err = errorMsg;
                }
                Gdiplus::Font errFont(L"Microsoft YaHei UI", S(13.0f), Gdiplus::FontStyleRegular, Gdiplus::UnitPixel);
                Gdiplus::SolidBrush errBr(Gdiplus::Color(255, 51, 65, 85));
                g.DrawString(err.c_str(), -1, &errFont,
                             Gdiplus::RectF(S(54), S(224), (float)W - S(108), S(72)), &centerSf, &errBr);

                drawGlassButton(g, HitId::PrimaryBtn,
                                Gdiplus::RectF(cx - S(90.0f), S(326.0f), S(180.0f), S(44.0f)),
                                L"关闭", false, false);
            }
        }

        BitBlt(hdc, 0, 0, W, H, memDC, 0, 0, SRCCOPY);
        SelectObject(memDC, oldBmp);
        DeleteObject(memBmp);
        DeleteDC(memDC);
    }

    HitId hitTest(int x, int y) const {
        Gdiplus::PointF pt((float)x, (float)y);
        for (auto it = hitZones.rbegin(); it != hitZones.rend(); ++it) {
            if (it->rect.Contains(pt)) return it->id;
        }
        return HitId::None;
    }

    void handleClick(HitId id) {
        switch (id) {
            case HitId::CloseBtn:
                if (!workerRunning) DestroyWindow(hwnd);
                break;
            case HitId::MinBtn:
                ShowWindow(hwnd, SW_MINIMIZE);
                break;
            case HitId::ToggleCustom:
                if (screen == ScreenState::InstallWelcome) {
                    customExpanded = !customExpanded;
                    updateWindowGeometry(false);
                    InvalidateRect(hwnd, nullptr, FALSE);
                }
                break;
            case HitId::BrowseBtn:
                if (screen == ScreenState::InstallWelcome) {
                    std::wstring chosen;
                    if (browseForFolder(hwnd, installDir, chosen)) {
                        installDir = chosen;
                        InvalidateRect(hwnd, nullptr, FALSE);
                    }
                }
                break;
            case HitId::CheckDesktop:
                createDesktopLnk = !createDesktopLnk;
                InvalidateRect(hwnd, nullptr, FALSE);
                break;
            case HitId::CheckStartMenu:
                createStartMenuLnk = !createStartMenuLnk;
                InvalidateRect(hwnd, nullptr, FALSE);
                break;
            case HitId::CheckLaunch:
                launchAfterInstall = !launchAfterInstall;
                InvalidateRect(hwnd, nullptr, FALSE);
                break;
            case HitId::CheckCleanData:
                cleanUserData = !cleanUserData;
                InvalidateRect(hwnd, nullptr, FALSE);
                break;
            case HitId::PrimaryBtn:
                if (screen == ScreenState::InstallWelcome) {
                    startInstallWorker();
                } else if (screen == ScreenState::InstallDone) {
                    launchInstalledApp();
                    DestroyWindow(hwnd);
                } else if (screen == ScreenState::UninstallConfirm) {
                    startUninstallWorker();
                } else if (screen == ScreenState::UninstallDone || screen == ScreenState::Error) {
                    DestroyWindow(hwnd);
                }
                break;
            case HitId::SecondaryBtn:
                if (screen == ScreenState::InstallDone) {
                    DestroyWindow(hwnd);
                } else if (screen == ScreenState::UninstallConfirm) {
                    DestroyWindow(hwnd);
                }
                break;
            default:
                break;
        }
    }
};

static LRESULT CALLBACK SetupWndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    auto* app = reinterpret_cast<SetupApp*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (msg) {
        case WM_NCCREATE: {
            auto* cs = reinterpret_cast<CREATESTRUCTW*>(lParam);
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
            return TRUE;
        }
        case WM_ERASEBKGND:
            return 1;
        case WM_PAINT: {
            PAINTSTRUCT ps{};
            HDC hdc = BeginPaint(hwnd, &ps);
            if (app) app->render(hdc);
            EndPaint(hwnd, &ps);
            return 0;
        }
        case WM_TIMER: {
            if (app && wParam == kAnimTimerId) {
                app->animPhase += 0.032f;
                {
                    std::lock_guard<std::mutex> lk(app->mtx);
                    double diff = app->progressPercent - app->displayPercent;
                    if (std::abs(diff) < 0.08) app->displayPercent = app->progressPercent;
                    else app->displayPercent += diff * 0.28;
                }
                InvalidateRect(hwnd, nullptr, FALSE);
            }
            return 0;
        }
        case WM_MOUSEMOVE: {
            if (app) {
                int x = GET_X_LPARAM(lParam);
                int y = GET_Y_LPARAM(lParam);
                HitId h = app->hitTest(x, y);
                if (h != app->hoveredHit) {
                    app->hoveredHit = h;
                    InvalidateRect(hwnd, nullptr, FALSE);
                }
                SetCursor(LoadCursorW(nullptr, h != HitId::None ? IDC_HAND : IDC_ARROW));
                TRACKMOUSEEVENT tme{ sizeof(tme), TME_LEAVE, hwnd, 0 };
                TrackMouseEvent(&tme);
            }
            return 0;
        }
        case WM_MOUSELEAVE: {
            if (app && app->hoveredHit != HitId::None) {
                app->hoveredHit = HitId::None;
                InvalidateRect(hwnd, nullptr, FALSE);
            }
            return 0;
        }
        case WM_LBUTTONDOWN: {
            if (app) {
                int x = GET_X_LPARAM(lParam);
                int y = GET_Y_LPARAM(lParam);
                HitId h = app->hitTest(x, y);
                if (h != HitId::None) {
                    app->pressedHit = h;
                    SetCapture(hwnd);
                    InvalidateRect(hwnd, nullptr, FALSE);
                } else {
                    // Drag frameless LiquidGlass window smoothly from any blank area
                    ReleaseCapture();
                    SendMessageW(hwnd, WM_NCLBUTTONDOWN, HTCAPTION, 0);
                }
            }
            return 0;
        }
        case WM_LBUTTONUP: {
            if (app && app->pressedHit != HitId::None) {
                HitId clicked = app->pressedHit;
                app->pressedHit = HitId::None;
                ReleaseCapture();
                int x = GET_X_LPARAM(lParam);
                int y = GET_Y_LPARAM(lParam);
                InvalidateRect(hwnd, nullptr, FALSE);
                if (app->hitTest(x, y) == clicked) {
                    app->handleClick(clicked);
                }
            }
            return 0;
        }
        case WM_APP_WORK_DONE: {
            if (app) {
                bool ok = (wParam != 0);
                if (app->workerThread.joinable()) app->workerThread.join();
                if (!ok) {
                    app->screen = ScreenState::Error;
                } else if (app->mode == AppMode::Install) {
                    app->displayPercent = 100.0;
                    app->screen = ScreenState::InstallDone;
                    // Auto-launch if user kept launchAfterInstall checked and later clicks 完成/立即体验
                } else {
                    app->displayPercent = 100.0;
                    app->screen = ScreenState::UninstallDone;
                }
                InvalidateRect(hwnd, nullptr, FALSE);
            }
            return 0;
        }
        case WM_DESTROY: {
            KillTimer(hwnd, kAnimTimerId);
            if (app && app->workerThread.joinable()) app->workerThread.join();
            PostQuitMessage(0);
            return 0;
        }
        default:
            return DefWindowProcW(hwnd, msg, wParam, lParam);
    }
}

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, LPWSTR, int nCmdShow) {
    // Parse standard Windows installer/uninstaller CLI flags
    // Supports: --verify-payload, --uninstall, /uninstall, /S, /SILENT, /VERYSILENT, /Q, /QN, --silent, --quiet, --clean-data
    int argc = 0;
    LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    bool flagVerify = false;
    bool flagUninstall = false;
    bool flagSilent = false;
    bool flagCleanData = false;
    for (int i = 1; i < argc; ++i) {
        std::wstring arg = argv[i];
        std::transform(arg.begin(), arg.end(), arg.begin(), ::towlower);
        if (arg == L"--verify-payload") flagVerify = true;
        if (arg == L"--uninstall" || arg == L"/uninstall" || arg == L"-uninstall" || arg == L"/u") flagUninstall = true;
        if (arg == L"/s" || arg == L"-s" || arg == L"/silent" || arg == L"/verysilent" ||
            arg == L"/q" || arg == L"/qn" || arg == L"/quiet" || arg == L"--silent" || arg == L"--quiet") {
            flagSilent = true;
        }
        if (arg == L"--clean-data" || arg == L"/cleandata") flagCleanData = true;
    }
    if (argv) LocalFree(argv);

    std::wstring selfExe = getSelfExePath();
    if (flagVerify) {
        if (AttachConsole(ATTACH_PARENT_PROCESS)) {
            FILE* fpOut = nullptr;
            FILE* fpErr = nullptr;
            freopen_s(&fpOut, "CONOUT$", "w", stdout);
            freopen_s(&fpErr, "CONOUT$", "w", stderr);
        }
        return runVerifyPayloadCli(selfExe);
    }

    // Detect Uninstall vs Install mode BEFORE creating any window (supports silent /S uninstall for PC managers!)
    std::wstring exeNameLower = fs::path(selfExe).filename().wstring();
    std::transform(exeNameLower.begin(), exeNameLower.end(), exeNameLower.begin(), ::towlower);
    SetupFooter probedFooter{};
    uint64_t selfSize = 0;
    bool hasPayload = readFooterFromSelf(selfExe, probedFooter, selfSize);
    bool isUninstallMode = flagUninstall || exeNameLower.find(L"uninstall") != std::wstring::npos || !hasPayload;

    if (isUninstallMode) {
        // Move CWD out of install folder so neither we nor caller holds a lock on the install directory
        wchar_t tmpDir[MAX_PATH]{};
        if (GetTempPathW(MAX_PATH, tmpDir) > 0) {
            SetCurrentDirectoryW(tmpDir);
        }
        std::wstring resolvedDir = resolveInstalledDirForUninstall(selfExe);
        if (flagSilent) {
            return runSilentUninstall(selfExe, resolvedDir, flagCleanData);
        }
    }

    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

    Gdiplus::GdiplusStartupInput gdipInput;
    ULONG_PTR gdipToken = 0;
    Gdiplus::GdiplusStartup(&gdipToken, &gdipInput, nullptr);

    SetupApp app;
    app.hInst = hInstance;
    app.selfExePath = selfExe;
    app.hasPayload = hasPayload;
    app.footer = probedFooter;
    app.appIconPng = loadEmbeddedPng(hInstance, IDR_APPICON_PNG);

    if (isUninstallMode) {
        app.mode = AppMode::Uninstall;
        app.screen = ScreenState::UninstallConfirm;
        app.uninstallDir = resolveInstalledDirForUninstall(selfExe);
        app.scanUninstallDirectory();
    } else {
        app.mode = AppMode::Install;
        app.screen = ScreenState::InstallWelcome;
        app.installDir = getDefaultInstallDir();
    }

    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.style = CS_HREDRAW | CS_VREDRAW;
    wc.lpfnWndProc = SetupWndProc;
    wc.hInstance = hInstance;
    wc.hIcon = LoadIconW(hInstance, MAKEINTRESOURCEW(IDI_APPICON));
    wc.hIconSm = LoadIconW(hInstance, MAKEINTRESOURCEW(IDI_APPICON));
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = kWndClassName;
    RegisterClassExW(&wc);

    std::wstring winTitle = (app.mode == AppMode::Uninstall)
        ? L"卸载 AngiTQ工具箱"
        : L"AngiTQ工具箱 v3.0.2 安装向导";

    HWND hwnd = CreateWindowExW(
        WS_EX_APPWINDOW,
        kWndClassName,
        winTitle.c_str(),
        WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU,
        0, 0, 660, 452,
        nullptr, nullptr, hInstance, &app
    );
    app.hwnd = hwnd;

    // Resolve Per-Monitor DPI cleanly
    UINT dpi = 96;
    HMODULE hUser32 = GetModuleHandleW(L"user32.dll");
    if (hUser32) {
        using GetDpiForWindowFn = UINT(WINAPI*)(HWND);
        auto fn = reinterpret_cast<GetDpiForWindowFn>(GetProcAddress(hUser32, "GetDpiForWindow"));
        if (fn) dpi = fn(hwnd);
    }
    app.dpiScale = std::max(1.0f, (float)dpi / 96.0f);

    // Enable Windows 11 native DWM rounded corners & drop shadow if supported
    const DWORD kDwmwaWindowCornerPreference = 33;
    const DWORD kDwmwcpRound = 2;
    DwmSetWindowAttribute(hwnd, kDwmwaWindowCornerPreference, &kDwmwcpRound, sizeof(kDwmwcpRound));

    app.updateWindowGeometry(true);
    SetTimer(hwnd, kAnimTimerId, 16, nullptr); // ~60 FPS smooth animations & progress shimmer
    ShowWindow(hwnd, nCmdShow);
    UpdateWindow(hwnd);

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    app.triggerSelfDeleteOnExit();
    delete app.appIconPng;
    Gdiplus::GdiplusShutdown(gdipToken);
    CoUninitialize();
    return 0;
}

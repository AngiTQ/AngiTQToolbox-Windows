#include "SetupFormat.h"

#include <windows.h>
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

extern "C" {
#include "7zCrc.h"
#include "Alloc.h"
#include "Bra.h"
#include "Lzma2Enc.h"
}

namespace fs = std::filesystem;
using namespace angitq_setup;

struct PackEntry {
    fs::path absPath;
    std::string relUtf8;
    bool isDir = false;
    uint64_t size = 0;
    uint8_t tag = kTagFile;
};

static std::string toUtf8(const std::wstring& w) {
    if (w.empty()) return {};
    int needed = WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), nullptr, 0, nullptr, nullptr);
    std::string out(needed, '\0');
    WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), out.data(), needed, nullptr, nullptr);
    return out;
}

static std::string normalizeRelPath(const fs::path& rel) {
    std::string s = toUtf8(rel.wstring());
    for (char& c : s) {
        if (c == '\\') c = '/';
    }
    return s;
}

static uint8_t probeEntryBcjTag(const fs::path& absPath, uint64_t fileSize) {
    if (fileSize < 512) return kTagFile;
    std::ifstream f(absPath, std::ios::binary);
    if (!f.is_open()) return kTagFile;
    uint8_t hdr[1024]{};
    f.read(reinterpret_cast<char*>(hdr), sizeof(hdr));
    std::streamsize got = f.gcount();
    if (got < 0x40) return kTagFile;
    return detectPeBcjTag(hdr, (size_t)got);
}

// Streaming input adapter feeding [tag + relPath + size (+ origCrc32 if BCJ) + bytes]* + EOF to Lzma2Enc
struct PackSeqInStream {
    ISeqInStream vt;
    const std::vector<PackEntry>* entries = nullptr;
    size_t entryIdx = 0;
    bool eofSent = false;
    std::vector<uint8_t> headerBuf;
    size_t headerPos = 0;
    std::vector<uint8_t> bcjBuf;
    size_t bcjPos = 0;
    std::ifstream curFile;
    uint64_t curRemaining = 0;
    uint64_t totalStreamBytes = 0;
};

static SRes PackInRead(ISeqInStreamPtr p, void* buf, size_t* size) {
    auto* self = reinterpret_cast<PackSeqInStream*>(const_cast<ISeqInStream*>(p));
    uint8_t* dst = static_cast<uint8_t*>(buf);
    size_t cap = *size;
    size_t written = 0;

    while (written < cap) {
        // 1. Drain pending entry header bytes
        if (self->headerPos < self->headerBuf.size()) {
            size_t avail = self->headerBuf.size() - self->headerPos;
            size_t n = std::min(cap - written, avail);
            std::memcpy(dst + written, self->headerBuf.data() + self->headerPos, n);
            self->headerPos += n;
            written += n;
            self->totalStreamBytes += n;
            continue;
        }

        // 2a. Drain BCJ-transformed PE buffer if active
        if (self->bcjPos < self->bcjBuf.size()) {
            size_t avail = self->bcjBuf.size() - self->bcjPos;
            size_t n = std::min(cap - written, avail);
            std::memcpy(dst + written, self->bcjBuf.data() + self->bcjPos, n);
            self->bcjPos += n;
            written += n;
            self->totalStreamBytes += n;
            if (self->bcjPos >= self->bcjBuf.size()) {
                self->bcjBuf.clear();
                self->bcjBuf.shrink_to_fit();
                self->bcjPos = 0;
                self->entryIdx++;
            }
            continue;
        }

        // 2b. Drain raw open file body
        if (self->curRemaining > 0) {
            size_t toRead = (size_t)std::min<uint64_t>(cap - written, self->curRemaining);
            self->curFile.read(reinterpret_cast<char*>(dst + written), (std::streamsize)toRead);
            std::streamsize got = self->curFile.gcount();
            if (got <= 0) {
                return SZ_ERROR_READ;
            }
            written += (size_t)got;
            self->curRemaining -= (uint64_t)got;
            self->totalStreamBytes += (uint64_t)got;
            if (self->curRemaining == 0) {
                self->curFile.close();
                self->entryIdx++;
            }
            continue;
        }

        // 3. Emit EOF tag once all entries are finished
        if (self->entryIdx >= self->entries->size()) {
            if (!self->eofSent) {
                self->eofSent = true;
                dst[written++] = kTagEof;
                self->totalStreamBytes += 1;
            }
            break;
        }

        // 4. Prepare next entry header (+ optional lossless BCJ branch filter for PE executables)
        const PackEntry& e = (*self->entries)[self->entryIdx];
        self->headerBuf.clear();
        self->headerPos = 0;
        uint16_t pathLen = (uint16_t)e.relUtf8.size();
        if (e.isDir) {
            self->headerBuf.push_back(kTagDir);
            self->headerBuf.push_back((uint8_t)(pathLen & 0xFF));
            self->headerBuf.push_back((uint8_t)((pathLen >> 8) & 0xFF));
            self->headerBuf.insert(self->headerBuf.end(), e.relUtf8.begin(), e.relUtf8.end());
            self->entryIdx++;
        } else if (isBcjFileTag(e.tag) && e.size > 0) {
            std::ifstream inFile(e.absPath, std::ios::binary);
            if (!inFile.is_open()) {
                std::fprintf(stderr, "Failed to open PE input file: %s\n", e.relUtf8.c_str());
                return SZ_ERROR_READ;
            }
            self->bcjBuf.resize((size_t)e.size);
            self->bcjPos = 0;
            inFile.read(reinterpret_cast<char*>(self->bcjBuf.data()), (std::streamsize)e.size);
            if ((uint64_t)inFile.gcount() != e.size) {
                std::fprintf(stderr, "Truncated read for PE file: %s\n", e.relUtf8.c_str());
                return SZ_ERROR_READ;
            }
            inFile.close();

            // Compute exact raw CRC32 BEFORE applying lossless BCJ filter so Setup/CI verifies bit-for-bit round-trip
            uint32_t origCrc = CrcCalc(self->bcjBuf.data(), self->bcjBuf.size());

            if (e.tag == kTagFileBcjX86) {
                UInt32 state = Z7_BRANCH_CONV_ST_X86_STATE_INIT_VAL;
                z7_BranchConvSt_X86_Enc(self->bcjBuf.data(), self->bcjBuf.size(), 0, &state);
            } else if (e.tag == kTagFileBcjArm64) {
                z7_BranchConv_ARM64_Enc(self->bcjBuf.data(), self->bcjBuf.size(), 0);
            }

            self->headerBuf.push_back(e.tag);
            self->headerBuf.push_back((uint8_t)(pathLen & 0xFF));
            self->headerBuf.push_back((uint8_t)((pathLen >> 8) & 0xFF));
            self->headerBuf.insert(self->headerBuf.end(), e.relUtf8.begin(), e.relUtf8.end());
            for (int b = 0; b < 8; ++b) {
                self->headerBuf.push_back((uint8_t)((e.size >> (b * 8)) & 0xFF));
            }
            for (int b = 0; b < 4; ++b) {
                self->headerBuf.push_back((uint8_t)((origCrc >> (b * 8)) & 0xFF));
            }
        } else {
            self->headerBuf.push_back(kTagFile);
            self->headerBuf.push_back((uint8_t)(pathLen & 0xFF));
            self->headerBuf.push_back((uint8_t)((pathLen >> 8) & 0xFF));
            self->headerBuf.insert(self->headerBuf.end(), e.relUtf8.begin(), e.relUtf8.end());
            for (int b = 0; b < 8; ++b) {
                self->headerBuf.push_back((uint8_t)((e.size >> (b * 8)) & 0xFF));
            }
            if (e.size > 0) {
                self->curFile.open(e.absPath, std::ios::binary);
                if (!self->curFile.is_open()) {
                    std::fprintf(stderr, "Failed to open input file: %s\n", e.relUtf8.c_str());
                    return SZ_ERROR_READ;
                }
                self->curRemaining = e.size;
            } else {
                self->entryIdx++;
            }
        }
    }

    *size = written;
    return SZ_OK;
}

struct PackSeqOutStream {
    ISeqOutStream vt;
    std::ofstream* out = nullptr;
    uint64_t writtenBytes = 0;
    uint32_t crc = CRC_INIT_VAL;
};

static size_t PackOutWrite(ISeqOutStreamPtr p, const void* buf, size_t size) {
    auto* self = reinterpret_cast<PackSeqOutStream*>(const_cast<ISeqOutStream*>(p));
    self->out->write(static_cast<const char*>(buf), (std::streamsize)size);
    if (!self->out->good()) return 0;
    self->crc = CrcUpdate(self->crc, buf, size);
    self->writtenBytes += size;
    return size;
}

int wmain(int argc, wchar_t** argv) {
    if (argc < 4) {
        std::fprintf(stderr, "Usage: AngiTQPacker.exe <AngiTQSetup.exe> <dist_dir> <output_installer.exe>\n");
        return 1;
    }

    CrcGenerateTable();

    fs::path stubPath(argv[1]);
    fs::path distDir(argv[2]);
    fs::path outPath(argv[3]);

    if (!fs::exists(stubPath) || !fs::is_regular_file(stubPath)) {
        std::fprintf(stderr, "Error: stub EXE not found.\n");
        return 2;
    }
    if (!fs::exists(distDir) || !fs::is_directory(distDir)) {
        std::fprintf(stderr, "Error: dist directory not found.\n");
        return 3;
    }

    std::vector<PackEntry> dirs;
    std::vector<PackEntry> files;
    uint64_t totalRawBytes = 0;
    uint32_t bcjCount = 0;

    for (const auto& entry : fs::recursive_directory_iterator(distDir)) {
        fs::path rel = fs::relative(entry.path(), distDir);
        std::string relUtf8 = normalizeRelPath(rel);
        if (relUtf8.empty()) continue;

        if (entry.is_directory()) {
            dirs.push_back({ entry.path(), relUtf8, true, 0, kTagDir });
        } else if (entry.is_regular_file()) {
            uint64_t sz = entry.file_size();
            uint8_t tag = probeEntryBcjTag(entry.path(), sz);
            if (isBcjFileTag(tag)) bcjCount++;
            files.push_back({ entry.path(), relUtf8, false, sz, tag });
            totalRawBytes += sz;
        }
    }

    // Sort files by BCJ filter tag, extension, then path to maximize solid LZMA2 dictionary matches
    std::sort(dirs.begin(), dirs.end(), [](const PackEntry& a, const PackEntry& b) {
        return a.relUtf8 < b.relUtf8;
    });
    std::sort(files.begin(), files.end(), [](const PackEntry& a, const PackEntry& b) {
        if (a.tag != b.tag) return a.tag < b.tag;
        auto ea = a.absPath.extension().wstring();
        auto eb = b.absPath.extension().wstring();
        if (ea != eb) return ea < eb;
        return a.relUtf8 < b.relUtf8;
    });

    std::vector<PackEntry> allEntries;
    allEntries.reserve(dirs.size() + files.size());
    allEntries.insert(allEntries.end(), dirs.begin(), dirs.end());
    allEntries.insert(allEntries.end(), files.begin(), files.end());

    if (outPath.has_parent_path()) {
        fs::create_directories(outPath.parent_path());
    }

    std::ifstream stubIn(stubPath, std::ios::binary);
    if (!stubIn.is_open()) {
        std::fprintf(stderr, "Failed to open stub for reading\n");
        return 4;
    }
    std::ofstream out(outPath, std::ios::binary | std::ios::trunc);
    if (!out.is_open()) {
        std::fprintf(stderr, "Failed to create output EXE\n");
        return 5;
    }

    // 1. Copy AngiTQSetup.exe stub verbatim
    std::vector<char> copyBuf(256 * 1024);
    uint64_t stubSize = 0;
    while (stubIn) {
        stubIn.read(copyBuf.data(), (std::streamsize)copyBuf.size());
        std::streamsize n = stubIn.gcount();
        if (n > 0) {
            out.write(copyBuf.data(), n);
            stubSize += (uint64_t)n;
        }
    }
    stubIn.close();
    if (!out.good() || stubSize == 0) {
        std::fprintf(stderr, "Failed writing stub bytes\n");
        return 6;
    }

    // 2. Solid LZMA2 (Level 9, 64MB dictionary, single 128MB solid block) + BCJ PE filter
    CLzma2EncHandle enc = Lzma2Enc_Create(&g_Alloc, &g_BigAlloc);
    if (!enc) {
        std::fprintf(stderr, "Lzma2Enc_Create failed\n");
        return 7;
    }

    CLzma2EncProps props;
    Lzma2EncProps_Init(&props);
    props.lzmaProps.level = 9;
    props.lzmaProps.dictSize = 64u * 1024u * 1024u;
    props.blockSize = 128u * 1024u * 1024u;
    props.numTotalThreads = 4;
    Lzma2EncProps_Normalize(&props);

    SRes res = Lzma2Enc_SetProps(enc, &props);
    if (res != SZ_OK) {
        std::fprintf(stderr, "Lzma2Enc_SetProps failed: %d\n", (int)res);
        Lzma2Enc_Destroy(enc);
        return 8;
    }

    Byte lzma2Prop = Lzma2Enc_WriteProperties(enc);

    PackSeqInStream inStream{};
    inStream.vt.Read = PackInRead;
    inStream.entries = &allEntries;

    PackSeqOutStream outStream{};
    outStream.vt.Write = PackOutWrite;
    outStream.out = &out;

    std::printf("[AngiTQPacker] Packing %zu files (%u BCJ-filtered PE, %zu dirs), raw %.2f MB -> solid LZMA2 (L9/64MB)...\n",
                files.size(), bcjCount, dirs.size(), (double)totalRawBytes / (1024.0 * 1024.0));

    res = Lzma2Enc_Encode2(enc, &outStream.vt, nullptr, nullptr, &inStream.vt, nullptr, 0, nullptr);
    Lzma2Enc_Destroy(enc);

    if (res != SZ_OK) {
        std::fprintf(stderr, "Lzma2Enc_Encode2 failed: %d\n", (int)res);
        return 9;
    }

    // 3. Write 48-byte SetupFooter
    SetupFooter footer{};
    std::memcpy(footer.magic, kSetupMagic, sizeof(kSetupMagic));
    footer.headerVersion = kHeaderVersion;
    footer.totalFiles = (uint32_t)files.size();
    footer.stubSize = stubSize;
    footer.payloadSize = outStream.writtenBytes;
    footer.totalRawBytes = totalRawBytes;
    footer.payloadCrc32 = CRC_GET_DIGEST(outStream.crc);
    footer.lzma2Prop = lzma2Prop;

    out.write(reinterpret_cast<const char*>(&footer), sizeof(footer));
    out.flush();
    out.close();

    uint64_t finalSize = stubSize + outStream.writtenBytes + sizeof(footer);
    double ratio = totalRawBytes > 0 ? (100.0 * (double)outStream.writtenBytes / (double)totalRawBytes) : 0.0;
    std::printf("[AngiTQPacker] OK! Stub: %.2f KB | Payload: %.2f MB (%.1f%%) | Final EXE: %.2f MB | CRC32: 0x%08X\n",
                (double)stubSize / 1024.0,
                (double)outStream.writtenBytes / (1024.0 * 1024.0),
                ratio,
                (double)finalSize / (1024.0 * 1024.0),
                footer.payloadCrc32);
    return 0;
}

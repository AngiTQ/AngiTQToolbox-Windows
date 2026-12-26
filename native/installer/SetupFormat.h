#pragma once

#include <cstdint>
#include <cstring>

namespace angitq_setup {

static constexpr char kSetupMagic[8] = { 'A', 'N', 'G', 'I', 'T', 'Q', '0', '7' };
static constexpr uint32_t kHeaderVersion = 1;

static constexpr uint8_t kTagEof          = 0;
static constexpr uint8_t kTagDir          = 1;
static constexpr uint8_t kTagFile         = 2;
static constexpr uint8_t kTagFileBcjX86   = 3; // PE x86/x64 executable pre-filtered with 7-Zip BCJ X86 (+ 4-byte raw CRC32)
static constexpr uint8_t kTagFileBcjArm64 = 4; // PE ARM64 executable pre-filtered with 7-Zip BCJ ARM64 (+ 4-byte raw CRC32)

inline bool isFileTag(uint8_t tag) {
    return tag == kTagFile || tag == kTagFileBcjX86 || tag == kTagFileBcjArm64;
}

inline bool isBcjFileTag(uint8_t tag) {
    return tag == kTagFileBcjX86 || tag == kTagFileBcjArm64;
}

inline uint8_t detectPeBcjTag(const uint8_t* hdr, size_t len) {
    if (!hdr || len < 0x40 || hdr[0] != 'M' || hdr[1] != 'Z') return kTagFile;
    uint32_t peOff = (uint32_t)hdr[0x3C] |
                     ((uint32_t)hdr[0x3D] << 8) |
                     ((uint32_t)hdr[0x3E] << 16) |
                     ((uint32_t)hdr[0x3F] << 24);
    if (peOff + 6 > len) return kTagFile;
    if (hdr[peOff] != 'P' || hdr[peOff + 1] != 'E' || hdr[peOff + 2] != 0 || hdr[peOff + 3] != 0)
        return kTagFile;
    uint16_t machine = (uint16_t)hdr[peOff + 4] | ((uint16_t)hdr[peOff + 5] << 8);
    if (machine == 0x8664 || machine == 0x014C) return kTagFileBcjX86;
    if (machine == 0xAA64) return kTagFileBcjArm64;
    return kTagFile;
}

#pragma pack(push, 1)
struct SetupFooter {
    char     magic[8];
    uint32_t headerVersion;
    uint32_t totalFiles;
    uint64_t stubSize;
    uint64_t payloadSize;
    uint64_t totalRawBytes;
    uint32_t payloadCrc32;
    uint8_t  lzma2Prop;
    uint8_t  reserved[3];
};
#pragma pack(pop)

static_assert(sizeof(SetupFooter) == 48, "SetupFooter must be exactly 48 bytes");

inline bool isValidFooter(const SetupFooter& f, uint64_t exeTotalSize) {
    if (std::memcmp(f.magic, kSetupMagic, sizeof(kSetupMagic)) != 0) return false;
    if (f.headerVersion != kHeaderVersion) return false;
    if (f.stubSize == 0 || f.payloadSize == 0) return false;
    if (f.stubSize + f.payloadSize + sizeof(SetupFooter) != exeTotalSize) return false;
    return true;
}

} // namespace angitq_setup

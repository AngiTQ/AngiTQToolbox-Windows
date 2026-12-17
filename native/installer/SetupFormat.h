#pragma once
#include <cstdint>
#include <cstring>

namespace angitq_setup {

static constexpr char kSetupMagic[8] = { 'A', 'N', 'G', 'I', 'T', 'Q', '0', '7' };
static constexpr uint32_t kHeaderVersion = 1;

static constexpr uint8_t kTagEof  = 0;
static constexpr uint8_t kTagDir  = 1;
static constexpr uint8_t kTagFile = 2;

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

#!/usr/bin/env bash
# Builds a 100% static, ZERO-NETWORK, slim ffmpeg.exe inside MSYS2 CLANG64 (x64) or CLANGARM64 (ARM64).
# - Compiles out ALL network/socket/TLS/HTTP/RTSP/RTMP/HLS/FTP protocols (--disable-network)
# - On x64 (CLANG64), builds slim static x265 4.1 (8-bit + 10-bit only, trimming 12-bit redundancy)
# - Enables Windows native Media Foundation GPU hardware encoding (h264_mf / hevc_mf) with zero extra DLLs
# - Applies -ffunction-sections -fdata-sections + -Wl,--gc-sections (+ -Wl,--icf=safe when supported)
# - Verifies PE import table has ZERO network DLLs (ws2_32/winhttp/wininet/dnsapi/mswsock) and ZERO MSYS2 DLLs.
set -euo pipefail

OUT_PATH="${1:?Usage: build-offline-ffmpeg.sh <output-ffmpeg.exe>}"
mkdir -p "$(dirname "$OUT_PATH")"
OUT_PATH="$(cd "$(dirname "$OUT_PATH")" && pwd)/$(basename "$OUT_PATH")"

case "${MSYSTEM:-}" in
  CLANG64)
    FF_ARCH="x86_64"
    PREFIX="/clang64"
    ;;
  CLANGARM64)
    FF_ARCH="aarch64"
    PREFIX="/clangarm64"
    ;;
  *)
    echo "Unsupported MSYSTEM='${MSYSTEM:-}'. Expected CLANG64 or CLANGARM64." >&2
    exit 1
    ;;
esac

WORK_DIR="$(cygpath -u "${RUNNER_TEMP:-/tmp}")/ffmpeg-offline-build-${FF_ARCH}"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"
cd "$WORK_DIR"

# Sanitize MSYS2 pkg-config files in-place (-lstdc++ -> -lc++ under Clang) so pkgconf keeps true prefix
for pc in "${PREFIX}/lib/pkgconfig/"*.pc; do
  [ -f "$pc" ] || continue
  if grep -q -- '-lstdc++' "$pc"; then
    sed -i -E 's/-lstdc\+\+/-lc++/g' "$pc"
  fi
done
export PKG_CONFIG_PATH="${PREFIX}/lib/pkgconfig"

# On x64 (CLANG64), replace MSYS2's bloated 8+10+12-bit libx265.a with a lean 8+10-bit static build (no 12-bit)
if [[ "${MSYSTEM}" == "CLANG64" ]]; then
  echo "=== Building slim x64 static x265 4.1 (8-bit + 10-bit, trimming 12-bit redundancy) ==="
  git clone --depth 1 --branch 4.1 https://bitbucket.org/multicoreware/x265_git.git "${WORK_DIR}/x265-src"

  # CMake 4.x removed OLD behavior for CMP0025 and CMP0054; switch them to NEW in x265 4.1
  sed -i -E 's/cmake_policy\(SET CMP00(25|54) OLD\)/cmake_policy(SET CMP00\1 NEW)/g' \
    "${WORK_DIR}/x265-src/source/CMakeLists.txt"

  X265_PREFIX="${WORK_DIR}/x265-no12"
  X265_PREFIX_WIN="$(cygpath -m "$X265_PREFIX")"
  X265_SRC_WIN="$(cygpath -m "${WORK_DIR}/x265-src/source")"
  X265_B10_WIN="$(cygpath -m "${WORK_DIR}/x265-build10")"
  X265_B8_WIN="$(cygpath -m "${WORK_DIR}/x265-build8")"
  mkdir -p "${WORK_DIR}/x265-build10" "${WORK_DIR}/x265-build8"

  cmake -G Ninja -S "$X265_SRC_WIN" -B "$X265_B10_WIN" \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER=clang \
    -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_CXX_FLAGS="-Os -ffunction-sections -fdata-sections -Wno-error" \
    -DCMAKE_C_FLAGS="-Os -ffunction-sections -fdata-sections -Wno-error" \
    -DHIGH_BIT_DEPTH=ON \
    -DMAIN12=OFF \
    -DEXPORT_C_API=OFF \
    -DENABLE_SHARED=OFF \
    -DENABLE_CLI=OFF \
    -DENABLE_ASSEMBLY=ON
  ninja -C "$X265_B10_WIN" -j"$(nproc)"
  cp "${WORK_DIR}/x265-build10/libx265.a" "${WORK_DIR}/x265-build8/libx265_main10.a"

  cmake -G Ninja -S "$X265_SRC_WIN" -B "$X265_B8_WIN" \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER=clang \
    -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_CXX_FLAGS="-Os -ffunction-sections -fdata-sections -Wno-error" \
    -DCMAKE_C_FLAGS="-Os -ffunction-sections -fdata-sections -Wno-error" \
    -DCMAKE_INSTALL_PREFIX="$X265_PREFIX_WIN" \
    -DHIGH_BIT_DEPTH=OFF \
    -DEXTRA_LIB="x265_main10.a" \
    -DEXTRA_LINK_FLAGS="-L${X265_B8_WIN}" \
    -DLINKED_10BIT=ON \
    -DLINKED_12BIT=OFF \
    -DENABLE_SHARED=OFF \
    -DENABLE_CLI=OFF \
    -DENABLE_ASSEMBLY=ON
  ninja -C "$X265_B8_WIN" -j"$(nproc)"
  ninja -C "$X265_B8_WIN" install

  # Merge 8-bit and 10-bit archives into a single static libx265.a (use native Windows paths for llvm-ar MRI script)
  mv "${X265_PREFIX}/lib/libx265.a" "${X265_PREFIX}/lib/libx265_main.a"
  llvm-ar -M <<AREOF
CREATE ${X265_PREFIX_WIN}/lib/libx265.a
ADDLIB ${X265_PREFIX_WIN}/lib/libx265_main.a
ADDLIB ${X265_B8_WIN}/libx265_main10.a
SAVE
END
AREOF
  rm -f "${X265_PREFIX}/lib/libx265_main.a"

  # Write a clean, self-contained x265.pc into X265_PREFIX/lib/pkgconfig (preserves true pkgconf prefix)
  mkdir -p "${X265_PREFIX}/lib/pkgconfig"
  cat > "${X265_PREFIX}/lib/pkgconfig/x265.pc" <<PCEOF
prefix=${X265_PREFIX}
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: x265
Description: H.265/HEVC video encoder (slim 8-bit + 10-bit static)
Version: 4.1
Libs: -L\${libdir} -lx265
Libs.private: -lc++ -lunwind -lpthread -lm
Cflags: -I\${includedir}
PCEOF

  echo "Slim x265 (8-bit + 10-bit, no 12-bit) built:"
  ls -lh "${X265_PREFIX}/lib/libx265.a"
  if llvm-nm "${X265_PREFIX}/lib/libx265.a" 2>/dev/null | grep -q "x265_12bit"; then
    echo "ERROR: Unexpected x265_12bit symbols found in slim libx265.a!" >&2
    exit 1
  fi
fi

if [[ "${MSYSTEM}" == "CLANG64" ]]; then
  export PKG_CONFIG_PATH="${X265_PREFIX}/lib/pkgconfig:${PREFIX}/lib/pkgconfig"
  echo "Resolved x265 pkg-config:"
  pkg-config --static --cflags --libs x265
fi
echo "Resolved opus pkg-config:"
pkg-config --static --cflags --libs opus

# Detect whether lld supports --icf=safe cleanly
EXTRA_LDFLAGS="-static -Wl,--gc-sections"
if echo 'int main(void){return 0;}' | clang -x c - -o "${WORK_DIR}/icf_test.exe" -static -Wl,--gc-sections -Wl,--icf=safe >/dev/null 2>&1; then
  EXTRA_LDFLAGS="-static -Wl,--gc-sections -Wl,--icf=safe"
  echo "Enabled linker flag: -Wl,--icf=safe"
fi
rm -f "${WORK_DIR}/icf_test.exe"

echo "=== Cloning FFmpeg n9.1 (shallow) for ${FF_ARCH} ==="
git clone --depth 1 --branch n9.1 https://github.com/FFmpeg/FFmpeg.git "${WORK_DIR}/src"
cd "${WORK_DIR}/src"

echo "=== Configuring zero-network slim static FFmpeg (${FF_ARCH}) ==="
./configure \
  --target-os=mingw32 \
  --arch="${FF_ARCH}" \
  --cc=clang \
  --cxx=clang++ \
  --nm=llvm-nm \
  --ar=llvm-ar \
  --ranlib=llvm-ranlib \
  --strip=llvm-strip \
  --pkg-config=pkg-config \
  --pkg-config-flags="--static" \
  --enable-gpl \
  --enable-version3 \
  --enable-static \
  --disable-shared \
  --extra-cflags="-O2 -ffunction-sections -fdata-sections" \
  --extra-ldflags="${EXTRA_LDFLAGS}" \
  --extra-libs="-lmpg123 -liconv -lc++ -lunwind -lpthread -lm -lbcrypt -ladvapi32 -lshlwapi -lmfplat -lmfuuid -lole32 -lstrmiids" \
  --disable-network \
  --disable-autodetect \
  --disable-devices \
  --disable-doc \
  --disable-debug \
  --disable-ffplay \
  --disable-ffprobe \
  --disable-avdevice \
  --disable-everything \
  --enable-ffmpeg \
  --enable-zlib \
  --enable-mediafoundation \
  --enable-protocol=file,pipe \
  --enable-libx264 \
  --enable-libx265 \
  --enable-libsvtav1 \
  --enable-libmp3lame \
  --enable-libopus \
  --enable-libvorbis \
  --enable-libdav1d \
  --enable-encoder=libx264,libx265,libsvtav1,h264_mf,hevc_mf,libmp3lame,libopus,libvorbis,aac,flac,pcm_s16le,pcm_s24le,pcm_f32le,gif,png,mjpeg,bmp,rawvideo,wrapped_avframe \
  --enable-decoder=libdav1d,h264,hevc,av1,vp8,vp9,mpeg4,mpeg2video,mpeg1video,msmpeg4v1,msmpeg4v2,msmpeg4v3,wmv1,wmv2,wmv3,vc1,flv,h263,mjpeg,png,gif,webp,bmp,tiff,rawvideo,theora,prores,qtrle,aac,aac_latm,mp3,mp3float,mp2,mp1,flac,opus,vorbis,ac3,eac3,dts,alac,ape,wmav1,wmav2,wmapro,wmalossless,amrnb,amrwb,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_u8,pcm_f32le,pcm_alaw,pcm_mulaw,adpcm_ms,adpcm_ima_wav,adpcm_swf \
  --enable-muxer=mp4,matroska,mov,webm,avi,mp3,flac,adts,ipod,wav,ogg,opus,gif,avif,image2,image2pipe,null \
  --enable-demuxer=mov,matroska,avi,flv,live_flv,mpegts,mpegps,mp3,flac,aac,wav,ogg,gif,avif,image2,image2pipe,asf,rm,ape,aiff,amr,caf,m4v,h264,hevc,ivf,webp_pipe,png_pipe,jpeg_pipe \
  --enable-parser=h264,hevc,av1,vp8,vp9,mpeg4video,mpegvideo,aac,aac_latm,mpegaudio,flac,opus,vorbis,ac3,mjpeg,png,gif,webp \
  --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc,av1_metadata,extract_extradata,null \
  --enable-filter=scale,fps,split,palettegen,paletteuse,colorkey,format,aformat,aresample,null,anull,copy,acopy,trim,atrim,setpts,asetpts,transpose,vflip,hflip,crop,pad,yadif,anullsrc,color \
  || { echo "=== ffbuild/config.log (tail 80) ===" >&2; tail -n 80 ffbuild/config.log >&2 || true; exit 1; }

echo "=== Compiling FFmpeg with $(nproc) threads ==="
make -j"$(nproc)" ffmpeg.exe
llvm-strip --strip-all ffmpeg.exe

echo "=== Verifying Zero-Network Protocols, Encoders & Static PE Imports ==="
./ffmpeg.exe -version | head -n 4

PROTOS="$(./ffmpeg.exe -hide_banner -protocols)"
echo "$PROTOS"
if echo "$PROTOS" | grep -qiE '\b(http|https|tcp|udp|tls|rtmp|rtsp|hls|ftp)\b'; then
  echo "ERROR: Forbidden network protocol detected in ffmpeg.exe!" >&2
  exit 1
fi
echo "$PROTOS" | grep -qw "file" || { echo "ERROR: Missing file protocol!" >&2; exit 1; }
echo "$PROTOS" | grep -qw "pipe" || { echo "ERROR: Missing pipe protocol!" >&2; exit 1; }

ENCODERS="$(./ffmpeg.exe -hide_banner -encoders)"
for enc in libx264 libx265 libsvtav1 h264_mf hevc_mf libmp3lame libopus libvorbis aac flac gif png; do
  echo "$ENCODERS" | grep -qw "$enc" || { echo "ERROR: Missing required encoder: $enc" >&2; exit 1; }
done
echo "All required local + MediaFoundation GPU encoders verified!"

IMPORTS="$(llvm-objdump -p ffmpeg.exe | grep -i "DLL Name:" || true)"
echo "PE Imported DLLs:"
echo "$IMPORTS"
if echo "$IMPORTS" | grep -qiE '(ws2_32|winhttp|wininet|dnsapi|mswsock|secur32|crypt32|libx264|libx265|libsvt|libmp3lame|libopus|libvorbis|libdav1d|libmpg123|libiconv|libc\+\+|libwinpthread|libunwind)\.dll'; then
  echo "ERROR: Forbidden network or non-static DLL import detected in ffmpeg.exe!" >&2
  exit 1
fi

cp -f ffmpeg.exe "$OUT_PATH"
ls -lh "$OUT_PATH"

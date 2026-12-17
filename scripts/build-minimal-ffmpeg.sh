#!/usr/bin/env bash
# Custom minimal static FFmpeg builder for AngiTQToolbox Windows Desktop (x64 & ARM64)
# Produces a single self-contained, zero-external-DLL static ffmpeg.exe (~10-16 MB raw, ~5-8 MB compressed)
# containing ONLY the exact codecs, containers, parsers, and filters used by:
#   - EzConvertEngine (MP4/MKV/MOV/WebM/AVI, H.264/H.265/VP9/MP3/FLAC/AAC/M4A/WAV/OGG/Opus, GIF palette, Trim, Probe)
#   - VideoThumbnailEngine (fast keyframe seek + scale + mjpeg image2pipe for all mainstream video formats incl. AV1/HEVC/H264/VP9/WMV/RMVB/FLV/TS)
#   - BiliMergeEngine (lossless M4S -> MP4 +faststart stream copy)
#   - CoreEnginesTest (lavfi testsrc + mpeg4)
set -euo pipefail

ARCH="${1:-x64}"
OUT_EXE="${2:-$(pwd)/ffmpeg-${ARCH}.exe}"
WORK_DIR="${WORK_DIR:-/tmp/angitq-ffmpeg-work-${ARCH}}"
LLVM_MINGW_VERSION="20261215"
LLVM_MINGW_DIR="${LLVM_MINGW_DIR:-/tmp/llvm-mingw-${LLVM_MINGW_VERSION}}"
NPROC="${NPROC:-$(nproc)}"

case "$ARCH" in
  x64)
    HOST="x86_64-w64-mingw32"
    FF_ARCH="x86_64"
    VPX_TARGET="x86_64-win64-gcc"
    CMAKE_PROC="AMD64"
    MESON_CPU_FAMILY="x86_64"
    MESON_CPU="x86_64"
    EXPECTED_PE_MACHINE="8664"
    ;;
  arm64)
    HOST="aarch64-w64-mingw32"
    FF_ARCH="aarch64"
    VPX_TARGET="arm64-win64-gcc"
    CMAKE_PROC="aarch64"
    MESON_CPU_FAMILY="aarch64"
    MESON_CPU="aarch64"
    EXPECTED_PE_MACHINE="aa64"
    ;;
  *)
    echo "Unsupported arch: $ARCH (expected x64 or arm64)" >&2
    exit 1
    ;;
esac

echo "=== Building minimal static ffmpeg.exe for Windows ${ARCH} (${HOST}) ==="
echo "WORK_DIR=${WORK_DIR}  OUT_EXE=${OUT_EXE}  NPROC=${NPROC}"

if [ ! -x "${LLVM_MINGW_DIR}/bin/${HOST}-clang" ]; then
  echo ">>> Downloading llvm-mingw ${LLVM_MINGW_VERSION} (ucrt)..."
  mkdir -p "${LLVM_MINGW_DIR}"
  LLVM_URL="https://github.com/mstorsjo/llvm-mingw/releases/download/${LLVM_MINGW_VERSION}/llvm-mingw-${LLVM_MINGW_VERSION}-ucrt-ubuntu-22.04-x86_64.tar.xz"
  curl -sSL --retry 3 --retry-delay 3 --fail "${LLVM_URL}" | tar -xJ --strip-components=1 -C "${LLVM_MINGW_DIR}"
fi

export PATH="${LLVM_MINGW_DIR}/bin:${PATH}"
PREFIX="${WORK_DIR}/prefix"
SRC_DIR="${WORK_DIR}/src"
mkdir -p "${PREFIX}/lib/pkgconfig" "${PREFIX}/include" "${SRC_DIR}"

export PKG_CONFIG_LIBDIR="${PREFIX}/lib/pkgconfig"
export PKG_CONFIG_PATH="${PREFIX}/lib/pkgconfig"
COMMON_OPT_FLAGS="-Os -ffunction-sections -fdata-sections"

CMAKE_TOOLCHAIN="${WORK_DIR}/toolchain.cmake"
cat <<CMAKE_EOF > "${CMAKE_TOOLCHAIN}"
set(CMAKE_SYSTEM_NAME Windows)
set(CMAKE_SYSTEM_PROCESSOR ${CMAKE_PROC})
set(CMAKE_C_COMPILER ${LLVM_MINGW_DIR}/bin/${HOST}-clang)
set(CMAKE_CXX_COMPILER ${LLVM_MINGW_DIR}/bin/${HOST}-clang++)
set(CMAKE_RC_COMPILER ${LLVM_MINGW_DIR}/bin/${HOST}-windres)
set(CMAKE_AR ${LLVM_MINGW_DIR}/bin/${HOST}-ar)
set(CMAKE_RANLIB ${LLVM_MINGW_DIR}/bin/${HOST}-ranlib)
set(CMAKE_FIND_ROOT_PATH ${PREFIX} ${LLVM_MINGW_DIR}/${HOST})
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_C_FLAGS_INIT "${COMMON_OPT_FLAGS}")
set(CMAKE_CXX_FLAGS_INIT "${COMMON_OPT_FLAGS}")
set(CMAKE_POLICY_VERSION_MINIMUM 3.5)
CMAKE_EOF

MESON_CROSS="${WORK_DIR}/meson-cross.ini"
cat <<MESON_EOF > "${MESON_CROSS}"
[binaries]
c = '${LLVM_MINGW_DIR}/bin/${HOST}-clang'
cpp = '${LLVM_MINGW_DIR}/bin/${HOST}-clang++'
ar = '${LLVM_MINGW_DIR}/bin/${HOST}-ar'
strip = '${LLVM_MINGW_DIR}/bin/${HOST}-strip'
windres = '${LLVM_MINGW_DIR}/bin/${HOST}-windres'
pkgconfig = 'pkg-config'

[built-in options]
c_args = ['-Os', '-ffunction-sections', '-fdata-sections']

[host_machine]
system = 'windows'
cpu_family = '${MESON_CPU_FAMILY}'
cpu = '${MESON_CPU}'
endian = 'little'
MESON_EOF

fetch_tar() {
  local url="$1"
  local dest="$2"
  rm -rf "$dest"
  mkdir -p "$dest"
  case "$url" in
    *.tar.xz)  curl -sSL --retry 3 --retry-delay 3 --fail "$url" | tar -xJ --strip-components=1 -C "$dest" ;;
    *.tar.bz2) curl -sSL --retry 3 --retry-delay 3 --fail "$url" | tar -xj --strip-components=1 -C "$dest" ;;
    *.tar.gz|*.tgz) curl -sSL --retry 3 --retry-delay 3 --fail "$url" | tar -xz --strip-components=1 -C "$dest" ;;
    *) echo "Unknown archive format: $url" >&2; exit 1 ;;
  esac
}

# 1. zlib 1.3.1
if [ ! -f "${PREFIX}/lib/libz.a" ]; then
  echo ">>> [1/9] Building zlib 1.3.1..."
  fetch_tar "https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.xz" "${SRC_DIR}/zlib"
  (
    cd "${SRC_DIR}/zlib"
    make -f win32/Makefile.gcc \
      PREFIX="${HOST}-" CC="${HOST}-clang" AR="${HOST}-ar" RC="${HOST}-windres" \
      CFLAGS="${COMMON_OPT_FLAGS} -Wall" libz.a -j"${NPROC}"
    cp -f libz.a "${PREFIX}/lib/libz.a"
    cp -f zlib.h zconf.h "${PREFIX}/include/"
    cat <<PC_EOF > "${PREFIX}/lib/pkgconfig/zlib.pc"
prefix=${PREFIX}
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include
Name: zlib
Description: zlib compression library
Version: 1.3.1
Libs: -L\${libdir} -lz
Cflags: -I\${includedir}
PC_EOF
  )
fi

# 2. libogg 1.3.5
if [ ! -f "${PREFIX}/lib/libogg.a" ]; then
  echo ">>> [2/9] Building libogg 1.3.5..."
  fetch_tar "https://downloads.xiph.org/releases/ogg/libogg-1.3.5.tar.xz" "${SRC_DIR}/libogg"
  cmake -S "${SRC_DIR}/libogg" -B "${SRC_DIR}/libogg/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="${CMAKE_TOOLCHAIN}" \
    -DCMAKE_INSTALL_PREFIX="${PREFIX}" \
    -DCMAKE_BUILD_TYPE=MinSizeRel \
    -DBUILD_SHARED_LIBS=OFF -DINSTALL_DOCS=OFF -DINSTALL_PKG_CONFIG_MODULE=ON
  cmake --build "${SRC_DIR}/libogg/build" -j"${NPROC}"
  cmake --install "${SRC_DIR}/libogg/build"
fi

# 3. libvorbis 1.3.7
if [ ! -f "${PREFIX}/lib/libvorbisenc.a" ]; then
  echo ">>> [3/9] Building libvorbis 1.3.7..."
  fetch_tar "https://downloads.xiph.org/releases/vorbis/libvorbis-1.3.7.tar.xz" "${SRC_DIR}/libvorbis"
  cmake -S "${SRC_DIR}/libvorbis" -B "${SRC_DIR}/libvorbis/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="${CMAKE_TOOLCHAIN}" \
    -DCMAKE_INSTALL_PREFIX="${PREFIX}" \
    -DCMAKE_BUILD_TYPE=MinSizeRel \
    -DBUILD_SHARED_LIBS=OFF \
    -DOGG_INCLUDE_DIR="${PREFIX}/include" \
    -DOGG_LIBRARY="${PREFIX}/lib/libogg.a"
  cmake --build "${SRC_DIR}/libvorbis/build" -j"${NPROC}"
  cmake --install "${SRC_DIR}/libvorbis/build"
fi

# 4. opus 1.5.2
if [ ! -f "${PREFIX}/lib/libopus.a" ]; then
  echo ">>> [4/9] Building opus 1.5.2..."
  fetch_tar "https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz" "${SRC_DIR}/opus"
  OPUS_EXTRA_CMAKE=()
  if [ "$ARCH" = "arm64" ]; then
    OPUS_EXTRA_CMAKE+=(-DOPUS_DISABLE_INTRINSICS=ON)
  fi
  cmake -S "${SRC_DIR}/opus" -B "${SRC_DIR}/opus/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="${CMAKE_TOOLCHAIN}" \
    -DCMAKE_INSTALL_PREFIX="${PREFIX}" \
    -DCMAKE_BUILD_TYPE=MinSizeRel \
    -DBUILD_SHARED_LIBS=OFF -DOPUS_BUILD_SHARED_LIBRARY=OFF \
    -DOPUS_BUILD_PROGRAMS=OFF -DOPUS_BUILD_TESTING=OFF -DOPUS_INSTALL_PKG_CONFIG_MODULE=ON \
    "${OPUS_EXTRA_CMAKE[@]}"
  cmake --build "${SRC_DIR}/opus/build" -j"${NPROC}"
  cmake --install "${SRC_DIR}/opus/build"
fi

# 5. lame 3.100
if [ ! -f "${PREFIX}/lib/libmp3lame.a" ]; then
  echo ">>> [5/9] Building lame 3.100..."
  fetch_tar "https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz" "${SRC_DIR}/lame"
  (
    cd "${SRC_DIR}/lame"
    if [ -f /usr/share/misc/config.sub ]; then
      cp -f /usr/share/misc/config.sub config.sub
      cp -f /usr/share/misc/config.guess config.guess
    fi
    CC="${HOST}-clang" AR="${HOST}-ar" RANLIB="${HOST}-ranlib" \
    CFLAGS="${COMMON_OPT_FLAGS} -Wno-implicit-function-declaration" \
    ac_cv_header_xmmintrin_h=no \
    ./configure \
      --host="${HOST}" --prefix="${PREFIX}" \
      --enable-static --disable-shared \
      --disable-frontend --disable-decoder --disable-cpml --disable-gtktest --enable-nasm=no
    make -j"${NPROC}"
    make install
  )
fi

# 6. dav1d 1.5.1 (8-bit + 10/12-bit AV1 software decoder)
if [ ! -f "${PREFIX}/lib/libdav1d.a" ]; then
  echo ">>> [6/9] Building dav1d 1.5.1..."
  fetch_tar "https://code.videolan.org/videolan/dav1d/-/archive/1.5.1/dav1d-1.5.1.tar.bz2" "${SRC_DIR}/dav1d"
  meson setup "${SRC_DIR}/dav1d/build" "${SRC_DIR}/dav1d" \
    --cross-file "${MESON_CROSS}" \
    --prefix="${PREFIX}" --libdir=lib --default-library=static --buildtype=minsize \
    -Denable_tools=false -Denable_tests=false -Denable_examples=false -Denable_docs=false \
    -Dbitdepths="['8','16']"
  ninja -C "${SRC_DIR}/dav1d/build" -j"${NPROC}"
  ninja -C "${SRC_DIR}/dav1d/build" install
fi

# 7. x264 (8-bit static H.264 encoder with full SIMD asm)
if [ ! -f "${PREFIX}/lib/libx264.a" ]; then
  echo ">>> [7/9] Building x264..."
  fetch_tar "https://code.videolan.org/videolan/x264/-/archive/master/x264-master.tar.bz2" "${SRC_DIR}/x264"
  (
    cd "${SRC_DIR}/x264"
    X264_AS="nasm"
    if [ "$ARCH" = "arm64" ]; then
      X264_AS="${HOST}-clang"
    fi
    CC="${HOST}-clang" AS="${X264_AS}" AR="${HOST}-ar" RANLIB="${HOST}-ranlib" STRIP="${HOST}-strip" \
    ./configure \
      --host="${HOST}" --cross-prefix="${HOST}-" --prefix="${PREFIX}" \
      --enable-static --disable-shared --disable-cli --disable-opencl \
      --disable-lavf --disable-ffms --disable-gpac --disable-lsmash \
      --bit-depth=8 --enable-pic --enable-strip --extra-cflags="${COMMON_OPT_FLAGS}"
    make -j"${NPROC}"
    make install
  )
fi

# 8. x265 4.1 (8-bit static H.265/HEVC encoder)
if [ ! -f "${PREFIX}/lib/libx265.a" ]; then
  echo ">>> [8/9] Building x265 4.1 (8-bit static)..."
  rm -rf "${SRC_DIR}/x265"
  git clone --depth 1 --branch 4.1 https://bitbucket.org/multicoreware/x265_git.git "${SRC_DIR}/x265"
  X265_EXTRA_CMAKE=()
  if [ "$ARCH" = "arm64" ]; then
    X265_EXTRA_CMAKE+=(
      -DCROSS_COMPILE_ARM64=ON
      -DENABLE_ASSEMBLY=OFF
      -DENABLE_SVE=OFF
      -DENABLE_SVE2=OFF
      -DENABLE_NEON_DOTPROD=OFF
      -DENABLE_NEON_I8MM=OFF
    )
  else
    X265_EXTRA_CMAKE+=(-DENABLE_ASSEMBLY=ON)
  fi
  cmake -S "${SRC_DIR}/x265/source" -B "${SRC_DIR}/x265/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="${CMAKE_TOOLCHAIN}" \
    -DCMAKE_INSTALL_PREFIX="${PREFIX}" \
    -DCMAKE_BUILD_TYPE=MinSizeRel \
    -DENABLE_SHARED=OFF -DENABLE_CLI=OFF -DHIGH_BIT_DEPTH=OFF \
    -DENABLE_TESTS=OFF -DENABLE_HDR10_PLUS=OFF -DSTATIC_LINK_CRT=OFF \
    "${X265_EXTRA_CMAKE[@]}"
  cmake --build "${SRC_DIR}/x265/build" -j"${NPROC}"
  cmake --install "${SRC_DIR}/x265/build"
  if [ -f "${PREFIX}/lib/pkgconfig/x265.pc" ]; then
    sed -i 's/-lstdc++/-lc++ -lunwind/g; s/-lgcc_s//g; s/-lgcc//g' "${PREFIX}/lib/pkgconfig/x265.pc"
    if ! grep -q -- "-lc++" "${PREFIX}/lib/pkgconfig/x265.pc"; then
      sed -i '/^Libs.private:/ s/$/ -lc++ -lunwind -lpthread/' "${PREFIX}/lib/pkgconfig/x265.pc"
    fi
  fi
fi

# 9. libvpx 1.15.0 (VP9 8-bit static encoder/decoder for WebM)
if [ ! -f "${PREFIX}/lib/libvpx.a" ]; then
  echo ">>> [9/9] Building libvpx 1.15.0 (VP9)..."
  fetch_tar "https://github.com/webmproject/libvpx/archive/refs/tags/v1.15.0.tar.gz" "${SRC_DIR}/libvpx"
  (
    cd "${SRC_DIR}/libvpx"
    VPX_AS="nasm"
    if [ "$ARCH" = "arm64" ]; then
      VPX_AS="${HOST}-as"
    fi
    CROSS="${HOST}-" CC="${HOST}-clang" CXX="${HOST}-clang++" AS="${VPX_AS}" \
    AR="${HOST}-ar" LD="${HOST}-clang++" STRIP="${HOST}-strip" \
    CFLAGS="${COMMON_OPT_FLAGS}" CXXFLAGS="${COMMON_OPT_FLAGS}" \
    ./configure \
      --target="${VPX_TARGET}" --prefix="${PREFIX}" \
      --enable-static --disable-shared \
      --disable-examples --disable-tools --disable-docs --disable-unit-tests \
      --disable-install-bins --disable-install-srcs \
      --disable-vp8 --enable-vp9 --size-limit=8192x4320 --enable-pic
    make -j"${NPROC}"
    make install
  )
fi

# 10. FFmpeg 7.1.1 — surgical minimal static build
echo ">>> Building custom minimal static FFmpeg 7.1.1 for Windows ${ARCH}..."
fetch_tar "https://github.com/FFmpeg/FFmpeg/archive/refs/tags/n7.1.1.tar.gz" "${SRC_DIR}/ffmpeg"
(
  cd "${SRC_DIR}/ffmpeg"

  DEMUXERS="mov,matroska,avi,flv,live_flv,mpegts,mpegps,asf,rm,ogg,gif,mp3,flac,wav,aac,ac3,eac3,dts,ape,aiff,amr,mxf,nut,ivf,h264,hevc,image2,image2pipe,rawvideo"
  MUXERS="mp4,matroska,mov,webm,avi,gif,mp3,flac,wav,ipod,adts,ogg,opus,image2,image2pipe,null,mpegts,flv"
  PARSERS="h264,hevc,vp8,vp9,av1,mpeg4video,mpegvideo,mjpeg,aac,aac_latm,mpegaudio,flac,opus,vorbis,ac3,dca,gif,png,webp"
  BSFS="aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe,av1_frame_merge,av1_frame_split,extract_extradata,null"
  DECODERS="wrapped_avframe,h264,hevc,vp8,vp9,libdav1d,mpeg4,mpeg2video,mpeg1video,msmpeg4v1,msmpeg4v2,msmpeg4v3,wmv1,wmv2,wmv3,vc1,flv,h263,h263i,h263p,mjpeg,png,gif,bmp,webp,rawvideo,theora,rv30,rv40,prores,dvvideo,svq3,cinepak,ffv1,huffyuv,utvideo,qtrle,aac,aac_latm,mp3,mp3float,mp2,mp2float,mp1,flac,opus,vorbis,ac3,eac3,dca,alac,ape,wmav1,wmav2,wmapro,amrnb,amrwb,cook,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_f32le,pcm_u8,pcm_alaw,pcm_mulaw,adpcm_ms,adpcm_ima_wav,adpcm_swf,nellymoser"
  ENCODERS="wrapped_avframe,rawvideo,libx264,libx265,libvpx_vp9,mpeg4,mjpeg,gif,png,aac,libmp3lame,flac,pcm_s16le,libvorbis,libopus"
  FILTERS="nullsrc,nullsink,anullsink,scale,fps,split,palettegen,paletteuse,format,aformat,aresample,anull,null,copy,acopy,trim,atrim,setpts,asetpts,buffersrc,buffersink,abuffersrc,abuffersink,testsrc,color,anullsrc,transpose,vflip,hflip,crop,pad"

  ./configure \
    --arch="${FF_ARCH}" \
    --target-os=mingw32 \
    --cross-prefix="${HOST}-" \
    --cc="${HOST}-clang" \
    --cxx="${HOST}-clang++" \
    --ar="${HOST}-ar" \
    --ranlib="${HOST}-ranlib" \
    --strip="${HOST}-strip" \
    --nm="${HOST}-nm" \
    --windres="${HOST}-windres" \
    --pkg-config=pkg-config \
    --pkg-config-flags="--static" \
    --extra-cflags="${COMMON_OPT_FLAGS} -I${PREFIX}/include" \
    --extra-ldflags="-static -L${PREFIX}/lib -Wl,--gc-sections" \
    --extra-libs="-lc++ -lunwind -lpthread -lm" \
    --extra-version="AngiTQ-Slim" \
    --enable-gpl \
    --enable-version3 \
    --enable-small \
    --enable-static \
    --disable-shared \
    --disable-doc \
    --disable-debug \
    --disable-ffplay \
    --disable-ffprobe \
    --disable-network \
    --disable-autodetect \
    --disable-everything \
    --enable-ffmpeg \
    --enable-w32threads \
    --disable-pthreads \
    --enable-zlib \
    --enable-libdav1d \
    --enable-libx264 \
    --enable-libx265 \
    --enable-libvpx \
    --enable-libmp3lame \
    --enable-libvorbis \
    --enable-libopus \
    --enable-protocol=file,pipe \
    --enable-indev=lavfi \
    --enable-demuxer="${DEMUXERS}" \
    --enable-muxer="${MUXERS}" \
    --enable-parser="${PARSERS}" \
    --enable-bsf="${BSFS}" \
    --enable-decoder="${DECODERS}" \
    --enable-encoder="${ENCODERS}" \
    --enable-filter="${FILTERS}"

  make -j"${NPROC}"
  "${HOST}-strip" --strip-all ffmpeg.exe
  mkdir -p "$(dirname "${OUT_EXE}")"
  cp -f ffmpeg.exe "${OUT_EXE}"
)

echo ">>> Verifying ${OUT_EXE}..."
ls -lh "${OUT_EXE}"
PE_HEX="$(python3 -c '
import struct, sys
data = open(sys.argv[1], "rb").read()
pe_off = struct.unpack_from("<I", data, 0x3C)[0]
machine = struct.unpack_from("<H", data, pe_off + 4)[0]
print(f"{machine:04x}")
' "${OUT_EXE}")"
echo "PE Machine = 0x${PE_HEX} (expected 0x${EXPECTED_PE_MACHINE})"
if [ "${PE_HEX}" != "${EXPECTED_PE_MACHINE}" ]; then
  echo "ERROR: Wrong PE machine architecture!" >&2
  exit 1
fi

echo "Imported DLLs:"
DLLS="$(llvm-objdump -p "${OUT_EXE}" | grep 'DLL Name:' | awk '{print $3}' | sort -u)"
echo "${DLLS}"
while IFS= read -r dll; do
  [ -z "$dll" ] && continue
  lower="$(echo "$dll" | tr '[:upper:]' '[:lower:]')"
  case "$lower" in
    kernel32.dll|user32.dll|advapi32.dll|shell32.dll|ole32.dll|bcrypt.dll|ws2_32.dll|msvcrt.dll|ucrtbase.dll|api-ms-win-*.dll|ntdll.dll|gdi32.dll|shlwapi.dll|psapi.dll|winmm.dll)
      ;;
    *)
      echo "ERROR: Unexpected non-system DLL dependency: ${dll}" >&2
      exit 1
      ;;
  esac
done <<< "${DLLS}"

RAW_BYTES="$(stat -c%s "${OUT_EXE}")"
GZ_BYTES="$(gzip -c -9 "${OUT_EXE}" | wc -c)"
echo "SUCCESS: ${OUT_EXE} — raw=$((RAW_BYTES / 1024 / 1024)) MB (${RAW_BYTES} B), compressed~=$((GZ_BYTES / 1024 / 1024)) MB (${GZ_BYTES} B)"

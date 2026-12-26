#!/usr/bin/env bash
# Builds a 100% static, ZERO-NETWORK, slim ffmpeg.exe inside MSYS2 CLANG64 (x64) or CLANGARM64 (ARM64).
# - Compiles out ALL network/socket/TLS/HTTP/RTSP/RTMP/HLS/FTP protocols (--disable-network)
# - On x64 (CLANG64), builds slim static x265 4.1 (8-bit + 10-bit only, trimming 12-bit redundancy)
# - Enables Windows native Media Foundation GPU hardware encoding (h264_mf / hevc_mf) with zero extra DLLs
# - Applies -ffunction-sections -fdata-sections + -Wl,--gc-sections -Wl,--icf=safe for maximum lossless size reduction
# - Verifies PE import table has ZERO network DLLs (ws2_32/winhttp/wininet/dnsapi/mswsock) and ZERO MSYS2 DLLs.
set -euo pipefail

OUT_PATH="${1:?Usage: build-offline-ffmpeg.sh <output-ffmpeg.exe>}"
mkdir -p "$(dirname "$OUT_PATH")"
OUT_PATH="$(cd "$(dirname "$OUT_PATH")" && pwd)/$(basename "$OUT_PATH")"

WORK_DIR="/tmp/ffmpeg-offline-build"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"
cd "$WORK_DIR"

# On x64 (CLANG64), replace MSYS2's bloated 8+10+12-bit libx265.a with a lean 8+10-bit static build (no 12-bit)
if [[ "${MSYSTEM:-}" == "CLANG64" ]]; then
  echo "=== Building slim x64 static x265 4.1 (8-bit + 10-bit, trimming 12-bit redundancy) ==="
  git clone --depth 1 --branch 4.1 https://bitbucket.org/multicoreware/x265_git.git x265-src
  X265_PREFIX="$WORK_DIR/x265-no12"
  mkdir -p "$WORK_DIR/x265-build10" "$WORK_DIR/x265-build8"

  cmake -G Ninja -S "$WORK_DIR/x265-src/source" -B "$WORK_DIR/x265-build10" \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER=clang \
    -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_CXX_FLAGS="-Os -ffunction-sections -fdata-sections" \
    -DCMAKE_C_FLAGS="-Os -ffunction-sections -fdata-sections" \
    -DHIGH_BIT_DEPTH=ON \
    -DMAIN12=OFF \
    -DEXPORT_C_API=OFF \
    -DENABLE_SHARED=OFF \
    -DENABLE_CLI=OFF \
    -DENABLE_ASSEMBLY=ON
  ninja -C "$WORK_DIR/x265-build10" -j"$(nproc)"
  cp "$WORK_DIR/x265-build10/libx265.a" "$WORK_DIR/x265-build8/libx265_main10.a"

  cmake -G Ninja -S "$WORK_DIR/x265-src/source" -B "$WORK_DIR/x265-build8" \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_COMPILER=clang \
    -DCMAKE_CXX_COMPILER=clang++ \
    -DCMAKE_CXX_FLAGS="-Os -ffunction-sections -fdata-sections" \
    -DCMAKE_C_FLAGS="-Os -ffunction-sections -fdata-sections" \
    -DCMAKE_INSTALL_PREFIX="$X265_PREFIX" \
    -DHIGH_BIT_DEPTH=OFF \
    -DEXTRA_LIB="x265_main10.a" \
    -DEXTRA_LINK_FLAGS="-L$WORK_DIR/x265-build8" \
    -DLINKED_10BIT=ON \
    -DLINKED_12BIT=OFF \
    -DENABLE_SHARED=OFF \
    -DENABLE_CLI=OFF \
    -DENABLE_ASSEMBLY=ON
  ninja -C "$WORK_DIR/x265-build8" -j"$(nproc)"
  ninja -C "$WORK_DIR/x265-build8" install

  mv "$X265_PREFIX/lib/libx265.a" "$X265_PREFIX/lib/libx265_main.a"
  llvm-ar -M <<EOF
CREATE $X265_PREFIX/lib/libx265.a
ADDLIB $X265_PREFIX/lib/libx265_main.a
ADDLIB $WORK_DIR/x265-build8/libx265_main10.a
SAVE
END
EOF
  rm -f "$X265_PREFIX/lib/libx265_main.a"
  export PKG_CONFIG_PATH="$X265_PREFIX/lib/pkgconfig:${PKG_CONFIG_PATH:-}"
  echo "Slim x265 (no 12-bit) built:"
  ls -lh "$X265_PREFIX/lib/libx265.a"
  pkg-config --static --libs x265
fi

echo "=== Cloning FFmpeg n7.1.1 (shallow) ==="
git clone --depth 1 --branch n7.1.1 https://github.com/FFmpeg/FFmpeg.git src
cd src

export PKG_CONFIG="pkg-config --static"

echo "=== Configuring Slim Zero-Network Static FFmpeg ($MSYSTEM) ==="
./configure \
  --cc=clang \
  --cxx=clang++ \
  --ld=clang \
  --ar=llvm-ar \
  --ranlib=llvm-ranlib \
  --strip=llvm-strip \
  --pkg-config-flags="--static" \
  --extra-cflags="-O2 -ffunction-sections -fdata-sections" \
  --extra-ldflags="-static -Wl,--gc-sections -Wl,--icf=safe" \
  --extra-libs="-lmpg123 -liconv -lc++ -lunwind -lpthread -lm -lbcrypt -ladvapi32 -lshlwapi" \
  --enable-gpl \
  --enable-version3 \
  --enable-static \
  --disable-shared \
  --disable-debug \
  --disable-doc \
  --disable-ffplay \
  --disable-ffprobe \
  --disable-autodetect \
  --disable-network \
  --disable-devices \
  --disable-avdevice \
  --disable-postproc \
  --disable-everything \
  --enable-zlib \
  --enable-mediafoundation \
  --enable-libx264 \
  --enable-libx265 \
  --enable-libsvtav1 \
  --enable-libmp3lame \
  --enable-libopus \
  --enable-libvorbis \
  --enable-libdav1d \
  --enable-protocol=file,pipe \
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

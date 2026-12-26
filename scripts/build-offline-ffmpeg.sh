#!/usr/bin/env bash
set -euo pipefail

# Build an ultra-slim, 100% static, zero-network (--disable-network) Windows FFmpeg binary
# for AngiTQToolbox (supports both MSYS2 CLANG64/x86_64 and CLANGARM64/aarch64).
# Usage: bash scripts/build-offline-ffmpeg.sh <output_ffmpeg_exe_path>

OUT_PATH="${1:?Output path for ffmpeg.exe is required}"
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

WORK_DIR="${RUNNER_TEMP:-/tmp}/ffmpeg-offline-build-${FF_ARCH}"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"

# Sanitize pkg-config files into a temp overlay if any .pc file references -lstdc++ under Clang
PC_OVERLAY="${WORK_DIR}/pkgconfig"
mkdir -p "$PC_OVERLAY"
for pc in "${PREFIX}/lib/pkgconfig/"*.pc; do
  [ -f "$pc" ] || continue
  base="$(basename "$pc")"
  sed -E 's/-lstdc\+\+/-lc++/g' "$pc" > "${PC_OVERLAY}/${base}"
done
export PKG_CONFIG_PATH="${PC_OVERLAY}:${PREFIX}/lib/pkgconfig"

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
  --extra-ldflags="-static -Wl,--gc-sections" \
  --extra-libs="-lmpg123 -liconv -lc++ -lunwind -lpthread -lm -lbcrypt -ladvapi32 -lshlwapi" \
  --disable-network \
  --disable-autodetect \
  --disable-devices \
  --disable-doc \
  --disable-debug \
  --disable-ffplay \
  --disable-ffprobe \
  --disable-everything \
  --enable-ffmpeg \
  --enable-zlib \
  --enable-protocol=file,pipe \
  --enable-libx264 \
  --enable-libx265 \
  --enable-libsvtav1 \
  --enable-libmp3lame \
  --enable-libopus \
  --enable-libvorbis \
  --enable-libdav1d \
  --enable-encoder=libx264,libx265,libsvtav1,libmp3lame,libopus,libvorbis,aac,flac,pcm_s16le,pcm_s24le,pcm_f32le,gif,png,mjpeg,bmp,rawvideo,wrapped_avframe \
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
for enc in libx264 libx265 libsvtav1 libmp3lame libopus libvorbis aac flac gif png; do
  echo "$ENCODERS" | grep -qw "$enc" || { echo "ERROR: Missing required encoder: $enc" >&2; exit 1; }
done
echo "All required local encoders verified!"

IMPORTS="$(llvm-objdump -p ffmpeg.exe | grep -i "DLL Name:" || true)"
echo "PE Imported DLLs:"
echo "$IMPORTS"
if echo "$IMPORTS" | grep -qiE '(ws2_32|winhttp|wininet|dnsapi|mswsock|secur32|crypt32|libx264|libx265|libsvt|libmp3lame|libopus|libvorbis|libdav1d|libmpg123|libiconv|libc\+\+|libwinpthread|libunwind)\.dll'; then
  echo "ERROR: Forbidden network or non-static DLL import detected in ffmpeg.exe!" >&2
  exit 1
fi

cp -f ffmpeg.exe "$OUT_PATH"
ls -lh "$OUT_PATH"

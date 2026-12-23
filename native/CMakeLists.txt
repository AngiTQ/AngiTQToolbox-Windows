cmake_minimum_required(VERSION 3.22)
project(unrar-jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
endif()

option(BUILD_JNI_BRIDGE "Build legacy JVM JNI bridge (unrar-jni.dll)" ON)
if(BUILD_JNI_BRIDGE)
    find_package(JNI QUIET)
endif()

if(WIN32)
    add_definitions(
        -DRARDLL
        -DRAR_SMP
        -DUNICODE
        -D_UNICODE
        -DNOMINMAX
        -D_CRT_SECURE_NO_WARNINGS
    )
    if(MSVC)
        add_compile_options(
            $<$<COMPILE_LANGUAGE:C,CXX>:/O2>
            $<$<COMPILE_LANGUAGE:C,CXX>:/Oi>
            $<$<COMPILE_LANGUAGE:C,CXX>:/Ot>
            $<$<COMPILE_LANGUAGE:C,CXX>:/Gw>
            $<$<AND:$<COMPILE_LANGUAGE:C,CXX>,$<CONFIG:Release>>:/GL>
            $<$<COMPILE_LANGUAGE:CXX>:/EHsc>
            $<$<COMPILE_LANGUAGE:C,CXX>:/utf-8>
            $<$<COMPILE_LANGUAGE:C,CXX>:/bigobj>
            $<$<COMPILE_LANGUAGE:C,CXX>:/wd4244>
            $<$<COMPILE_LANGUAGE:C,CXX>:/wd4267>
            $<$<COMPILE_LANGUAGE:C,CXX>:/wd4996>
            $<$<COMPILE_LANGUAGE:C,CXX>:/wd4018>
            $<$<COMPILE_LANGUAGE:C,CXX>:/wd4101>
        )
    endif()
else()
    add_compile_options(
        -O2
        -Wno-logical-op-parentheses
        -Wno-switch
        -Wno-dangling-else
    )
    add_definitions(
        -DRARDLL
        -D_FILE_OFFSET_BITS=64
        -D_LARGEFILE_SOURCE
        -DRAR_SMP
        -D_UNIX
        -D_REENTRANT
        -DENV_UNIX
        -DUNICODE
        -D_UNICODE
    )
endif()

set(UNRAR_SRC_DIR unrar)
set(UNRAR_SOURCES
    ${UNRAR_SRC_DIR}/rar.cpp
    ${UNRAR_SRC_DIR}/strlist.cpp
    ${UNRAR_SRC_DIR}/strfn.cpp
    ${UNRAR_SRC_DIR}/pathfn.cpp
    ${UNRAR_SRC_DIR}/smallfn.cpp
    ${UNRAR_SRC_DIR}/global.cpp
    ${UNRAR_SRC_DIR}/file.cpp
    ${UNRAR_SRC_DIR}/filefn.cpp
    ${UNRAR_SRC_DIR}/filcreat.cpp
    ${UNRAR_SRC_DIR}/archive.cpp
    ${UNRAR_SRC_DIR}/arcread.cpp
    ${UNRAR_SRC_DIR}/unicode.cpp
    ${UNRAR_SRC_DIR}/system.cpp
    ${UNRAR_SRC_DIR}/crypt.cpp
    ${UNRAR_SRC_DIR}/crc.cpp
    ${UNRAR_SRC_DIR}/rawread.cpp
    ${UNRAR_SRC_DIR}/encname.cpp
    ${UNRAR_SRC_DIR}/resource.cpp
    ${UNRAR_SRC_DIR}/match.cpp
    ${UNRAR_SRC_DIR}/timefn.cpp
    ${UNRAR_SRC_DIR}/rdwrfn.cpp
    ${UNRAR_SRC_DIR}/consio.cpp
    ${UNRAR_SRC_DIR}/options.cpp
    ${UNRAR_SRC_DIR}/errhnd.cpp
    ${UNRAR_SRC_DIR}/rarvm.cpp
    ${UNRAR_SRC_DIR}/secpassword.cpp
    ${UNRAR_SRC_DIR}/rijndael.cpp
    ${UNRAR_SRC_DIR}/getbits.cpp
    ${UNRAR_SRC_DIR}/sha1.cpp
    ${UNRAR_SRC_DIR}/sha256.cpp
    ${UNRAR_SRC_DIR}/blake2s.cpp
    ${UNRAR_SRC_DIR}/hash.cpp
    ${UNRAR_SRC_DIR}/extinfo.cpp
    ${UNRAR_SRC_DIR}/extract.cpp
    ${UNRAR_SRC_DIR}/volume.cpp
    ${UNRAR_SRC_DIR}/list.cpp
    ${UNRAR_SRC_DIR}/find.cpp
    ${UNRAR_SRC_DIR}/unpack.cpp
    ${UNRAR_SRC_DIR}/headers.cpp
    ${UNRAR_SRC_DIR}/threadpool.cpp
    ${UNRAR_SRC_DIR}/rs16.cpp
    ${UNRAR_SRC_DIR}/cmddata.cpp
    ${UNRAR_SRC_DIR}/ui.cpp
    ${UNRAR_SRC_DIR}/largepage.cpp
    ${UNRAR_SRC_DIR}/filestr.cpp
    ${UNRAR_SRC_DIR}/scantree.cpp
    ${UNRAR_SRC_DIR}/dll.cpp
    ${UNRAR_SRC_DIR}/qopen.cpp
)

if(WIN32)
    list(APPEND UNRAR_SOURCES
        ${UNRAR_SRC_DIR}/isnt.cpp
        ${UNRAR_SRC_DIR}/motw.cpp
        ${UNRAR_SRC_DIR}/rs.cpp
    )
endif()

set(Z7_SRC_DIR lzma/CPP)
set(Z7_SOURCES
    ${Z7_SRC_DIR}/Common/CRC.cpp
    ${Z7_SRC_DIR}/Common/CrcReg.cpp
    ${Z7_SRC_DIR}/Common/IntToString.cpp
    ${Z7_SRC_DIR}/Common/LzFindPrepare.cpp
    ${Z7_SRC_DIR}/Common/NewHandler.cpp
    ${Z7_SRC_DIR}/Common/MyString.cpp
    ${Z7_SRC_DIR}/Common/StringConvert.cpp
    ${Z7_SRC_DIR}/Common/UTFConvert.cpp
    ${Z7_SRC_DIR}/Common/StringToInt.cpp
    ${Z7_SRC_DIR}/Common/MyVector.cpp
    ${Z7_SRC_DIR}/Common/Wildcard.cpp
    ${Z7_SRC_DIR}/Common/MyXml.cpp
    ${Z7_SRC_DIR}/Common/MyWindows.cpp
    ${Z7_SRC_DIR}/Common/MyMap.cpp

    ${Z7_SRC_DIR}/Windows/FileDir.cpp
    ${Z7_SRC_DIR}/Windows/FileFind.cpp
    ${Z7_SRC_DIR}/Windows/FileIO.cpp
    ${Z7_SRC_DIR}/Windows/FileName.cpp
    ${Z7_SRC_DIR}/Windows/PropVariant.cpp
    ${Z7_SRC_DIR}/Windows/PropVariantConv.cpp
    ${Z7_SRC_DIR}/Windows/PropVariantUtils.cpp
    ${Z7_SRC_DIR}/Windows/Synchronization.cpp
    ${Z7_SRC_DIR}/Windows/System.cpp
    ${Z7_SRC_DIR}/Windows/TimeUtils.cpp

    ${Z7_SRC_DIR}/7zip/Common/CreateCoder.cpp
    ${Z7_SRC_DIR}/7zip/Common/CWrappers.cpp
    ${Z7_SRC_DIR}/7zip/Common/InBuffer.cpp
    ${Z7_SRC_DIR}/7zip/Common/InOutTempBuffer.cpp
    ${Z7_SRC_DIR}/7zip/Common/FilterCoder.cpp
    ${Z7_SRC_DIR}/7zip/Common/LimitedStreams.cpp
    ${Z7_SRC_DIR}/7zip/Common/MemBlocks.cpp
    ${Z7_SRC_DIR}/7zip/Common/MethodId.cpp
    ${Z7_SRC_DIR}/7zip/Common/MethodProps.cpp
    ${Z7_SRC_DIR}/7zip/Common/OffsetStream.cpp
    ${Z7_SRC_DIR}/7zip/Common/OutBuffer.cpp
    ${Z7_SRC_DIR}/7zip/Common/OutMemStream.cpp
    ${Z7_SRC_DIR}/7zip/Common/ProgressMt.cpp
    ${Z7_SRC_DIR}/7zip/Common/ProgressUtils.cpp
    ${Z7_SRC_DIR}/7zip/Common/PropId.cpp
    ${Z7_SRC_DIR}/7zip/Common/StreamBinder.cpp
    ${Z7_SRC_DIR}/7zip/Common/StreamObjects.cpp
    ${Z7_SRC_DIR}/7zip/Common/StreamUtils.cpp
    ${Z7_SRC_DIR}/7zip/Common/UniqBlocks.cpp
    ${Z7_SRC_DIR}/7zip/Common/VirtThread.cpp

    ${Z7_SRC_DIR}/7zip/Archive/ArchiveExports.cpp
    ${Z7_SRC_DIR}/7zip/Archive/DllExports2.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/CoderMixer2.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/HandlerOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/InStreamWithCRC.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/ItemNameUtils.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/OutStreamWithCRC.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/ParseProperties.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/MultiStream.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/DummyOutStream.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Common/FindSignature.cpp
    ${Z7_SRC_DIR}/7zip/Archive/LzmaHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/GzHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/XzHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Bz2Handler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/SplitHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ZstdHandler.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Cab/CabBlockInStream.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Cab/CabHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Cab/CabHeader.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Cab/CabIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Cab/CabRegister.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Chm/ChmHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Chm/ChmIn.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Udf/UdfHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Udf/UdfIn.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Nsis/NsisDecode.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Nsis/NsisHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Nsis/NsisIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Nsis/NsisRegister.cpp

    ${Z7_SRC_DIR}/7zip/Archive/ArjHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ZHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/LzhHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/CpioHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/RpmHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ArHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/XarHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/DmgHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/HfsHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ApfsHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/SquashfsHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/CramfsHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ExtHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/FatHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/NtfsHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/VhdHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/VhdxHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/VdiHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/VmdkHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/QcowHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/GptHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/MbrHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ComHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/PeHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/ElfHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/MachoHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/SwfHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/FlvHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/MslzHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/IhexHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/PpmdHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/SparseHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/LvmHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/AvbHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/LpHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/UefiHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Base64Handler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/HandlerCont.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Iso/IsoHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Iso/IsoHeader.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Iso/IsoIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Iso/IsoRegister.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarHandlerOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarHeader.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarUpdate.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Tar/TarRegister.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Common/OutStreamWithSha1.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Wim/WimHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Wim/WimHandlerOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Wim/WimIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Wim/WimRegister.cpp

    ${Z7_SRC_DIR}/7zip/Compress/LzxDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/XpressDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzmsDecoder.cpp

    ${Z7_SRC_DIR}/7zip/Archive/7z/7zCompressionMode.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zDecode.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zEncode.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zExtract.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zFolderInStream.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zHandlerOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zHeader.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zProperties.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zSpecStream.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zUpdate.cpp
    ${Z7_SRC_DIR}/7zip/Archive/7z/7zRegister.cpp

    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipAddCommon.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipHandler.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipHandlerOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipIn.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipItem.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipOut.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipUpdate.cpp
    ${Z7_SRC_DIR}/7zip/Archive/Zip/ZipRegister.cpp

    ${Z7_SRC_DIR}/7zip/Compress/CodecExports.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Bcj2Coder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Bcj2Register.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BcjCoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BcjRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BranchMisc.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BranchRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ByteSwap.cpp
    ${Z7_SRC_DIR}/7zip/Compress/CopyCoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/CopyRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/DeltaFilter.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BitlDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/DeflateDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/DeflateEncoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/DeflateRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Deflate64Register.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ImplodeDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzfseDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzOutWindow.cpp
    ${Z7_SRC_DIR}/7zip/Compress/PpmdZip.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ShrinkDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/QuantumDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzhDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ZDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ZlibDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ZlibEncoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ImplodeHuffmanDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/ZstdDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Lzma2Decoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Lzma2Encoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/Lzma2Register.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzmaDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzmaEncoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/LzmaRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/PpmdDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/PpmdEncoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/PpmdRegister.cpp
    ${Z7_SRC_DIR}/7zip/Compress/XzDecoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/XzEncoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BZip2Crc.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BZip2Decoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BZip2Encoder.cpp
    ${Z7_SRC_DIR}/7zip/Compress/BZip2Register.cpp

    ${Z7_SRC_DIR}/7zip/Crypto/MyAes.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/7zAes.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/RandGen.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/MyAesReg.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/7zAesRegister.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/ZipCrypto.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/ZipStrong.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/WzAes.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/HmacSha1.cpp
    ${Z7_SRC_DIR}/7zip/Crypto/Pbkdf2HmacSha1.cpp
)

set(LZMA_C_DIR lzma/C)
set(LZMA_C_SOURCES
    ${LZMA_C_DIR}/7zAlloc.c
    ${LZMA_C_DIR}/7zBuf.c
    ${LZMA_C_DIR}/7zBuf2.c
    ${LZMA_C_DIR}/7zCrc.c
    ${LZMA_C_DIR}/7zCrcOpt.c
    ${LZMA_C_DIR}/7zStream.c
    ${LZMA_C_DIR}/Alloc.c
    ${LZMA_C_DIR}/Bcj2.c
    ${LZMA_C_DIR}/Bcj2Enc.c
    ${LZMA_C_DIR}/Bra.c
    ${LZMA_C_DIR}/Bra86.c
    ${LZMA_C_DIR}/BraIA64.c
    ${LZMA_C_DIR}/BwtSort.c
    ${LZMA_C_DIR}/CpuArch.c
    ${LZMA_C_DIR}/Delta.c
    ${LZMA_C_DIR}/HuffEnc.c
    ${LZMA_C_DIR}/Ppmd8.c
    ${LZMA_C_DIR}/Ppmd8Dec.c
    ${LZMA_C_DIR}/Ppmd8Enc.c
    ${LZMA_C_DIR}/Sha1.c
    ${LZMA_C_DIR}/Sha1Opt.c
    ${LZMA_C_DIR}/Xxh64.c
    ${LZMA_C_DIR}/ZstdDec.c
    ${LZMA_C_DIR}/LzFind.c
    ${LZMA_C_DIR}/LzFindMt.c
    ${LZMA_C_DIR}/LzFindOpt.c
    ${LZMA_C_DIR}/LzmaDec.c
    ${LZMA_C_DIR}/Lzma2Dec.c
    ${LZMA_C_DIR}/Lzma2DecMt.c
    ${LZMA_C_DIR}/LzmaEnc.c
    ${LZMA_C_DIR}/Lzma2Enc.c
    ${LZMA_C_DIR}/MtCoder.c
    ${LZMA_C_DIR}/MtDec.c
    ${LZMA_C_DIR}/Ppmd7.c
    ${LZMA_C_DIR}/Ppmd7Dec.c
    ${LZMA_C_DIR}/Ppmd7Enc.c
    ${LZMA_C_DIR}/Ppmd7aDec.c
    ${LZMA_C_DIR}/Sha256.c
    ${LZMA_C_DIR}/Sha256Opt.c
    ${LZMA_C_DIR}/Sha512.c
    ${LZMA_C_DIR}/Sha512Opt.c
    ${LZMA_C_DIR}/Aes.c
    ${LZMA_C_DIR}/AesOpt.c
    ${LZMA_C_DIR}/SwapBytes.c
    ${LZMA_C_DIR}/Threads.c
    ${LZMA_C_DIR}/XzCrc64.c
    ${LZMA_C_DIR}/XzCrc64Opt.c
    ${LZMA_C_DIR}/XzDec.c
    ${LZMA_C_DIR}/XzEnc.c
    ${LZMA_C_DIR}/XzIn.c
    ${LZMA_C_DIR}/Xz.c
    ${LZMA_C_DIR}/Sort.c
)

set(BIT7Z_SRC_DIR bit7z/src)
set(BIT7Z_SOURCES
    ${BIT7Z_SRC_DIR}/bit7zlibrary.cpp
    ${BIT7Z_SRC_DIR}/bit7zlibraryloader.cpp
    ${BIT7Z_SRC_DIR}/bitabstractarchivecreator.cpp
    ${BIT7Z_SRC_DIR}/bitabstractarchivehandler.cpp
    ${BIT7Z_SRC_DIR}/bitabstractarchiveopener.cpp
    ${BIT7Z_SRC_DIR}/bitarchiveeditor.cpp
    ${BIT7Z_SRC_DIR}/bitarchiveitem.cpp
    ${BIT7Z_SRC_DIR}/bitarchiveiteminfo.cpp
    ${BIT7Z_SRC_DIR}/bitarchiveitemoffset.cpp
    ${BIT7Z_SRC_DIR}/bitarchivereader.cpp
    ${BIT7Z_SRC_DIR}/bitarchivewriter.cpp
    ${BIT7Z_SRC_DIR}/biterror.cpp
    ${BIT7Z_SRC_DIR}/bitexception.cpp
    ${BIT7Z_SRC_DIR}/bitfilecompressor.cpp
    ${BIT7Z_SRC_DIR}/bitformat.cpp
    ${BIT7Z_SRC_DIR}/bitinputarchive.cpp
    ${BIT7Z_SRC_DIR}/bitinputitem.cpp
    ${BIT7Z_SRC_DIR}/bititemsvector.cpp
    ${BIT7Z_SRC_DIR}/bitnestedarchivereader.cpp
    ${BIT7Z_SRC_DIR}/bitoutputarchive.cpp
    ${BIT7Z_SRC_DIR}/bitpropvariant.cpp
    ${BIT7Z_SRC_DIR}/bitsharedlibrary.cpp
    ${BIT7Z_SRC_DIR}/bittypes.cpp
    ${BIT7Z_SRC_DIR}/internal/atomicfilereplacer.cpp
    ${BIT7Z_SRC_DIR}/internal/bufferextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/bufferqueue.cpp
    ${BIT7Z_SRC_DIR}/internal/bufferutil.cpp
    ${BIT7Z_SRC_DIR}/internal/callback.cpp
    ${BIT7Z_SRC_DIR}/internal/cbufferinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cbufferoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cfileinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cfileoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cfixedbufferoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cmultivolumeinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cmultivolumeoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/crawoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cstdinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cstdoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/csymlinkinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/csynchronizedinstream.cpp
    ${BIT7Z_SRC_DIR}/internal/csynchronizedoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/cvolumeoutstream.cpp
    ${BIT7Z_SRC_DIR}/internal/dateutil.cpp
    ${BIT7Z_SRC_DIR}/internal/extractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/failuresourcecategory.cpp
    ${BIT7Z_SRC_DIR}/internal/fileextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/filehandle.cpp
    ${BIT7Z_SRC_DIR}/internal/fixedbufferextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/formatdetect.cpp
    ${BIT7Z_SRC_DIR}/internal/fsindexer.cpp
    ${BIT7Z_SRC_DIR}/internal/fsutil.cpp
    ${BIT7Z_SRC_DIR}/internal/hresultcategory.cpp
    ${BIT7Z_SRC_DIR}/internal/internalcategory.cpp
    ${BIT7Z_SRC_DIR}/internal/opencallback.cpp
    ${BIT7Z_SRC_DIR}/internal/opencategory.cpp
    ${BIT7Z_SRC_DIR}/internal/openerror.cpp
    ${BIT7Z_SRC_DIR}/internal/operationcategory.cpp
    ${BIT7Z_SRC_DIR}/internal/operationresult.cpp
    ${BIT7Z_SRC_DIR}/internal/processeditem.cpp
    ${BIT7Z_SRC_DIR}/internal/rawdataextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/sequentialextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/streamextractcallback.cpp
    ${BIT7Z_SRC_DIR}/internal/stringutil.cpp
    ${BIT7Z_SRC_DIR}/internal/updatecallback.cpp
    ${BIT7Z_SRC_DIR}/internal/win32category.cpp
    ${BIT7Z_SRC_DIR}/internal/windows.cpp
)

set(EXTRA_ASM_SOURCES "")
set(USE_X64_LZMA_ASM OFF)
if(WIN32 AND MSVC AND CMAKE_GENERATOR_PLATFORM STREQUAL "x64")
    enable_language(ASM_MASM)
    set(USE_X64_LZMA_ASM ON)
    list(APPEND EXTRA_ASM_SOURCES lzma/Asm/x86/LzmaDecOpt.asm)
endif()

# Compile shared 7-Zip + bit7z + UnRAR + LegacyEncoding + x64 MASM objects ONCE
add_library(angitq_native_objs OBJECT
    LegacyEncoding.cpp
    ${UNRAR_SOURCES}
    ${Z7_SOURCES}
    ${LZMA_C_SOURCES}
    ${BIT7Z_SOURCES}
    ${EXTRA_ASM_SOURCES}
)

if(USE_X64_LZMA_ASM)
    # Enable 7-Zip's hand-tuned x64 MASM LZMA/LZMA2 assembly decoder (LzmaDec_DecodeReal_3)
    target_compile_definitions(angitq_native_objs PRIVATE Z7_LZMA_DEC_OPT)
endif()

target_include_directories(angitq_native_objs PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${UNRAR_SRC_DIR}
    ${LZMA_C_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/lzma/Asm/x86
    ${Z7_SRC_DIR}
    bit7z/include
    bit7z/include/bit7z
    bit7z/src
)

# 1. Pure C ABI native core DLL for .NET 9 NativeAOT + Avalonia Desktop (zero JVM/JNI dependency)
set(CORE_WIN_DEF "")
if(WIN32)
    set(CORE_WIN_DEF angitq_core.def)
endif()

add_library(angitq-core SHARED
    angitq_core_capi.cpp
    $<TARGET_OBJECTS:angitq_native_objs>
    ${CORE_WIN_DEF}
)

if(MSVC)
    target_link_options(angitq-core PRIVATE
        $<$<CONFIG:Release>:/LTCG>
        $<$<CONFIG:Release>:/OPT:REF>
        $<$<CONFIG:Release>:/OPT:ICF>
    )
endif()

target_include_directories(angitq-core PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${UNRAR_SRC_DIR}
    ${LZMA_C_DIR}
    ${Z7_SRC_DIR}
    bit7z/include
    bit7z/include/bit7z
    bit7z/src
)

if(WIN32)
    target_link_libraries(angitq-core PRIVATE
        shlwapi powrprof psapi bcrypt wbemuuid
        shell32 advapi32 ole32 oleaut32 uuid user32 gdi32
    )
else()
    target_link_libraries(angitq-core PRIVATE dl pthread)
endif()

# 2. Legacy JNI bridge DLL (built automatically when JDK/JNI is present)
if(BUILD_JNI_BRIDGE AND JNI_FOUND)
    set(JNI_WIN_DEF "")
    if(WIN32)
        set(JNI_WIN_DEF exports.def)
    endif()

    add_library(unrar-jni SHARED
        unrar-jni.cpp
        lzma-jni.cpp
        bit7z-jni.cpp
        win_icon_jni.cpp
        $<TARGET_OBJECTS:angitq_native_objs>
        ${JNI_WIN_DEF}
    )

    if(MSVC)
        target_link_options(unrar-jni PRIVATE
            $<$<CONFIG:Release>:/LTCG>
            $<$<CONFIG:Release>:/OPT:REF>
            $<$<CONFIG:Release>:/OPT:ICF>
        )
    endif()

    target_include_directories(unrar-jni PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${JNI_INCLUDE_DIRS}
        ${UNRAR_SRC_DIR}
        ${LZMA_C_DIR}
        ${Z7_SRC_DIR}
        bit7z/include
        bit7z/include/bit7z
        bit7z/src
    )

    if(WIN32)
        target_link_libraries(unrar-jni PRIVATE
            shlwapi powrprof psapi bcrypt wbemuuid
            shell32 advapi32 ole32 oleaut32 uuid user32 gdi32
        )
    else()
        target_link_libraries(unrar-jni PRIVATE dl pthread)
    endif()
endif()

# ==============================================================================
# Native Win32 + GDI+ LiquidGlass Chinese Installer / Uninstaller & LZMA2 Packer
# Built natively for both Windows x64 and Windows ARM64 alongside unrar-jni.dll
# ==============================================================================
if(WIN32)
    set(INSTALLER_LZMA_DEC_SOURCES
        ${LZMA_C_DIR}/LzmaDec.c
        ${LZMA_C_DIR}/Lzma2Dec.c
        ${LZMA_C_DIR}/7zCrc.c
        ${LZMA_C_DIR}/7zCrcOpt.c
        ${LZMA_C_DIR}/Alloc.c
        ${LZMA_C_DIR}/CpuArch.c
    )

    set(INSTALLER_LZMA_ENC_SOURCES
        ${LZMA_C_DIR}/LzmaEnc.c
        ${LZMA_C_DIR}/Lzma2Enc.c
        ${LZMA_C_DIR}/LzFind.c
        ${LZMA_C_DIR}/LzFindMt.c
        ${LZMA_C_DIR}/LzFindOpt.c
        ${LZMA_C_DIR}/MtCoder.c
        ${LZMA_C_DIR}/MtDec.c
        ${LZMA_C_DIR}/Threads.c
        ${LZMA_C_DIR}/7zStream.c
        ${LZMA_C_DIR}/7zCrc.c
        ${LZMA_C_DIR}/7zCrcOpt.c
        ${LZMA_C_DIR}/Alloc.c
        ${LZMA_C_DIR}/CpuArch.c
    )

    add_executable(AngiTQSetup WIN32
        installer/AngiTQSetup.cpp
        installer/AngiTQSetup.rc
        ${INSTALLER_LZMA_DEC_SOURCES}
    )
    target_include_directories(AngiTQSetup PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/installer
        ${LZMA_C_DIR}
    )
    target_link_libraries(AngiTQSetup PRIVATE
        gdiplus
        dwmapi
        shell32
        ole32
        uuid
        advapi32
        user32
        gdi32
        comctl32
    )
    if(MSVC)
        # Manifest is embedded directly via AngiTQSetup.rc (RT_MANIFEST) -> disable duplicate linker manifest
        target_link_options(AngiTQSetup PRIVATE
            /MANIFEST:NO
            $<$<CONFIG:Release>:/LTCG>
            $<$<CONFIG:Release>:/OPT:REF>
            $<$<CONFIG:Release>:/OPT:ICF>
        )
    endif()

    add_executable(AngiTQPacker
        installer/AngiTQPacker.cpp
        ${INSTALLER_LZMA_ENC_SOURCES}
    )
    target_include_directories(AngiTQPacker PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/installer
        ${LZMA_C_DIR}
    )
    if(MSVC)
        target_link_options(AngiTQPacker PRIVATE
            $<$<CONFIG:Release>:/LTCG>
            $<$<CONFIG:Release>:/OPT:REF>
            $<$<CONFIG:Release>:/OPT:ICF>
        )
    endif()
endif()

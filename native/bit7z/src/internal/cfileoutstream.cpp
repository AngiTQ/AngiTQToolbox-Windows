// This is an open source non-commercial project. Dear PVS-Studio, please check it.
// PVS-Studio Static Code Analyzer for C, C++ and C#: http://www.viva64.com

/*
 * bit7z - A C++ static library to interface with the 7-zip shared libraries.
 * Copyright (c) Riccardo Ostani - All Rights Reserved.
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

#include "internal/cfileoutstream.hpp"

#include <cstring>

namespace bit7z {

CFileOutStream::CFileOutStream( const fs::path& filePath, FileFlag fileFlag )
    : mFile( filePath.native(), fileFlag ), mFilePath{ filePath } {}

CFileOutStream::~CFileOutStream() {
    ( void )flushBuffer();
}

auto CFileOutStream::flushBuffer() const noexcept -> HRESULT {
    if ( mBufferedBytes == 0 ) {
        return S_OK;
    }
    std::uint32_t written = 0;
    const auto result = mFile.write(
        mWriteBuffer.data(),
        static_cast< std::uint32_t >( mBufferedBytes ),
        written
    );
    if ( result != S_OK ) {
        if ( written > 0 && written < mBufferedBytes ) {
            std::memmove( mWriteBuffer.data(), mWriteBuffer.data() + written, mBufferedBytes - written );
            mBufferedBytes -= written;
        } else if ( written >= mBufferedBytes ) {
            mBufferedBytes = 0;
        }
        return result;
    }
    mBufferedBytes = 0;
    return S_OK;
}

#ifdef _WIN32
void CFileOutStream::setFileTime( FILETIME creation, FILETIME access, FILETIME modified ) const noexcept {
    // Flush buffered writes BEFORE setting NTFS file timestamps so subsequent destructor flush won't overwrite mtime.
    ( void )flushBuffer();
    ( void )mFile.setFileTime( creation, access, modified );
}
#endif

auto CFileOutStream::path() const & noexcept -> const fs::path& {
    return mFilePath;
}

auto CFileOutStream::path() && noexcept -> fs::path {
    return std::move( mFilePath );
}

COM_DECLSPEC_NOTHROW
STDMETHODIMP CFileOutStream::Write( const void* data, UInt32 size, UInt32* processedSize ) noexcept {
    if ( processedSize != nullptr ) {
        *processedSize = 0;
    }

    if ( size == 0 ) {
        return S_OK;
    }

    // Large writes (>= 128KB) flush pending buffered bytes and write directly with zero extra memcpy.
    if ( static_cast< std::size_t >( size ) >= ( kWriteBufferSize / 2 ) ) {
        if ( mBufferedBytes > 0 ) {
            const auto flushRes = flushBuffer();
            if ( flushRes != S_OK ) {
                return flushRes;
            }
        }
        std::uint32_t totalBytesWritten = 0;
        const auto result = mFile.write( data, size, totalBytesWritten );
        if ( processedSize != nullptr ) {
            *processedSize = totalBytesWritten;
        }
        return result;
    }

    // Coalesce small writes in a lazy 256KB user-space buffer to cut Windows NTFS/Defender WriteFile IRP overhead.
    if ( mWriteBuffer.empty() ) {
        try {
            mWriteBuffer.resize( kWriteBufferSize );
        } catch ( ... ) {
            std::uint32_t totalBytesWritten = 0;
            const auto result = mFile.write( data, size, totalBytesWritten );
            if ( processedSize != nullptr ) {
                *processedSize = totalBytesWritten;
            }
            return result;
        }
    }

    if ( mBufferedBytes + size > kWriteBufferSize ) {
        const auto flushRes = flushBuffer();
        if ( flushRes != S_OK ) {
            return flushRes;
        }
    }

    std::memcpy( mWriteBuffer.data() + mBufferedBytes, data, size );
    mBufferedBytes += size;
    if ( processedSize != nullptr ) {
        *processedSize = size;
    }
    return S_OK;
}

COM_DECLSPEC_NOTHROW
STDMETHODIMP CFileOutStream::Seek( Int64 offset, UInt32 seekOrigin, UInt64* newPosition ) noexcept {
    const auto flushRes = flushBuffer();
    if ( flushRes != S_OK ) {
        return flushRes;
    }
    std::uint64_t finalPosition = 0;
    const auto result = mFile.seek( static_cast< SeekOrigin >( seekOrigin ), offset, finalPosition );
    if ( newPosition != nullptr ) {
        *newPosition = finalPosition;
    }
    return result;
}

COM_DECLSPEC_NOTHROW
STDMETHODIMP CFileOutStream::SetSize( UInt64 newSize ) noexcept {
    const auto flushRes = flushBuffer();
    if ( flushRes != S_OK ) {
        return flushRes;
    }
    return mFile.resize( static_cast< std::uint64_t >( newSize ) ) ? S_OK : E_FAIL;
}

} // namespace bit7z

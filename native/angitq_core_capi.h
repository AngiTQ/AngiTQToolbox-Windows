#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32)
#  define ANGITQ_API __declspec(dllexport)
#  define ANGITQ_CALL __cdecl
#else
#  define ANGITQ_API __attribute__((visibility("default")))
#  define ANGITQ_CALL
#endif

/**
 * Progress callback invoked from native compression/extraction workers.
 * Return 0 to continue, or non-zero to abort immediately.
 */
typedef int (ANGITQ_CALL *angitq_progress_cb)(float progress, const char* status_utf8, void* user_data);

/**
 * Entry listing callback invoked for each archive entry.
 * Return 0 to continue, or non-zero to stop enumerating.
 */
typedef int (ANGITQ_CALL *angitq_entry_cb)(const char* name_utf8, uint64_t size, int is_directory, void* user_data);

// Version queries
ANGITQ_API const char* ANGITQ_CALL angitq_get_7z_version(void);
ANGITQ_API const char* ANGITQ_CALL angitq_get_bit7z_version(void);
ANGITQ_API const char* ANGITQ_CALL angitq_get_unrar_version(void);

// Legacy ZIP codepage (0 = auto UTF-8/system, 936 = GBK, 54936 = GB18030, 950 = Big5, 932 = Shift-JIS)
ANGITQ_API void ANGITQ_CALL angitq_set_zip_codepage(uint32_t codepage);

// 7-Zip / bit7z single-file APIs (return 0 = OK, 1 = cancelled, -1 = error)
ANGITQ_API int ANGITQ_CALL angitq_decompress(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_compress(
    const char* const* src_paths_utf8,
    int src_count,
    const char* dest_archive_utf8,
    const char* format_name_utf8,
    int level,
    const char* password_utf8,
    int solid,
    uint64_t volume_size,
    uint32_t dict_size,
    const char* method_hint_utf8,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_list_entries(
    const char* archive_path_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

// Returns: 0 = not encrypted, 1 = encrypted (data or headers), -1 = error
ANGITQ_API int ANGITQ_CALL angitq_is_7z_encrypted(const char* archive_path_utf8);

// Zero-copy 64-bit multi-volume APIs (.7z.001/.7z.002/..., disguised splits, .zip.001/...)
// verify returns: 0 = password valid / unencrypted, 1 = missing/wrong password, 2 = corrupt/other error
ANGITQ_API int ANGITQ_CALL angitq_verify_password_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* format_name_utf8,
    const char* password_utf8);

ANGITQ_API int ANGITQ_CALL angitq_decompress_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_list_entries_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_extract_selected(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_extract_selected_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* format_name_utf8,
    const char* password_utf8,
    uint32_t codepage,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

// UnRAR 7.30 APIs (supports 64-bit disguised start offset)
ANGITQ_API int ANGITQ_CALL angitq_rar_is_encrypted(const char* archive_path_utf8, int64_t start_offset);

ANGITQ_API int ANGITQ_CALL angitq_rar_list_entries(
    const char* archive_path_utf8,
    const char* password_utf8,
    int64_t start_offset,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

// Returns UnRAR status code (0 = ERAR_SUCCESS, 22 = ERAR_MISSING_PASSWORD, 24 = ERAR_BAD_PASSWORD, -999 = cancelled)
ANGITQ_API int ANGITQ_CALL angitq_rar_extract(
    const char* archive_path_utf8,
    const char* dest_dir_utf8,
    const char* password_utf8,
    int64_t start_offset,
    angitq_progress_cb progress_cb,
    void* user_data);

ANGITQ_API int ANGITQ_CALL angitq_rar_list_entries_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* password_utf8,
    int64_t start_offset,
    angitq_entry_cb entry_cb,
    void* user_data,
    char* err_buf,
    size_t err_buf_len);

ANGITQ_API int ANGITQ_CALL angitq_rar_extract_multivolume(
    const char* const* volume_paths_utf8,
    int volume_count,
    const char* dest_dir_utf8,
    const char* password_utf8,
    int64_t start_offset,
    const char* const* selected_names_utf8,
    int selected_count,
    angitq_progress_cb progress_cb,
    void* user_data);

// Windows native Shell / Registry / HiDPI Icon APIs
// out_argb must have capacity >= size * size uint32_t pixels (0xAARRGGBB). Returns 1 on success, 0 on failure.
ANGITQ_API int ANGITQ_CALL angitq_win_extract_icon_argb(
    const char* file_path_utf8,
    int icon_index,
    int size,
    uint32_t* out_argb);

// Allocates *out_argb buffer; caller MUST free with angitq_free_buffer(*out_argb). Returns 1 on success, 0 on failure.
ANGITQ_API int ANGITQ_CALL angitq_win_extract_shell_thumbnail_argb(
    const char* file_path_utf8,
    int max_size,
    int* out_width,
    int* out_height,
    uint32_t** out_argb);

ANGITQ_API void ANGITQ_CALL angitq_free_buffer(void* ptr);

// Returns: 1 = launched, 2 = cancelled by user (UAC), 0 = failed
ANGITQ_API int ANGITQ_CALL angitq_win_shell_execute_open(const char* file_path_utf8, const char* working_dir_utf8);

// Returns: 1 = dark mode, 0 = light mode, -1 = unavailable
ANGITQ_API int ANGITQ_CALL angitq_win_is_dark_mode(void);

#ifdef __cplusplus
}
#endif

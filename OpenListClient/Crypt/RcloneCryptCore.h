#ifndef RCLONE_CRYPT_CORE_H
#define RCLONE_CRYPT_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define RCLONE_FILE_MAGIC_SIZE 8
#define RCLONE_FILE_NONCE_SIZE 24
#define RCLONE_FILE_HEADER_SIZE 32
#define RCLONE_BLOCK_HEADER_SIZE 16
#define RCLONE_BLOCK_DATA_SIZE 65536
#define RCLONE_BLOCK_SIZE (RCLONE_BLOCK_HEADER_SIZE + RCLONE_BLOCK_DATA_SIZE)

/// Reveals an rclone-obscured (or OpenList "___Obfuscated___"-prefixed) password/salt.
/// Returns output byte length (>= 0) on success, or -1 on invalid input / buffer too small.
int rclone_obscure_reveal(const char *input, char *out_buf, size_t out_cap);

/// Derives rclone Crypt keys using scrypt(N=16384, r=8, p=1, dkLen=80).
/// If `password` is empty, all output keys are zeroed (matching rclone spec).
/// If `salt` is empty, rclone's 16-byte defaultSalt is used.
/// Returns 0 on success, non-zero on error.
int rclone_crypt_derive_keys(
    const uint8_t *password, size_t password_len,
    const uint8_t *salt, size_t salt_len,
    uint8_t out_data_key[32],
    uint8_t out_name_key[32],
    uint8_t out_name_tweak[16]
);

/// Encrypts a single filename/directory segment using PKCS#7 + AES-256-EME.
/// `encoding_mode`: 0 = base32hex (lowercase, no padding), 1 = base64url (no padding).
/// Returns encoded length (>= 0) on success, or -1 on error.
int rclone_crypt_encrypt_segment(
    const uint8_t name_key[32],
    const uint8_t name_tweak[16],
    const uint8_t *plaintext, size_t plaintext_len,
    int encoding_mode,
    char *out_buf, size_t out_cap
);

/// Decrypts a single encrypted filename/directory segment using base32hex/base64url + AES-256-EME + PKCS#7 unpad.
/// `encoding_mode`: 0 = base32hex (lowercase, no padding), 1 = base64url (no padding).
/// Returns plaintext byte length (>= 0) on success, or -1 on invalid input / bad padding / buffer too small.
int rclone_crypt_decrypt_segment(
    const uint8_t name_key[32],
    const uint8_t name_tweak[16],
    const char *encoded,
    int encoding_mode,
    uint8_t *out_buf, size_t out_cap
);

/// Decrypts a single rclone Crypt data block using XSalsa20-Poly1305.
/// `ct_len` must be between 17 and 65552 bytes (16-byte tag + 1..65536 plaintext bytes).
/// Writes `ct_len - 16` plaintext bytes to `out_pt`.
/// Returns 0 on success (tag valid), -1 on authentication failure or invalid length.
int rclone_crypt_decrypt_block(
    const uint8_t data_key[32],
    const uint8_t header_nonce[24],
    uint64_t block_index,
    const uint8_t *ciphertext, size_t ct_len,
    uint8_t *out_pt
);

/// Encrypts a single rclone Crypt data block using XSalsa20-Poly1305.
/// `pt_len` must be between 1 and 65536 bytes.
/// Writes `16 + pt_len` ciphertext bytes (16-byte Poly1305 tag + encrypted payload) to `out_ct`.
/// Returns 0 on success, -1 on invalid length.
int rclone_crypt_encrypt_block(
    const uint8_t data_key[32],
    const uint8_t header_nonce[24],
    uint64_t block_index,
    const uint8_t *plaintext, size_t pt_len,
    uint8_t *out_ct
);

/// Computes the plaintext size given an encrypted rclone file size.
/// Returns -1 if `encrypted_size` is invalid.
int64_t rclone_crypt_decrypted_size(int64_t encrypted_size);

/// Validates the 8-byte "RCLONE\x00\x00" magic header. Returns 1 if valid, 0 otherwise.
int rclone_crypt_check_magic(const uint8_t *header, size_t len);

/// Securely zeroes `n` bytes at `p` using volatile writes to prevent dead-store elimination.
void rclone_crypt_secure_zero(void *p, size_t n);

#ifdef __cplusplus
}
#endif

#endif

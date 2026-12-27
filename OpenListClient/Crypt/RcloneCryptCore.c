#include "RcloneCryptCore.h"

#include <stdlib.h>
#include <string.h>

/* ============================================================================
 * Helpers
 * ============================================================================ */

static void secure_zero(void *p, size_t n) {
    if (!p || n == 0) return;
    volatile unsigned char *vp = (volatile unsigned char *)p;
    while (n--) {
        *vp++ = 0;
    }
}

void rclone_crypt_secure_zero(void *p, size_t n) {
    secure_zero(p, n);
}

static uint32_t load32_be(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | (uint32_t)p[3];
}

static void store32_be(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24);
    p[1] = (uint8_t)(v >> 16);
    p[2] = (uint8_t)(v >> 8);
    p[3] = (uint8_t)v;
}

static uint32_t load32_le(const uint8_t *p) {
    return ((uint32_t)p[0]) | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void store32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
    p[2] = (uint8_t)(v >> 16);
    p[3] = (uint8_t)(v >> 24);
}

static uint32_t rotr32(uint32_t x, int n) {
    return (x >> n) | (x << (32 - n));
}

static uint32_t rotl32(uint32_t x, int n) {
    return (x << n) | (x >> (32 - n));
}

/* ============================================================================
 * SHA-256 / HMAC-SHA-256 / PBKDF2-HMAC-SHA-256
 * ============================================================================ */

static const uint32_t SHA256_K[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
    0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
    0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
    0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
    0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
};

typedef struct {
    uint32_t h[8];
    uint8_t buf[64];
    uint64_t total;
    size_t buf_len;
} sha256_ctx;

static void sha256_compress(sha256_ctx *ctx, const uint8_t block[64]) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) w[i] = load32_be(block + i * 4);
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = ctx->h[0], b = ctx->h[1], c = ctx->h[2], d = ctx->h[3];
    uint32_t e = ctx->h[4], f = ctx->h[5], g = ctx->h[6], h = ctx->h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + S1 + ch + SHA256_K[i] + w[i];
        uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = S0 + maj;
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    ctx->h[0] += a; ctx->h[1] += b; ctx->h[2] += c; ctx->h[3] += d;
    ctx->h[4] += e; ctx->h[5] += f; ctx->h[6] += g; ctx->h[7] += h;
}

static void sha256_init(sha256_ctx *ctx) {
    ctx->h[0] = 0x6a09e667; ctx->h[1] = 0xbb67ae85; ctx->h[2] = 0x3c6ef372; ctx->h[3] = 0xa54ff53a;
    ctx->h[4] = 0x510e527f; ctx->h[5] = 0x9b05688c; ctx->h[6] = 0x1f83d9ab; ctx->h[7] = 0x5be0cd19;
    ctx->total = 0;
    ctx->buf_len = 0;
}

static void sha256_update(sha256_ctx *ctx, const uint8_t *data, size_t len) {
    ctx->total += len;
    while (len > 0) {
        size_t take = 64 - ctx->buf_len;
        if (take > len) take = len;
        memcpy(ctx->buf + ctx->buf_len, data, take);
        ctx->buf_len += take;
        data += take;
        len -= take;
        if (ctx->buf_len == 64) {
            sha256_compress(ctx, ctx->buf);
            ctx->buf_len = 0;
        }
    }
}

static void sha256_final(sha256_ctx *ctx, uint8_t out[32]) {
    uint64_t bit_len = ctx->total * 8;
    ctx->buf[ctx->buf_len++] = 0x80;
    if (ctx->buf_len > 56) {
        while (ctx->buf_len < 64) ctx->buf[ctx->buf_len++] = 0;
        sha256_compress(ctx, ctx->buf);
        ctx->buf_len = 0;
    }
    while (ctx->buf_len < 56) ctx->buf[ctx->buf_len++] = 0;
    for (int i = 7; i >= 0; i--) ctx->buf[ctx->buf_len++] = (uint8_t)(bit_len >> (i * 8));
    sha256_compress(ctx, ctx->buf);
    for (int i = 0; i < 8; i++) store32_be(out + i * 4, ctx->h[i]);
}

static void hmac_sha256(const uint8_t *key, size_t key_len, const uint8_t *msg, size_t msg_len, uint8_t out[32]) {
    uint8_t kpad[64];
    memset(kpad, 0, sizeof(kpad));
    if (key_len > 64) {
        sha256_ctx kc;
        sha256_init(&kc);
        sha256_update(&kc, key, key_len);
        sha256_final(&kc, kpad);
    } else if (key_len > 0) {
        memcpy(kpad, key, key_len);
    }
    uint8_t ipad[64], opad[64];
    for (int i = 0; i < 64; i++) {
        ipad[i] = kpad[i] ^ 0x36;
        opad[i] = kpad[i] ^ 0x5c;
    }
    uint8_t inner[32];
    sha256_ctx c;
    sha256_init(&c);
    sha256_update(&c, ipad, 64);
    sha256_update(&c, msg, msg_len);
    sha256_final(&c, inner);

    sha256_init(&c);
    sha256_update(&c, opad, 64);
    sha256_update(&c, inner, 32);
    sha256_final(&c, out);

    secure_zero(kpad, sizeof(kpad));
    secure_zero(ipad, sizeof(ipad));
    secure_zero(opad, sizeof(opad));
    secure_zero(inner, sizeof(inner));
}

static int pbkdf2_sha256_iter1(
    const uint8_t *pw, size_t pw_len,
    const uint8_t *salt, size_t salt_len,
    uint8_t *dk, size_t dk_len
) {
    if (salt_len > SIZE_MAX - 4) return -1;
    uint8_t *buf = (uint8_t *)malloc(salt_len + 4);
    if (!buf) return -1;
    if (salt_len > 0) memcpy(buf, salt, salt_len);
    uint32_t block = 1;
    uint8_t u[32];
    while (dk_len > 0) {
        store32_be(buf + salt_len, block++);
        hmac_sha256(pw, pw_len, buf, salt_len + 4, u);
        size_t take = dk_len < 32 ? dk_len : 32;
        memcpy(dk, u, take);
        dk += take;
        dk_len -= take;
    }
    secure_zero(u, sizeof(u));
    secure_zero(buf, salt_len + 4);
    free(buf);
    return 0;
}

/* ============================================================================
 * scrypt (N=16384, r=8, p=1) — RFC 7914
 * ============================================================================ */

static void salsa20_8_core(uint32_t b[16]) {
    uint32_t x[16];
    memcpy(x, b, sizeof(x));
    for (int i = 0; i < 8; i += 2) {
        x[4]  ^= rotl32(x[0]  + x[12], 7);  x[8]  ^= rotl32(x[4]  + x[0],  9);
        x[12] ^= rotl32(x[8]  + x[4],  13); x[0]  ^= rotl32(x[12] + x[8],  18);
        x[9]  ^= rotl32(x[5]  + x[1],  7);  x[13] ^= rotl32(x[9]  + x[5],  9);
        x[1]  ^= rotl32(x[13] + x[9],  13); x[5]  ^= rotl32(x[1]  + x[13], 18);
        x[14] ^= rotl32(x[10] + x[6],  7);  x[2]  ^= rotl32(x[14] + x[10], 9);
        x[6]  ^= rotl32(x[2]  + x[14], 13); x[10] ^= rotl32(x[6]  + x[2],  18);
        x[3]  ^= rotl32(x[15] + x[11], 7);  x[7]  ^= rotl32(x[3]  + x[15], 9);
        x[11] ^= rotl32(x[7]  + x[3],  13); x[15] ^= rotl32(x[11] + x[7],  18);

        x[1]  ^= rotl32(x[0]  + x[3],  7);  x[2]  ^= rotl32(x[1]  + x[0],  9);
        x[3]  ^= rotl32(x[2]  + x[1],  13); x[0]  ^= rotl32(x[3]  + x[2],  18);
        x[6]  ^= rotl32(x[5]  + x[4],  7);  x[7]  ^= rotl32(x[6]  + x[5],  9);
        x[4]  ^= rotl32(x[7]  + x[6],  13); x[5]  ^= rotl32(x[4]  + x[7],  18);
        x[11] ^= rotl32(x[10] + x[9],  7);  x[8]  ^= rotl32(x[11] + x[10], 9);
        x[9]  ^= rotl32(x[8]  + x[11], 13); x[10] ^= rotl32(x[9]  + x[8],  18);
        x[12] ^= rotl32(x[15] + x[14], 7);  x[13] ^= rotl32(x[12] + x[15], 9);
        x[14] ^= rotl32(x[13] + x[12], 13); x[15] ^= rotl32(x[14] + x[13], 18);
    }
    for (int i = 0; i < 16; i++) b[i] += x[i];
}

static void scrypt_block_mix(const uint32_t *in, uint32_t *out, uint32_t *x, int r) {
    int blocks = 2 * r;
    memcpy(x, in + (blocks - 1) * 16, 64);
    for (int i = 0; i < blocks; i++) {
        for (int j = 0; j < 16; j++) x[j] ^= in[i * 16 + j];
        salsa20_8_core(x);
        int dst = (i % 2 == 0) ? (i / 2) : (r + i / 2);
        memcpy(out + dst * 16, x, 64);
    }
}

static int scrypt_derive_16384_8_1(
    const uint8_t *pw, size_t pw_len,
    const uint8_t *salt, size_t salt_len,
    uint8_t *dk, size_t dk_len
) {
    const int N = 16384;
    const int r = 8;
    const size_t words = (size_t)(32 * r); /* 256 uint32_t = 1024 bytes */
    const size_t block_bytes = words * 4;
    const size_t v_bytes = (size_t)N * block_bytes;

    uint8_t b_bytes[1024];
    if (pbkdf2_sha256_iter1(pw, pw_len, salt, salt_len, b_bytes, block_bytes) != 0) {
        secure_zero(b_bytes, sizeof(b_bytes));
        return -1;
    }

    uint32_t *V = (uint32_t *)malloc(v_bytes);
    uint32_t *X = (uint32_t *)malloc(block_bytes);
    uint32_t *Y = (uint32_t *)malloc(block_bytes);
    uint32_t *tmp = (uint32_t *)malloc(64);
    if (!V || !X || !Y || !tmp) {
        secure_zero(b_bytes, sizeof(b_bytes));
        free(V); free(X); free(Y); free(tmp);
        return -1;
    }

    for (size_t i = 0; i < words; i++) X[i] = load32_le(b_bytes + i * 4);

    for (int i = 0; i < N; i++) {
        memcpy(V + (size_t)i * words, X, block_bytes);
        scrypt_block_mix(X, Y, tmp, r);
        uint32_t *sw = X; X = Y; Y = sw;
    }

    for (int i = 0; i < N; i++) {
        uint32_t j = X[(2 * r - 1) * 16] & (uint32_t)(N - 1);
        const uint32_t *vj = V + (size_t)j * words;
        for (size_t k = 0; k < words; k++) X[k] ^= vj[k];
        scrypt_block_mix(X, Y, tmp, r);
        uint32_t *sw = X; X = Y; Y = sw;
    }

    for (size_t i = 0; i < words; i++) store32_le(b_bytes + i * 4, X[i]);
    int rc = pbkdf2_sha256_iter1(pw, pw_len, b_bytes, block_bytes, dk, dk_len);

    secure_zero(V, v_bytes);
    secure_zero(X, block_bytes);
    secure_zero(Y, block_bytes);
    secure_zero(tmp, 64);
    secure_zero(b_bytes, sizeof(b_bytes));
    free(V); free(X); free(Y); free(tmp);
    return rc;
}

/* ============================================================================
 * XSalsa20-Poly1305 (NaCl secretbox_open_easy)
 * ============================================================================ */

static const uint8_t SALSA_SIGMA[16] = "expand 32-byte k";

static void salsa20_core(uint8_t out[64], const uint8_t in[16], const uint8_t k[32], const uint8_t c[16]) {
    uint32_t j[16];
    j[0] = load32_le(c + 0);
    j[1] = load32_le(k + 0);
    j[2] = load32_le(k + 4);
    j[3] = load32_le(k + 8);
    j[4] = load32_le(k + 12);
    j[5] = load32_le(c + 4);
    j[6] = load32_le(in + 0);
    j[7] = load32_le(in + 4);
    j[8] = load32_le(in + 8);
    j[9] = load32_le(in + 12);
    j[10] = load32_le(c + 8);
    j[11] = load32_le(k + 16);
    j[12] = load32_le(k + 20);
    j[13] = load32_le(k + 24);
    j[14] = load32_le(k + 28);
    j[15] = load32_le(c + 12);

    uint32_t x[16];
    memcpy(x, j, sizeof(x));
    for (int i = 0; i < 20; i += 2) {
        x[4]  ^= rotl32(x[0]  + x[12], 7);  x[8]  ^= rotl32(x[4]  + x[0],  9);
        x[12] ^= rotl32(x[8]  + x[4],  13); x[0]  ^= rotl32(x[12] + x[8],  18);
        x[9]  ^= rotl32(x[5]  + x[1],  7);  x[13] ^= rotl32(x[9]  + x[5],  9);
        x[1]  ^= rotl32(x[13] + x[9],  13); x[5]  ^= rotl32(x[1]  + x[13], 18);
        x[14] ^= rotl32(x[10] + x[6],  7);  x[2]  ^= rotl32(x[14] + x[10], 9);
        x[6]  ^= rotl32(x[2]  + x[14], 13); x[10] ^= rotl32(x[6]  + x[2],  18);
        x[3]  ^= rotl32(x[15] + x[11], 7);  x[7]  ^= rotl32(x[3]  + x[15], 9);
        x[11] ^= rotl32(x[7]  + x[3],  13); x[15] ^= rotl32(x[11] + x[7],  18);

        x[1]  ^= rotl32(x[0]  + x[3],  7);  x[2]  ^= rotl32(x[1]  + x[0],  9);
        x[3]  ^= rotl32(x[2]  + x[1],  13); x[0]  ^= rotl32(x[3]  + x[2],  18);
        x[6]  ^= rotl32(x[5]  + x[4],  7);  x[7]  ^= rotl32(x[6]  + x[5],  9);
        x[4]  ^= rotl32(x[7]  + x[6],  13); x[5]  ^= rotl32(x[4]  + x[7],  18);
        x[11] ^= rotl32(x[10] + x[9],  7);  x[8]  ^= rotl32(x[11] + x[10], 9);
        x[9]  ^= rotl32(x[8]  + x[11], 13); x[10] ^= rotl32(x[9]  + x[8],  18);
        x[12] ^= rotl32(x[15] + x[14], 7);  x[13] ^= rotl32(x[12] + x[15], 9);
        x[14] ^= rotl32(x[13] + x[12], 13); x[15] ^= rotl32(x[14] + x[13], 18);
    }

    for (int i = 0; i < 16; i++) store32_le(out + i * 4, x[i] + j[i]);
}

static void hsalsa20_fix(uint8_t out[32], const uint8_t in[16], const uint8_t k[32], const uint8_t c[16]) {
    uint32_t x[16];
    x[0] = load32_le(c + 0);
    x[1] = load32_le(k + 0);
    x[2] = load32_le(k + 4);
    x[3] = load32_le(k + 8);
    x[4] = load32_le(k + 12);
    x[5] = load32_le(c + 4);
    x[6] = load32_le(in + 0);
    x[7] = load32_le(in + 4);
    x[8] = load32_le(in + 8);
    x[9] = load32_le(in + 12);
    x[10] = load32_le(c + 8);
    x[11] = load32_le(k + 16);
    x[12] = load32_le(k + 20);
    x[13] = load32_le(k + 24);
    x[14] = load32_le(k + 28);
    x[15] = load32_le(c + 12);

    for (int i = 0; i < 20; i += 2) {
        x[4]  ^= rotl32(x[0]  + x[12], 7);  x[8]  ^= rotl32(x[4]  + x[0],  9);
        x[12] ^= rotl32(x[8]  + x[4],  13); x[0]  ^= rotl32(x[12] + x[8],  18);
        x[9]  ^= rotl32(x[5]  + x[1],  7);  x[13] ^= rotl32(x[9]  + x[5],  9);
        x[1]  ^= rotl32(x[13] + x[9],  13); x[5]  ^= rotl32(x[1]  + x[13], 18);
        x[14] ^= rotl32(x[10] + x[6],  7);  x[2]  ^= rotl32(x[14] + x[10], 9);
        x[6]  ^= rotl32(x[2]  + x[14], 13); x[10] ^= rotl32(x[6]  + x[2],  18);
        x[3]  ^= rotl32(x[15] + x[11], 7);  x[7]  ^= rotl32(x[3]  + x[15], 9);
        x[11] ^= rotl32(x[7]  + x[3],  13); x[15] ^= rotl32(x[11] + x[7],  18);

        x[1]  ^= rotl32(x[0]  + x[3],  7);  x[2]  ^= rotl32(x[1]  + x[0],  9);
        x[3]  ^= rotl32(x[2]  + x[1],  13); x[0]  ^= rotl32(x[3]  + x[2],  18);
        x[6]  ^= rotl32(x[5]  + x[4],  7);  x[7]  ^= rotl32(x[6]  + x[5],  9);
        x[4]  ^= rotl32(x[7]  + x[6],  13); x[5]  ^= rotl32(x[4]  + x[7],  18);
        x[11] ^= rotl32(x[10] + x[9],  7);  x[8]  ^= rotl32(x[11] + x[10], 9);
        x[9]  ^= rotl32(x[8]  + x[11], 13); x[10] ^= rotl32(x[9]  + x[8],  18);
        x[12] ^= rotl32(x[15] + x[14], 7);  x[13] ^= rotl32(x[12] + x[15], 9);
        x[14] ^= rotl32(x[13] + x[12], 13); x[15] ^= rotl32(x[14] + x[13], 18);
    }

    store32_le(out + 0,  x[0]);
    store32_le(out + 4,  x[5]);
    store32_le(out + 8,  x[10]);
    store32_le(out + 12, x[15]);
    store32_le(out + 16, x[6]);
    store32_le(out + 20, x[7]);
    store32_le(out + 24, x[8]);
    store32_le(out + 28, x[9]);
}

static void salsa20_xor(
    uint8_t *out, const uint8_t *in, size_t len,
    const uint8_t nonce8[8], const uint8_t k[32], uint64_t initial_counter
) {
    uint8_t counter_nonce[16];
    memcpy(counter_nonce, nonce8, 8);
    uint64_t ctr = initial_counter;
    uint8_t block[64];
    while (len > 0) {
        for (int i = 0; i < 8; i++) counter_nonce[8 + i] = (uint8_t)((ctr >> (i * 8)) & 0xff);
        salsa20_core(block, counter_nonce, k, SALSA_SIGMA);
        size_t take = len < 64 ? len : 64;
        for (size_t i = 0; i < take; i++) out[i] = in[i] ^ block[i];
        out += take;
        in += take;
        len -= take;
        ctr++;
    }
    secure_zero(block, sizeof(block));
}

/* Poly1305 (radix 2^26, public domain / Floodyberry style) */
static void poly1305_mac(uint8_t tag[16], const uint8_t *m, size_t bytes, const uint8_t key[32]) {
    uint32_t r0 = (load32_le(key + 0)) & 0x3ffffff;
    uint32_t r1 = (load32_le(key + 3) >> 2) & 0x3ffff03;
    uint32_t r2 = (load32_le(key + 6) >> 4) & 0x3ffc0ff;
    uint32_t r3 = (load32_le(key + 9) >> 6) & 0x3f03fff;
    uint32_t r4 = (load32_le(key + 12) >> 8) & 0x00fffff;

    uint32_t s1 = r1 * 5, s2 = r2 * 5, s3 = r3 * 5, s4 = r4 * 5;
    uint32_t h0 = 0, h1 = 0, h2 = 0, h3 = 0, h4 = 0;

    while (bytes > 0) {
        uint8_t buf[16];
        uint32_t hibit = (1U << 24);
        if (bytes >= 16) {
            memcpy(buf, m, 16);
            m += 16;
            bytes -= 16;
        } else {
            memset(buf, 0, 16);
            memcpy(buf, m, bytes);
            buf[bytes] = 1;
            hibit = 0;
            m += bytes;
            bytes = 0;
        }
        h0 += load32_le(buf + 0) & 0x3ffffff;
        h1 += (load32_le(buf + 3) >> 2) & 0x3ffffff;
        h2 += (load32_le(buf + 6) >> 4) & 0x3ffffff;
        h3 += (load32_le(buf + 9) >> 6) & 0x3ffffff;
        h4 += (load32_le(buf + 12) >> 8) | hibit;

        uint64_t d0 = (uint64_t)h0*r0 + (uint64_t)h1*s4 + (uint64_t)h2*s3 + (uint64_t)h3*s2 + (uint64_t)h4*s1;
        uint64_t d1 = (uint64_t)h0*r1 + (uint64_t)h1*r0 + (uint64_t)h2*s4 + (uint64_t)h3*s3 + (uint64_t)h4*s2;
        uint64_t d2 = (uint64_t)h0*r2 + (uint64_t)h1*r1 + (uint64_t)h2*r0 + (uint64_t)h3*s4 + (uint64_t)h4*s3;
        uint64_t d3 = (uint64_t)h0*r3 + (uint64_t)h1*r2 + (uint64_t)h2*r1 + (uint64_t)h3*r0 + (uint64_t)h4*s4;
        uint64_t d4 = (uint64_t)h0*r4 + (uint64_t)h1*r3 + (uint64_t)h2*r2 + (uint64_t)h3*r1 + (uint64_t)h4*r0;

        uint32_t c;
        c = (uint32_t)(d0 >> 26); h0 = (uint32_t)d0 & 0x3ffffff; d1 += c;
        c = (uint32_t)(d1 >> 26); h1 = (uint32_t)d1 & 0x3ffffff; d2 += c;
        c = (uint32_t)(d2 >> 26); h2 = (uint32_t)d2 & 0x3ffffff; d3 += c;
        c = (uint32_t)(d3 >> 26); h3 = (uint32_t)d3 & 0x3ffffff; d4 += c;
        c = (uint32_t)(d4 >> 26); h4 = (uint32_t)d4 & 0x3ffffff; h0 += c * 5;
        c = h0 >> 26; h0 &= 0x3ffffff; h1 += c;
    }

    uint32_t c;
    c = h1 >> 26; h1 &= 0x3ffffff; h2 += c;
    c = h2 >> 26; h2 &= 0x3ffffff; h3 += c;
    c = h3 >> 26; h3 &= 0x3ffffff; h4 += c;
    c = h4 >> 26; h4 &= 0x3ffffff; h0 += c * 5;
    c = h0 >> 26; h0 &= 0x3ffffff; h1 += c;

    uint32_t g0 = h0 + 5; c = g0 >> 26; g0 &= 0x3ffffff;
    uint32_t g1 = h1 + c; c = g1 >> 26; g1 &= 0x3ffffff;
    uint32_t g2 = h2 + c; c = g2 >> 26; g2 &= 0x3ffffff;
    uint32_t g3 = h3 + c; c = g3 >> 26; g3 &= 0x3ffffff;
    uint32_t g4 = h4 + c - (1U << 26);

    uint32_t mask = (g4 >> 31) - 1;
    g0 &= mask; g1 &= mask; g2 &= mask; g3 &= mask; g4 &= mask;
    mask = ~mask;
    h0 = (h0 & mask) | g0;
    h1 = (h1 & mask) | g1;
    h2 = (h2 & mask) | g2;
    h3 = (h3 & mask) | g3;
    h4 = (h4 & mask) | g4;

    h0 = (h0 | (h1 << 26)) & 0xffffffff;
    h1 = ((h1 >> 6) | (h2 << 20)) & 0xffffffff;
    h2 = ((h2 >> 12) | (h3 << 14)) & 0xffffffff;
    h3 = ((h3 >> 18) | (h4 << 8)) & 0xffffffff;

    uint64_t f;
    f = (uint64_t)h0 + load32_le(key + 16); h0 = (uint32_t)f;
    f = (uint64_t)h1 + load32_le(key + 20) + (f >> 32); h1 = (uint32_t)f;
    f = (uint64_t)h2 + load32_le(key + 24) + (f >> 32); h2 = (uint32_t)f;
    f = (uint64_t)h3 + load32_le(key + 28) + (f >> 32); h3 = (uint32_t)f;

    store32_le(tag + 0, h0);
    store32_le(tag + 4, h1);
    store32_le(tag + 8, h2);
    store32_le(tag + 12, h3);
}

static void nonce_add_u64(uint8_t out[24], const uint8_t base[24], uint64_t add) {
    memcpy(out, base, 24);
    uint16_t carry = 0;
    for (int i = 0; i < 8; i++) {
        carry += (uint16_t)out[i] + (uint16_t)(add & 0xff);
        out[i] = (uint8_t)carry;
        carry >>= 8;
        add >>= 8;
    }
    for (int i = 8; i < 24 && carry != 0; i++) {
        carry += (uint16_t)out[i];
        out[i] = (uint8_t)carry;
        carry >>= 8;
    }
}

/* ============================================================================
 * AES-256 (FIPS 197) + AES-256-CTR + AES-256-EME
 * ============================================================================ */

static const uint8_t AES_SBOX[256] = {
    0x63,0x7c,0x77,0x7b,0xf2,0x6b,0x6f,0xc5,0x30,0x01,0x67,0x2b,0xfe,0xd7,0xab,0x76,
    0xca,0x82,0xc9,0x7d,0xfa,0x59,0x47,0xf0,0xad,0xd4,0xa2,0xaf,0x9c,0xa4,0x72,0xc0,
    0xb7,0xfd,0x93,0x26,0x36,0x3f,0xf7,0xcc,0x34,0xa5,0xe5,0xf1,0x71,0xd8,0x31,0x15,
    0x04,0xc7,0x23,0xc3,0x18,0x96,0x05,0x9a,0x07,0x12,0x80,0xe2,0xeb,0x27,0xb2,0x75,
    0x09,0x83,0x2c,0x1a,0x1b,0x6e,0x5a,0xa0,0x52,0x3b,0xd6,0xb3,0x29,0xe3,0x2f,0x84,
    0x53,0xd1,0x00,0xed,0x20,0xfc,0xb1,0x5b,0x6a,0xcb,0xbe,0x39,0x4a,0x4c,0x58,0xcf,
    0xd0,0xef,0xaa,0xfb,0x43,0x4d,0x33,0x85,0x45,0xf9,0x02,0x7f,0x50,0x3c,0x9f,0xa8,
    0x51,0xa3,0x40,0x8f,0x92,0x9d,0x38,0xf5,0xbc,0xb6,0xda,0x21,0x10,0xff,0xf3,0xd2,
    0xcd,0x0c,0x13,0xec,0x5f,0x97,0x44,0x17,0xc4,0xa7,0x7e,0x3d,0x64,0x5d,0x19,0x73,
    0x60,0x81,0x4f,0xdc,0x22,0x2a,0x90,0x88,0x46,0xee,0xb8,0x14,0xde,0x5e,0x0b,0xdb,
    0xe0,0x32,0x3a,0x0a,0x49,0x06,0x24,0x5c,0xc2,0xd3,0xac,0x62,0x91,0x95,0xe4,0x79,
    0xe7,0xc8,0x37,0x6d,0x8d,0xd5,0x4e,0xa9,0x6c,0x56,0xf4,0xea,0x65,0x7a,0xae,0x08,
    0xba,0x78,0x25,0x2e,0x1c,0xa6,0xb4,0xc6,0xe8,0xdd,0x74,0x1f,0x4b,0xbd,0x8b,0x8a,
    0x70,0x3e,0xb5,0x66,0x48,0x03,0xf6,0x0e,0x61,0x35,0x57,0xb9,0x86,0xc1,0x1d,0x9e,
    0xe1,0xf8,0x98,0x11,0x69,0xd9,0x8e,0x94,0x9b,0x1e,0x87,0xe9,0xce,0x55,0x28,0xdf,
    0x8c,0xa1,0x89,0x0d,0xbf,0xe6,0x42,0x68,0x41,0x99,0x2d,0x0f,0xb0,0x54,0xbb,0x16
};

static const uint8_t AES_RCON[15] = {
    0x8d,0x01,0x02,0x04,0x08,0x10,0x20,0x40,0x80,0x1b,0x36,0x6c,0xd8,0xab,0x4d
};

static uint8_t gf_xtime(uint8_t x) {
    return (uint8_t)((x << 1) ^ (((x >> 7) & 1) * 0x1b));
}

static void aes256_expand_key(const uint8_t key[32], uint8_t rk[240]) {
    memcpy(rk, key, 32);
    int bytes_gen = 32;
    int rcon_i = 1;
    uint8_t temp[4];
    while (bytes_gen < 240) {
        memcpy(temp, rk + bytes_gen - 4, 4);
        if (bytes_gen % 32 == 0) {
            uint8_t t = temp[0];
            temp[0] = AES_SBOX[temp[1]] ^ AES_RCON[rcon_i++];
            temp[1] = AES_SBOX[temp[2]];
            temp[2] = AES_SBOX[temp[3]];
            temp[3] = AES_SBOX[t];
        } else if (bytes_gen % 32 == 16) {
            for (int i = 0; i < 4; i++) temp[i] = AES_SBOX[temp[i]];
        }
        for (int i = 0; i < 4; i++) {
            rk[bytes_gen] = rk[bytes_gen - 32] ^ temp[i];
            bytes_gen++;
        }
    }
}

static void aes256_encrypt_block(const uint8_t rk[240], const uint8_t in[16], uint8_t out[16]) {
    uint8_t s[16];
    for (int i = 0; i < 16; i++) s[i] = in[i] ^ rk[i];
    for (int round = 1; round <= 14; round++) {
        for (int i = 0; i < 16; i++) s[i] = AES_SBOX[s[i]];
        uint8_t t;
        t = s[1]; s[1] = s[5]; s[5] = s[9]; s[9] = s[13]; s[13] = t;
        t = s[2]; s[2] = s[10]; s[10] = t; t = s[6]; s[6] = s[14]; s[14] = t;
        t = s[15]; s[15] = s[11]; s[11] = s[7]; s[7] = s[3]; s[3] = t;
        if (round < 14) {
            for (int c = 0; c < 4; c++) {
                uint8_t *col = s + c * 4;
                uint8_t a0 = col[0], a1 = col[1], a2 = col[2], a3 = col[3];
                uint8_t xo = a0 ^ a1 ^ a2 ^ a3;
                col[0] ^= xo ^ gf_xtime(a0 ^ a1);
                col[1] ^= xo ^ gf_xtime(a1 ^ a2);
                col[2] ^= xo ^ gf_xtime(a2 ^ a3);
                col[3] ^= xo ^ gf_xtime(a3 ^ a0);
            }
        }
        const uint8_t *r = rk + round * 16;
        for (int i = 0; i < 16; i++) s[i] ^= r[i];
    }
    memcpy(out, s, 16);
}

static const uint8_t AES_INV_SBOX[256] = {
    0x52,0x09,0x6a,0xd5,0x30,0x36,0xa5,0x38,0xbf,0x40,0xa3,0x9e,0x81,0xf3,0xd7,0xfb,
    0x7c,0xe3,0x39,0x82,0x9b,0x2f,0xff,0x87,0x34,0x8e,0x43,0x44,0xc4,0xde,0xe9,0xcb,
    0x54,0x7b,0x94,0x32,0xa6,0xc2,0x23,0x3d,0xee,0x4c,0x95,0x0b,0x42,0xfa,0xc3,0x4e,
    0x08,0x2e,0xa1,0x66,0x28,0xd9,0x24,0xb2,0x76,0x5b,0xa2,0x49,0x6d,0x8b,0xd1,0x25,
    0x72,0xf8,0xf6,0x64,0x86,0x68,0x98,0x16,0xd4,0xa4,0x5c,0xcc,0x5d,0x65,0xb6,0x92,
    0x6c,0x70,0x48,0x50,0xfd,0xed,0xb9,0xda,0x5e,0x15,0x46,0x57,0xa7,0x8d,0x9d,0x84,
    0x90,0xd8,0xab,0x00,0x8c,0xbc,0xd3,0x0a,0xf7,0xe4,0x58,0x05,0xb8,0xb3,0x45,0x06,
    0xd0,0x2c,0x1e,0x8f,0xca,0x3f,0x0f,0x02,0xc1,0xaf,0xbd,0x03,0x01,0x13,0x8a,0x6b,
    0x3a,0x91,0x11,0x41,0x4f,0x67,0xdc,0xea,0x97,0xf2,0xcf,0xce,0xf0,0xb4,0xe6,0x73,
    0x96,0xac,0x74,0x22,0xe7,0xad,0x35,0x85,0xe2,0xf9,0x37,0xe8,0x1c,0x75,0xdf,0x6e,
    0x47,0xf1,0x1a,0x71,0x1d,0x29,0xc5,0x89,0x6f,0xb7,0x62,0x0e,0xaa,0x18,0xbe,0x1b,
    0xfc,0x56,0x3e,0x4b,0xc6,0xd2,0x79,0x20,0x9a,0xdb,0xc0,0xfe,0x78,0xcd,0x5a,0xf4,
    0x1f,0xdd,0xa8,0x33,0x88,0x07,0xc7,0x31,0xb1,0x12,0x10,0x59,0x27,0x80,0xec,0x5f,
    0x60,0x51,0x7f,0xa9,0x19,0xb5,0x4a,0x0d,0x2d,0xe5,0x7a,0x9f,0x93,0xc9,0x9c,0xef,
    0xa0,0xe0,0x3b,0x4d,0xae,0x2a,0xf5,0xb0,0xc8,0xeb,0xbb,0x3c,0x83,0x53,0x99,0x61,
    0x17,0x2b,0x04,0x7e,0xba,0x77,0xd6,0x26,0xe1,0x69,0x14,0x63,0x55,0x21,0x0c,0x7d
};

static uint8_t gf_mul(uint8_t a, uint8_t b) {
    uint8_t p = 0;
    for (int i = 0; i < 8; i++) {
        if (b & 1) p ^= a;
        a = gf_xtime(a);
        b >>= 1;
    }
    return p;
}

static void aes256_decrypt_block(const uint8_t rk[240], const uint8_t in[16], uint8_t out[16]) {
    uint8_t s[16];
    const uint8_t *r = rk + 14 * 16;
    for (int i = 0; i < 16; i++) s[i] = in[i] ^ r[i];
    for (int round = 13; round >= 0; round--) {
        uint8_t t;
        /* InvShiftRows */
        t = s[13]; s[13] = s[9]; s[9] = s[5]; s[5] = s[1]; s[1] = t;
        t = s[2]; s[2] = s[10]; s[10] = t; t = s[6]; s[6] = s[14]; s[14] = t;
        t = s[3]; s[3] = s[7]; s[7] = s[11]; s[11] = s[15]; s[15] = t;
        /* InvSubBytes */
        for (int i = 0; i < 16; i++) s[i] = AES_INV_SBOX[s[i]];
        /* AddRoundKey */
        r = rk + round * 16;
        for (int i = 0; i < 16; i++) s[i] ^= r[i];
        /* InvMixColumns */
        if (round > 0) {
            for (int c = 0; c < 4; c++) {
                uint8_t *col = s + c * 4;
                uint8_t a0 = col[0], a1 = col[1], a2 = col[2], a3 = col[3];
                col[0] = (uint8_t)(gf_mul(a0, 14) ^ gf_mul(a1, 11) ^ gf_mul(a2, 13) ^ gf_mul(a3, 9));
                col[1] = (uint8_t)(gf_mul(a0, 9)  ^ gf_mul(a1, 14) ^ gf_mul(a2, 11) ^ gf_mul(a3, 13));
                col[2] = (uint8_t)(gf_mul(a0, 13) ^ gf_mul(a1, 9)  ^ gf_mul(a2, 14) ^ gf_mul(a3, 11));
                col[3] = (uint8_t)(gf_mul(a0, 11) ^ gf_mul(a1, 13) ^ gf_mul(a2, 9)  ^ gf_mul(a3, 14));
            }
        }
    }
    memcpy(out, s, 16);
}

static void eme_mult_by_two(uint8_t out[16], const uint8_t in[16]) {
    uint8_t tmp[16];
    tmp[0] = (uint8_t)(2 * in[0]);
    if (in[15] >= 128) tmp[0] ^= 0x87;
    for (int j = 1; j < 16; j++) {
        tmp[j] = (uint8_t)(2 * in[j] + (in[j - 1] >> 7));
    }
    memcpy(out, tmp, 16);
}

static void eme_xor16(uint8_t out[16], const uint8_t a[16], const uint8_t b[16]) {
    for (int i = 0; i < 16; i++) out[i] = a[i] ^ b[i];
}

static int aes256_eme_encrypt(const uint8_t key[32], const uint8_t tweak[16], const uint8_t *pt, size_t len, uint8_t *ct) {
    if (len == 0 || (len % 16) != 0) return -1;
    size_t m = len / 16;
    if (m > 128) return -1;

    uint8_t rk[240];
    aes256_expand_key(key, rk);

    uint8_t LTable[128][16];
    uint8_t zero[16] = {0};
    uint8_t Li[16];
    aes256_encrypt_block(rk, zero, Li);
    for (size_t i = 0; i < m; i++) {
        eme_mult_by_two(Li, Li);
        memcpy(LTable[i], Li, 16);
    }

    uint8_t PPj[16];
    for (size_t j = 0; j < m; j++) {
        eme_xor16(PPj, pt + j * 16, LTable[j]);
        aes256_encrypt_block(rk, PPj, ct + j * 16);
    }

    uint8_t MP[16];
    eme_xor16(MP, ct, tweak);
    for (size_t j = 1; j < m; j++) eme_xor16(MP, MP, ct + j * 16);

    uint8_t MC[16];
    aes256_encrypt_block(rk, MP, MC);

    uint8_t M[16];
    eme_xor16(M, MP, MC);
    for (size_t j = 1; j < m; j++) {
        eme_mult_by_two(M, M);
        eme_xor16(ct + j * 16, ct + j * 16, M);
    }

    uint8_t CCC1[16];
    eme_xor16(CCC1, MC, tweak);
    for (size_t j = 1; j < m; j++) eme_xor16(CCC1, CCC1, ct + j * 16);
    memcpy(ct, CCC1, 16);

    for (size_t j = 0; j < m; j++) {
        aes256_encrypt_block(rk, ct + j * 16, ct + j * 16);
        eme_xor16(ct + j * 16, ct + j * 16, LTable[j]);
    }
    return 0;
}

static int aes256_eme_decrypt(const uint8_t key[32], const uint8_t tweak[16], const uint8_t *ct, size_t len, uint8_t *pt) {
    if (len == 0 || (len % 16) != 0) return -1;
    size_t m = len / 16;
    if (m > 128) return -1;

    uint8_t rk[240];
    aes256_expand_key(key, rk);

    uint8_t LTable[128][16];
    uint8_t zero[16] = {0};
    uint8_t Li[16];
    aes256_encrypt_block(rk, zero, Li);
    for (size_t i = 0; i < m; i++) {
        eme_mult_by_two(Li, Li);
        memcpy(LTable[i], Li, 16);
    }

    uint8_t tmp[16];
    for (size_t j = 0; j < m; j++) {
        eme_xor16(tmp, ct + j * 16, LTable[j]);
        aes256_decrypt_block(rk, tmp, pt + j * 16);
    }

    uint8_t MC[16];
    eme_xor16(MC, pt, tweak);
    for (size_t j = 1; j < m; j++) eme_xor16(MC, MC, pt + j * 16);

    uint8_t MP[16];
    aes256_decrypt_block(rk, MC, MP);

    uint8_t M[16];
    eme_xor16(M, MP, MC);
    for (size_t j = 1; j < m; j++) {
        eme_mult_by_two(M, M);
        eme_xor16(pt + j * 16, pt + j * 16, M);
    }

    uint8_t PPP1[16];
    eme_xor16(PPP1, MP, tweak);
    for (size_t j = 1; j < m; j++) eme_xor16(PPP1, PPP1, pt + j * 16);
    memcpy(pt, PPP1, 16);

    for (size_t j = 0; j < m; j++) {
        aes256_decrypt_block(rk, pt + j * 16, pt + j * 16);
        eme_xor16(pt + j * 16, pt + j * 16, LTable[j]);
    }
    return 0;
}

static int b32hex_val(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'v') return c - 'a' + 10;
    if (c >= 'A' && c <= 'V') return c - 'A' + 10;
    return -1;
}

static int base32hex_decode_nopad(const char *s, uint8_t *out, size_t cap) {
    size_t pos = 0;
    uint32_t buf = 0;
    int bits = 0;
    for (; *s; s++) {
        int v = b32hex_val(*s);
        if (v < 0) return -1;
        buf = (buf << 5) | (uint32_t)v;
        bits += 5;
        if (bits >= 8) {
            bits -= 8;
            if (pos >= cap) return -1;
            out[pos++] = (uint8_t)((buf >> bits) & 0xff);
        }
    }
    /* Reject non-zero trailing pad bits (strict canonical rclone base32hex) */
    if (bits >= 5) return -1;
    if (bits > 0 && ((buf & ((1u << bits) - 1u)) != 0)) return -1;
    return (int)pos;
}

/* ============================================================================
 * Base32hex (lowercase, no padding) & Base64url
 * ============================================================================ */

static const char BASE32HEX_LOWER[] = "0123456789abcdefghijklmnopqrstuv";
static const char BASE64URL[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

static int base32hex_encode_nopad(const uint8_t *in, size_t len, char *out, size_t cap) {
    size_t out_len = (len * 8 + 4) / 5;
    if (out_len + 1 > cap) return -1;
    size_t pos = 0;
    uint32_t buf = 0;
    int bits = 0;
    for (size_t i = 0; i < len; i++) {
        buf = (buf << 8) | in[i];
        bits += 8;
        while (bits >= 5) {
            bits -= 5;
            out[pos++] = BASE32HEX_LOWER[(buf >> bits) & 0x1f];
        }
    }
    if (bits > 0) {
        out[pos++] = BASE32HEX_LOWER[(buf << (5 - bits)) & 0x1f];
    }
    out[pos] = '\0';
    return (int)pos;
}

static int base64url_encode_nopad(const uint8_t *in, size_t len, char *out, size_t cap) {
    size_t out_len = (len * 8 + 5) / 6;
    if (out_len + 1 > cap) return -1;
    size_t pos = 0;
    uint32_t buf = 0;
    int bits = 0;
    for (size_t i = 0; i < len; i++) {
        buf = (buf << 8) | in[i];
        bits += 8;
        while (bits >= 6) {
            bits -= 6;
            out[pos++] = BASE64URL[(buf >> bits) & 0x3f];
        }
    }
    if (bits > 0) {
        out[pos++] = BASE64URL[(buf << (6 - bits)) & 0x3f];
    }
    out[pos] = '\0';
    return (int)pos;
}

static int b64url_val(char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '-' || c == '+') return 62;
    if (c == '_' || c == '/') return 63;
    return -1;
}

static int b64url_strict_val(char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '-') return 62;
    if (c == '_') return 63;
    return -1;
}

static int base64url_decode(const char *s, uint8_t *out, size_t cap) {
    size_t pos = 0;
    uint32_t buf = 0;
    int bits = 0;
    for (; *s; s++) {
        if (*s == '=' || *s == '\n' || *s == '\r' || *s == ' ') continue;
        int v = b64url_val(*s);
        if (v < 0) return -1;
        buf = (buf << 6) | (uint32_t)v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (pos >= cap) return -1;
            out[pos++] = (uint8_t)((buf >> bits) & 0xff);
        }
    }
    return (int)pos;
}

static int base64url_decode_nopad_strict(const char *s, uint8_t *out, size_t cap) {
    size_t pos = 0;
    uint32_t buf = 0;
    int bits = 0;
    for (; *s; s++) {
        int v = b64url_strict_val(*s);
        if (v < 0) return -1;
        buf = (buf << 6) | (uint32_t)v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (pos >= cap) return -1;
            out[pos++] = (uint8_t)((buf >> bits) & 0xff);
        }
    }
    if (bits >= 6) return -1;
    if (bits > 0 && ((buf & ((1u << bits) - 1u)) != 0)) return -1;
    return (int)pos;
}

/* ============================================================================
 * Public API
 * ============================================================================ */

static const uint8_t RCLONE_OBSCURE_KEY[32] = {
    0x9c, 0x93, 0x5b, 0x48, 0x73, 0x0a, 0x55, 0x4d,
    0x6b, 0xfd, 0x7c, 0x63, 0xc8, 0x86, 0xa9, 0x2b,
    0xd3, 0x90, 0x19, 0x8e, 0xb8, 0x12, 0x8a, 0xfb,
    0xf4, 0xde, 0x16, 0x2b, 0x8b, 0x95, 0xf6, 0x38
};

static const uint8_t RCLONE_DEFAULT_SALT[16] = {
    0xA8, 0x0D, 0xF4, 0x3A, 0x8F, 0xBD, 0x03, 0x08,
    0xA7, 0xCA, 0xB8, 0x3E, 0x58, 0x1F, 0x86, 0xB1
};

static const char *OPENLIST_OBFUSCATED_PREFIX = "___Obfuscated___";

int rclone_obscure_reveal(const char *input, char *out_buf, size_t out_cap) {
    if (!input || !out_buf || out_cap == 0) return -1;
    const size_t prefix_len = strlen(OPENLIST_OBFUSCATED_PREFIX);
    if (strncmp(input, OPENLIST_OBFUSCATED_PREFIX, prefix_len) == 0) {
        input += prefix_len;
    }
    size_t in_len = strlen(input);
    if (in_len == 0) {
        out_buf[0] = '\0';
        return 0;
    }
    size_t raw_cap = in_len + 16;
    uint8_t *raw = (uint8_t *)malloc(raw_cap);
    if (!raw) return -1;
    int raw_len = base64url_decode(input, raw, raw_cap);
    if (raw_len < 16) {
        secure_zero(raw, raw_cap);
        free(raw);
        return -1;
    }
    int pt_len = raw_len - 16;
    if ((size_t)pt_len + 1 > out_cap) {
        secure_zero(raw, raw_cap);
        free(raw);
        return -1;
    }

    uint8_t rk[240];
    aes256_expand_key(RCLONE_OBSCURE_KEY, rk);
    uint8_t counter[16];
    memcpy(counter, raw, 16);
    uint8_t ks[16];
    for (int offset = 0; offset < pt_len; offset += 16) {
        aes256_encrypt_block(rk, counter, ks);
        int chunk = pt_len - offset;
        if (chunk > 16) chunk = 16;
        for (int i = 0; i < chunk; i++) {
            out_buf[offset + i] = (char)(raw[16 + offset + i] ^ ks[i]);
        }
        for (int i = 15; i >= 0; i--) {
            if (++counter[i] != 0) break;
        }
    }
    out_buf[pt_len] = '\0';
    secure_zero(rk, sizeof(rk));
    secure_zero(ks, sizeof(ks));
    secure_zero(counter, sizeof(counter));
    secure_zero(raw, raw_cap);
    free(raw);
    return pt_len;
}

int rclone_crypt_derive_keys(
    const uint8_t *password, size_t password_len,
    const uint8_t *salt, size_t salt_len,
    uint8_t out_data_key[32],
    uint8_t out_name_key[32],
    uint8_t out_name_tweak[16]
) {
    uint8_t derived[80];
    if (password_len == 0) {
        memset(derived, 0, sizeof(derived));
    } else {
        const uint8_t *effective_salt = (salt && salt_len > 0) ? salt : RCLONE_DEFAULT_SALT;
        size_t effective_salt_len = (salt && salt_len > 0) ? salt_len : sizeof(RCLONE_DEFAULT_SALT);
        if (scrypt_derive_16384_8_1(password, password_len, effective_salt, effective_salt_len, derived, sizeof(derived)) != 0) {
            secure_zero(derived, sizeof(derived));
            return -1;
        }
    }
    memcpy(out_data_key, derived, 32);
    memcpy(out_name_key, derived + 32, 32);
    memcpy(out_name_tweak, derived + 64, 16);
    secure_zero(derived, sizeof(derived));
    return 0;
}

int rclone_crypt_encrypt_segment(
    const uint8_t name_key[32],
    const uint8_t name_tweak[16],
    const uint8_t *plaintext, size_t plaintext_len,
    int encoding_mode,
    char *out_buf, size_t out_cap
) {
    if (plaintext_len == 0) {
        if (out_cap == 0) return -1;
        out_buf[0] = '\0';
        return 0;
    }
    size_t pad = 16 - (plaintext_len % 16);
    size_t padded_len = plaintext_len + pad;
    if (padded_len > 2048) return -1;
    uint8_t padded[2048];
    uint8_t encrypted[2048];
    memcpy(padded, plaintext, plaintext_len);
    memset(padded + plaintext_len, (int)pad, pad);
    if (aes256_eme_encrypt(name_key, name_tweak, padded, padded_len, encrypted) != 0) {
        secure_zero(padded, padded_len);
        return -1;
    }
    secure_zero(padded, padded_len);
    if (encoding_mode == 1) {
        return base64url_encode_nopad(encrypted, padded_len, out_buf, out_cap);
    }
    return base32hex_encode_nopad(encrypted, padded_len, out_buf, out_cap);
}

int rclone_crypt_decrypt_segment(
    const uint8_t name_key[32],
    const uint8_t name_tweak[16],
    const char *encoded,
    int encoding_mode,
    uint8_t *out_buf, size_t out_cap
) {
    if (!encoded || !out_buf || out_cap == 0) return -1;
    if (encoded[0] == '\0') return 0;

    uint8_t decoded[2048];
    int dec_len;
    if (encoding_mode == 1) {
        dec_len = base64url_decode_nopad_strict(encoded, decoded, sizeof(decoded));
    } else {
        dec_len = base32hex_decode_nopad(encoded, decoded, sizeof(decoded));
    }
    if (dec_len <= 0 || (dec_len % 16) != 0 || (size_t)dec_len > sizeof(decoded)) {
        return -1;
    }

    uint8_t padded[2048];
    if (aes256_eme_decrypt(name_key, name_tweak, decoded, (size_t)dec_len, padded) != 0) {
        secure_zero(padded, (size_t)dec_len);
        return -1;
    }

    uint8_t pad = padded[dec_len - 1];
    if (pad == 0 || pad > 16 || (int)pad > dec_len) {
        secure_zero(padded, (size_t)dec_len);
        return -1;
    }
    for (int i = 0; i < (int)pad; i++) {
        if (padded[dec_len - 1 - i] != pad) {
            secure_zero(padded, (size_t)dec_len);
            return -1;
        }
    }

    int pt_len = dec_len - (int)pad;
    if (pt_len <= 0 || (size_t)pt_len > out_cap) {
        secure_zero(padded, (size_t)dec_len);
        return -1;
    }
    memcpy(out_buf, padded, (size_t)pt_len);
    secure_zero(padded, (size_t)dec_len);
    return pt_len;
}

int rclone_crypt_decrypt_block(
    const uint8_t data_key[32],
    const uint8_t header_nonce[24],
    uint64_t block_index,
    const uint8_t *ciphertext, size_t ct_len,
    uint8_t *out_pt
) {
    if (ct_len <= RCLONE_BLOCK_HEADER_SIZE || ct_len > RCLONE_BLOCK_SIZE) {
        return -1;
    }
    uint8_t nonce[24];
    nonce_add_u64(nonce, header_nonce, block_index);

    uint8_t subkey[32];
    hsalsa20_fix(subkey, nonce, data_key, SALSA_SIGMA);

    /* Compute Salsa20 block 0 once: bytes 0..31 are the Poly1305 one-time key,
       bytes 32..63 decrypt the first up to 32 bytes of payload. */
    uint8_t head_ks[64];
    uint8_t head_zeros[64] = {0};
    salsa20_xor(head_ks, head_zeros, 64, nonce + 16, subkey, 0);

    size_t msg_len = ct_len - RCLONE_BLOCK_HEADER_SIZE;
    uint8_t expected_tag[16];
    poly1305_mac(expected_tag, ciphertext + RCLONE_BLOCK_HEADER_SIZE, msg_len, head_ks);

    uint8_t diff = 0;
    for (int i = 0; i < 16; i++) diff |= expected_tag[i] ^ ciphertext[i];
    if (diff != 0) {
        secure_zero(subkey, sizeof(subkey));
        secure_zero(head_ks, sizeof(head_ks));
        return -1;
    }

    size_t first = msg_len < 32 ? msg_len : 32;
    for (size_t i = 0; i < first; i++) {
        out_pt[i] = ciphertext[RCLONE_BLOCK_HEADER_SIZE + i] ^ head_ks[32 + i];
    }
    if (msg_len > 32) {
        salsa20_xor(out_pt + 32, ciphertext + RCLONE_BLOCK_HEADER_SIZE + 32, msg_len - 32, nonce + 16, subkey, 1);
    }
    secure_zero(subkey, sizeof(subkey));
    secure_zero(head_ks, sizeof(head_ks));
    return 0;
}

int rclone_crypt_encrypt_block(
    const uint8_t data_key[32],
    const uint8_t header_nonce[24],
    uint64_t block_index,
    const uint8_t *plaintext, size_t pt_len,
    uint8_t *out_ct
) {
    if (!plaintext || !out_ct || pt_len == 0 || pt_len > RCLONE_BLOCK_DATA_SIZE) {
        return -1;
    }
    uint8_t nonce[24];
    nonce_add_u64(nonce, header_nonce, block_index);

    uint8_t subkey[32];
    hsalsa20_fix(subkey, nonce, data_key, SALSA_SIGMA);

    uint8_t head_ks[64];
    uint8_t head_zeros[64] = {0};
    salsa20_xor(head_ks, head_zeros, 64, nonce + 16, subkey, 0);

    uint8_t *ct_body = out_ct + RCLONE_BLOCK_HEADER_SIZE;
    size_t first = pt_len < 32 ? pt_len : 32;
    for (size_t i = 0; i < first; i++) {
        ct_body[i] = plaintext[i] ^ head_ks[32 + i];
    }
    if (pt_len > 32) {
        salsa20_xor(ct_body + 32, plaintext + 32, pt_len - 32, nonce + 16, subkey, 1);
    }
    poly1305_mac(out_ct, ct_body, pt_len, head_ks);

    secure_zero(subkey, sizeof(subkey));
    secure_zero(head_ks, sizeof(head_ks));
    return 0;
}

int64_t rclone_crypt_decrypted_size(int64_t encrypted_size) {
    if (encrypted_size < RCLONE_FILE_HEADER_SIZE) return -1;
    int64_t body = encrypted_size - RCLONE_FILE_HEADER_SIZE;
    if (body == 0) return 0;
    int64_t blocks = body / RCLONE_BLOCK_SIZE;
    int64_t residue = body % RCLONE_BLOCK_SIZE;
    if (residue == 0) {
        return blocks * RCLONE_BLOCK_DATA_SIZE;
    }
    if (residue <= RCLONE_BLOCK_HEADER_SIZE) {
        return -1;
    }
    return blocks * RCLONE_BLOCK_DATA_SIZE + (residue - RCLONE_BLOCK_HEADER_SIZE);
}

int rclone_crypt_check_magic(const uint8_t *header, size_t len) {
    static const uint8_t MAGIC[8] = { 'R', 'C', 'L', 'O', 'N', 'E', 0x00, 0x00 };
    if (!header || len < 8) return 0;
    return memcmp(header, MAGIC, 8) == 0 ? 1 : 0;
}

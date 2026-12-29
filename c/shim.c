#include "sqlite3.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
// Its WORD is not the WORD of windows.h.
#define WORD sha256_word
#include "sha256/sha256.h"
#undef WORD
#include "crypt_blowfish/crypt_blowfish.h"

// One synchronous Blood handler at a time. No borrowed memory survives a call.
// Slots 0/1 are persistent files, 2 is private memory. Recheck file identity
// on each selection so a detached directory can't keep receiving writes.
static sqlite3 *slots[3], *db;
static sqlite3_stmt *stmt;

// Shared by the legacy backfill and normal inserts. Order matters for Darwin.
static void family(sqlite3_context *ctx, int argc, sqlite3_value **argv) {
    const char *os = (const char *)sqlite3_value_text(argv[0]);
    const char *name = "other";
    if (os && (!sqlite3_strlike("%mac%", os, 0) || !sqlite3_strlike("%darwin%", os, 0))) name = "macos";
    else if (os && !sqlite3_strlike("%win%", os, 0)) name = "windows";
    else if (os && !sqlite3_strlike("%linux%", os, 0)) name = "linux";
    sqlite3_result_text(ctx, name, -1, SQLITE_STATIC);
}

static void finish(void) {
    sqlite3_finalize(stmt);
    stmt = NULL;
}

#ifdef _WIN32
#include "databases_windows.h"
#else
#include "databases.h"
#endif

// -1 unavailable, 0 cached, 1 needs schema initialization.
int icebase_select(int slot, const char *dir) {
    char path[4096] = ":memory:";
    finish();
    db = NULL;
    if (slot < 0 || slot > 2 || !dir || !*dir) return -1;
    if (slot != 2 && !database_path(slot, dir, path, sizeof path)) return -1;
    if (slots[slot]) {
        if (slot == 2 || same_file(slot, path)) {
            db = slots[slot];
            return 0;
        }
        sqlite3_close(slots[slot]);
        slots[slot] = NULL;
    }
    if (sqlite3_open_v2(path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE |
                        SQLITE_OPEN_NOFOLLOW, NULL) != SQLITE_OK ||
        (slot != 2 && !private_file(slot, path)) ||
        sqlite3_create_function(db, "icebase_os", 1, SQLITE_UTF8 | SQLITE_DETERMINISTIC,
                                NULL, family, NULL, NULL) ||
        sqlite3_busy_timeout(db, 5000)) {
        sqlite3_close(db);
        db = NULL;
        return -1;
    }
    slots[slot] = db;
    return 1;
}

void icebase_discard(void) {
    finish();
    for (int i = 0; i < 3; ++i)
        if (slots[i] == db) slots[i] = NULL;
    sqlite3_close(db);
    db = NULL;
}

// Only static SQL from Blood. All runtime values use numbered bindings.
int icebase_prepare(const char *sql) {
    finish();
    return db && !sqlite3_prepare_v2(db, sql, -1, &stmt, NULL) && stmt;
}

int icebase_bind(int index, const char *p, size_t n) {
    return stmt && n <= 524288 && index >= 1 && index <= 16 &&
        !sqlite3_bind_text(stmt, index, n ? p : "", (int)n, SQLITE_TRANSIENT);
}

// Nonnegative scalar (SELECT), changed rows (DML), or -1 on error.
long long icebase_run(int count) {
    long long result = -1;
    if (stmt && count == sqlite3_bind_parameter_count(stmt)) {
        int rc = sqlite3_step(stmt);
        if (rc == SQLITE_ROW) result = sqlite3_column_int64(stmt, 0);
        if (rc == SQLITE_DONE) result = sqlite3_changes(db);
    }
    if (sqlite3_finalize(stmt)) result = -1;
    stmt = NULL;
    return result;
}

// Empty key selects SHA-256 for grouping. Session HMAC requires a decoded key.
int icebase_digest(const unsigned char *p, size_t n, const unsigned char *key,
                   size_t k, unsigned char *out, size_t cap) {
    if (n > 131072 || cap != 32 || k > 4096) return 0;
    if (k) hmac_sha256(key, k, p, n, out);
    else {
        SHA256_CTX ctx;
        sha256_init(&ctx);
        sha256_update(&ctx, p, n);
        sha256_final(&ctx, out);
    }
    return 1;
}

void icebase_clear(unsigned char *p, size_t n) {
    if (n <= 4098) sha256_clear(p, n);
}

// Public, fixed lengths only. Volatile keeps every byte in the comparison.
int icebase_equal(const char *a, size_t n, const char *b, size_t m) {
    if (n != m || (n != 64 && n != 60)) return 0;
    volatile unsigned char diff = 0;
    for (size_t i = 0; i < n; i++) diff |= a[i] ^ b[i];
    return diff == 0;
}

// Each query row is one nonempty JSON string. Size first, then copy it.
// Zero ends the cursor, -1 signals failure. A negative count cancels.
long long icebase_next(int count) {
    int rc = stmt && count == sqlite3_bind_parameter_count(stmt) ? sqlite3_step(stmt) : SQLITE_ERROR;
    if (rc == SQLITE_ROW && sqlite3_column_text(stmt, 0)) {
        int n = sqlite3_column_bytes(stmt, 0);
        if (n > 0 && n <= 1048576) return n;
    }
    finish();
    return rc == SQLITE_DONE ? 0 : -1;
}

int icebase_copy(unsigned char *p, size_t n) {
    if (!stmt || !n || n > 1048576 || n != (size_t)sqlite3_column_bytes(stmt, 0)) return 0;
    memcpy(p, sqlite3_column_text(stmt, 0), n);
    return 1;
}

// Reject invalid settings before using them for either bcrypt or remember HMAC.
// Costs above 12 would monopolize the synchronous worker.
int icebase_verifier(const char *hash) {
    const char *alphabet = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    if (strlen(hash) != 60 || strncmp(hash, "$2", 2) || !strchr("aby", hash[2]) ||
        hash[3] != '$' || hash[6] != '$' || strspn(hash + 4, "0123456789") != 2 ||
        strspn(hash + 7, alphabet) != 53 || !strchr(".Oeu", hash[28]) ||
        !strchr(".CGKOSWaeimquy26", hash[59])) return 0;
    int cost = 10 * (hash[4] - '0') + hash[5] - '0';
    return cost >= 4 && cost <= 12;
}

// NUL-free strings from Blood. Keep the computed verifier off the heap.
int icebase_password(const char *plain, const char *hash) {
    char out[61];
    if (!*plain || strlen(plain) > 1024 || !icebase_verifier(hash)) return 0;
    int ok = _crypt_blowfish_rn(plain, hash, out, sizeof out) &&
             icebase_equal(hash, 60, out, 60);
    sha256_clear((unsigned char *)out, sizeof out);
    return ok;
}

int icebase_bcrypt(const char *plain, const char *seed, size_t n, char *out, size_t cap) {
    char salt[30];
    return n==16 && cap==61 && *plain && strlen(plain)<=72 &&
        _crypt_gensalt_blowfish_rn("$2b$",11,seed,16,salt,sizeof salt) &&
        _crypt_blowfish_rn(plain,salt,out,61);
}

#ifndef _WIN32
#include "host.h"
#include "files.h"
#include "process.h"
#include "backup.h"
#include "probe.h"
#include "compare/shadow.h"
#endif

#ifndef _WIN32
#include "maps/pack.h"
#include "maps/upload.h"
#include "maps/index.h"
#include "maps/lookup.h"
#else
int icebase_pack(const char *a,const char *b,const char *s,const char *d) { return 0; }
int icebase_upload(const char *s) { return 0; }
void icebase_cancel_upload(const char *a) {}
int icebase_chunk(const char *d,const char *a,int o,const unsigned char *b,size_t n) { return 503; }
int icebase_map_open(const char *d,const char *a,const char *b,const char *id) { return 0; }
int icebase_original(const char *c,char *out,size_t n) { return 0; }
int icebase_translate(const char *c,const char *m,int64_t l,char *out,size_t n) { return 0; }
void icebase_map_close(void) {}
#endif

#include "sqlite3.h"
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#ifdef __APPLE__
#include <CommonCrypto/CommonDigest.h>
#include <CommonCrypto/CommonHMAC.h>
#else
#include <crypt.h>
#include <openssl/hmac.h>
#include <openssl/sha.h>
#endif

// One synchronous Blood handler at a time. No borrowed memory survives a call.
// Slots 0/1 are persistent files, 2 is private memory. Recheck file identity
// on each selection so a detached directory can't keep receiving writes.
static sqlite3 *slots[3], *db;
static struct stat identity[3];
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

int icebase_available(const char *dir) {
    struct stat st;
    return !stat(dir, &st) && S_ISDIR(st.st_mode);
}

// -1 unavailable, 0 cached, 1 needs schema initialization.
int icebase_select(int slot, const char *dir) {
    struct stat st;
    finish();
    db = NULL;
    if (slot < 0 || slot > 2 || !dir || !*dir) return -1;
    char parent[PATH_MAX], path[PATH_MAX] = ":memory:";
    if (slot != 2) {
        // Resolve directory aliases but never follow a database symlink.
        if (!realpath(dir, parent)) return -1;
        const char *file = slot ? "release-metrics.sqlite3" : "icebase.sqlite3";
        int n = snprintf(path, sizeof path, "%s/%s", parent, file);
        if (n < 0 || (size_t)n >= sizeof path) return -1;
    }
    if (slots[slot]) {
        if (slot == 2 || (!lstat(path, &st) && st.st_dev == identity[slot].st_dev &&
            st.st_ino == identity[slot].st_ino && (st.st_mode & 0777) == 0600)) {
            db = slots[slot];
            return 0;
        }
        sqlite3_close(slots[slot]);
        slots[slot] = NULL;
    }
    umask(0077);
    if (sqlite3_open_v2(path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE |
                        SQLITE_OPEN_NOFOLLOW, NULL) != SQLITE_OK ||
        (slot != 2 && (chmod(path, 0600) || lstat(path, &identity[slot]))) ||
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
    if (!n || n > 131072 || cap != 32 || k > 4096 || (k && k < 32)) return 0;
#ifdef __APPLE__
    if (k) CCHmac(kCCHmacAlgSHA256, key, k, p, n, out);
    else CC_SHA256(p, (CC_LONG)n, out);
    return 1;
#else
    if (k) return HMAC(EVP_sha256(), key, (int)k, p, n, out, NULL) != NULL;
    return SHA256(p, n, out) != NULL;
#endif
}

// macOS crypt lacks bcrypt. Reject unsupported formats and crypt error markers.
int icebase_password(const char *plain, const char *hash) {
#ifdef __linux__
    if (strlen(plain) > 1024 || strlen(hash) != 60 || strncmp(hash, "$2", 2) ||
        !strchr("aby", hash[2]) || hash[3] != '$') return 0;
    const char *value = crypt(plain, hash);
    if (!value || strlen(value) != 60) return 0;
    unsigned char different = 0;
    for (int i = 0; i < 60; ++i) different |= hash[i] ^ value[i];
    return different == 0;
#else
    return 0;
#endif
}

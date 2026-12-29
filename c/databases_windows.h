// Windows runs `icebase run` and `icebase serve`. Installing, comparing and backups are for Linux
// and macOS: the program says so, and these stand in for them.
#define WIN32_LEAN_AND_MEAN
#include <windows.h>

int icebase_available(const char *dir) {
    wchar_t wide[4096];
    if (!MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, dir, -1, wide, 4096)) return 0;
    DWORD found = GetFileAttributesW(wide);
    return found != INVALID_FILE_ATTRIBUTES && (found & FILE_ATTRIBUTE_DIRECTORY);
}

// SQLite keeps its files open without sharing deletion, so Windows itself stops anyone from
// replacing them. That is what the identity check is for elsewhere.
static int database_path(int slot, const char *dir, char *path, size_t cap) {
    int n = snprintf(path, cap, "%s/%s", dir, slot ? "release-metrics.sqlite3" : "icebase.sqlite3");
    return n > 0 && (size_t)n < cap && icebase_available(dir);
}
static int same_file(int slot, const char *path) { return 1; }
static int private_file(int slot, const char *path) { return 1; }

int icebase_system(void) { return 2; }
int icebase_shadow(const char *a, const char *b, const char *c, const char *d, int mode) { return 2; }
int icebase_read_settings(void) { return 0; }
int icebase_health(int slot) { return 0; }
int icebase_backup(const char *dest) { return 0; }
int icebase_ready(int port) { return 0; }
int icebase_probe(int port, const char *body, size_t n) { return 0; }
int icebase_owned(const char *path) { return 1; }
int icebase_root(const char *path, int lock) { return 0; }
int icebase_inspect(const char *path, int op, unsigned char *out, size_t cap) { return -1; }
int icebase_change(const char *path, int mode, int replace, const char *text, size_t len) { return 0; }
int icebase_complete(int commit) { return 0; }
int icebase_empty_dir(const char *path) { return 0; }
int icebase_action(int id) { return 0; }
int icebase_input(int hide, const char *prompt, size_t n, char *out, size_t cap) { return -1; }

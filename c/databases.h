// The database files on Linux and macOS.
#include <limits.h>
#include <sys/stat.h>
#include <unistd.h>

static struct stat identity[3];

int icebase_system(void) {
#ifdef __linux__
    return 0;
#else
    return 1;
#endif
}

int icebase_available(const char *dir) {
    struct stat st;
    return !stat(dir, &st) && S_ISDIR(st.st_mode);
}

// Resolves directory aliases but never follows a database symlink.
static int database_path(int slot, const char *dir, char *path, size_t cap) {
    char parent[PATH_MAX];
    umask(0077);
    if (!realpath(dir, parent)) return 0;
    int n = snprintf(path, cap, "%s/%s", parent, slot ? "release-metrics.sqlite3" : "icebase.sqlite3");
    return n > 0 && (size_t)n < cap;
}

static int same_file(int slot, const char *path) {
    struct stat st;
    return !lstat(path, &st) && st.st_dev == identity[slot].st_dev && st.st_ino == identity[slot].st_ino &&
        (st.st_mode & 0777) == 0600;
}

static int private_file(int slot, const char *path) {
    return !chmod(path, 0600) && !lstat(path, &identity[slot]);
}

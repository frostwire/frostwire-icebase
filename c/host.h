// CLI only. All paths are relative to a pinned root. No borrowed buffers retained.
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static int root_fd = -1, testing;

static int directory(int base, const char *path) {
    char buf[PATH_MAX], *rest = buf, *part;
    if (strlen(path) >= sizeof buf) return -1;
    strcpy(buf, path);
    int fd = dup(base);
    while (fd >= 0 && (part = strsep(&rest, "/"))) {
        if (!*part || !strcmp(part, ".")) continue;
        int next = !strcmp(part, "..") ? -1 :
            openat(fd, part, O_RDONLY|O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
        close(fd);
        fd = next;
    }
    return fd;
}

static int parent_fd(int base, const char *path, char *name) {
    char buf[PATH_MAX];
    if (strlen(path) >= sizeof buf) return -1;
    strcpy(buf, path);
    char *last = strrchr(buf, '/');
    if (last) *last++ = 0;
    strcpy(name, last ? last : buf);
    if (!*name || !strcmp(name, ".") || !strcmp(name, "..")) return -1;
    return directory(base, last ? buf : "");
}

static int write_all(int fd, const void *data, size_t n) {
    const char *p = data;
    while (n) {
        ssize_t k = write(fd, p, n);
        if (k <= 0) return 0;
        p += k;
        n -= k;
    }
    return 1;
}

#ifdef __linux__
#include <sys/syscall.h>
#endif

// Atomic no-clobber publication, including when two backup writers race.
static int publish(int d, const char *tmp, const char *name) {
#ifdef __APPLE__
    return !renameatx_np(d,tmp,d,name,RENAME_EXCL);
#else
    return !syscall(SYS_renameat2,d,tmp,d,name,1 /* RENAME_NOREPLACE */);
#endif
}

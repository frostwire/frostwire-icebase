#include <sys/file.h>
#include <sys/statvfs.h>
#ifdef __APPLE__
#include <mach-o/dyld.h>
#endif

// Keep descriptors to parents and old inodes until the service has started.
struct change {
    int dir, folder, existed;
    char name[NAME_MAX+1], old[64];
};
static struct change changes[40];
static int used;

// Whether every folder on the way to a file, and the file, are root's or this account's.
int icebase_owned(const char *path) {
    char part[PATH_MAX];
    size_t n = strlen(path);
    struct stat st;
    if (!n || n >= sizeof part || stat(*path=='/' ? "/" : ".",&st)) return 0;
    for (size_t i = 1; ; i++) {
        if (st.st_uid && st.st_uid != geteuid()) return 0;
        if (i > n) return 1;
        while (i < n && path[i] != '/') i++;
        memcpy(part,path,i);
        part[i] = 0;
        if (lstat(part,&st)) return 0;
    }
}

int icebase_root(const char *path, int lock) {
    testing = *path != 0;
    int base = open("/", O_RDONLY|O_DIRECTORY|O_CLOEXEC);
    if (testing && (*path != '/' || !strcmp(path,"/"))) return 0;
    root_fd = directory(base, path);
    struct stat a, b;
    if (root_fd < 0 || fstat(base,&a) || fstat(root_fd,&b) ||
        (testing && a.st_dev == b.st_dev && a.st_ino == b.st_ino)) return 0;
    close(base);
    umask(0077);
    return !lock || ((testing || !geteuid()) && !flock(root_fd, LOCK_EX|LOCK_NB));
}

static int executable(void) {
#ifdef __APPLE__
    char path[PATH_MAX];
    uint32_t size = sizeof path;
    return _NSGetExecutablePath(path,&size) ? -1 : open(path,O_RDONLY|O_NOFOLLOW);
#else
    return open("/proc/self/exe",O_RDONLY);
#endif
}

static int regular(int dir, const char *name, struct stat *st) {
    int fd = openat(dir,name,O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC);
    if (fd >= 0 && !fstat(fd,st) && S_ISREG(st->st_mode) && st->st_nlink == 1) return fd;
    if (fd >= 0) close(fd);
    return -1;
}

// Missing 0, directory 1, ordinary file 2, unsafe -1. Other operations
// return a bounded byte count or -1. Private inputs must be owned by us.
int icebase_inspect(const char *path, int op, unsigned char *out, size_t cap) {
    char name[PATH_MAX];
    struct stat st;
    errno = 0;
    int dir = parent_fd(root_fd,path,name);
    if (dir < 0) return errno == ENOENT && !op ? 0 : -1;
    int result = -1;
    if (!op) {
        if (fstatat(dir,name,&st,AT_SYMLINK_NOFOLLOW)) result = errno == ENOENT ? 0 : -1;
        else if (S_ISDIR(st.st_mode)) result = 1;
        else if (S_ISREG(st.st_mode) && st.st_nlink == 1) result = 2;
    } else if (op == 4) {
        struct statvfs v;
        int fd = directory(dir,name);
        if (fd >= 0) {
            result = !fstatvfs(fd,&v) && v.f_frsize && v.f_bavail > 67108864 / v.f_frsize;
            close(fd);
        }
    } else {
        int fd = op == 5 ? executable() : regular(dir,name,&st);
        if (fd >= 0) {
            if ((op == 3 || op == 5) && cap == 32) {
                SHA256_CTX ctx;
                unsigned char buf[16384];
                ssize_t n;
                sha256_init(&ctx);
                while ((n = read(fd,buf,sizeof buf)) > 0) sha256_update(&ctx,buf,n);
                if (!n) { sha256_final(&ctx,out); result = 32; }
            } else if (cap == 65537 && st.st_size <= 65536 &&
                       (op == 1 || (st.st_uid == geteuid() && (st.st_mode & 07777) == 0600))) {
                ssize_t n = read(fd,out,cap);
                if (n == st.st_size) result = (int)n;
            }
            close(fd);
        }
    }
    close(dir);
    return result;
}

static int copy_self(int fd) {
    int src = executable();
    if (src < 0) return 0;
    char buf[16384];
    ssize_t n;
    while ((n = read(src,buf,sizeof buf)) > 0 && write_all(fd,buf,n)) {}
    close(src);
    return !n;
}

static void temp_name(char *buf) {
    unsigned char bytes[16];
    sqlite3_randomness(sizeof bytes,bytes);
    strcpy(buf,".icebase-");
    for (int i=0;i<16;i++) sprintf(buf+9+2*i,"%02x",bytes[i]);
}

// Modes 0 remove, 1/2 mkdir, 3 public text, 4 private text, 5 self.
// Never replace an unexpected destination. Directory entries are pinned.
int icebase_change(const char *path, int mode, int replace, const char *text, size_t len) {
    if (used >= 40 || len > 65536 || mode < 0 || mode > 5) return 0;
    struct change *c = changes+used;
    char name[PATH_MAX], tmp[64];
    int d = parent_fd(root_fd,path,name);
    if (d < 0) return 0;
    c->dir = d;
    struct stat parent;
    if (strlen(name)>NAME_MAX || fstat(d,&parent)) goto fail;
    // Purge may unlink data in the service-owned directory. New files
    // must be staged in directories only the administrator can change.
    if (mode && (parent.st_uid!=geteuid() || (parent.st_mode & 0022))) goto fail;
    strcpy(c->name,name);
    c->folder = mode == 1 || mode == 2;
    c->existed = replace;
    if (c->folder) {
        if (mkdirat(d,name,0700)) goto fail;
        used++;
        int fd = directory(d,name);
        if (fd < 0) return 0;
        int ok = !fchmod(fd,mode == 1 ? 0755 : 0700);
        close(fd);
        return ok && !fsync(d);
    }
    temp_name(c->old);
    if (replace) {
        struct stat st;
        if (fstatat(d,name,&st,AT_SYMLINK_NOFOLLOW) || !S_ISREG(st.st_mode) ||
            st.st_nlink != 1 || linkat(d,name,d,c->old,0)) goto fail;
    }
    int ok = 0;
    if (!mode) ok = replace && !unlinkat(d,name,0);
    else {
        temp_name(tmp);
        int fd = openat(d,tmp,O_WRONLY|O_CREAT|O_EXCL|O_NOFOLLOW,0600);
        if (fd >= 0) {
            ok = (mode == 5 ? copy_self(fd) : write_all(fd,text,len)) &&
                 !fchmod(fd,mode == 5 ? 0755 : mode == 3 ? 0644 : 0600) && !fsync(fd);
            if (close(fd)) ok = 0;
            if (ok) ok = replace ? !renameat(d,tmp,d,name) : publish(d,tmp,name);
            if (!ok) unlinkat(d,tmp,0);
        }
    }
    if (ok) { used++; return !fsync(d); }
    if (replace) unlinkat(d,c->old,0);
fail:
    close(d);
    return 0;
}

int icebase_complete(int commit) {
    int ok = 1;
    while (used) {
        struct change *c = changes + --used;
        if (c->existed) {
            if (commit ? unlinkat(c->dir,c->old,0) : renameat(c->dir,c->old,c->dir,c->name)) ok = 0;
        } else if (!commit && unlinkat(c->dir,c->name,c->folder ? AT_REMOVEDIR : 0)) ok = 0;
        if (fsync(c->dir)) ok = 0;
        close(c->dir);
    }
    return ok;
}

int icebase_empty_dir(const char *path) {
    char name[PATH_MAX];
    int d = parent_fd(root_fd,path,name);
    if (d < 0) return 0;
    int ok = !unlinkat(d,name,AT_REMOVEDIR) && !fsync(d);
    close(d);
    return ok;
}

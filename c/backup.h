// The service opens databases lazily. A missing one has an empty snapshot.
// Keep both read transactions open until both backup handles have finished.
static const char *database_names[] = {"icebase.sqlite3","release-metrics.sqlite3"};

static int open_source(int dir, int i, sqlite3 **db) {
    struct stat st;
    const char *name = database_names[i];
    if (fstatat(dir,name,&st,AT_SYMLINK_NOFOLLOW)) {
        if (errno != ENOENT) return 0;
        name = ":memory:";
    } else if (!S_ISREG(st.st_mode) || st.st_nlink != 1) return 0;
    return !fchdir(dir) && !sqlite3_open_v2(name,db,SQLITE_OPEN_READONLY|SQLITE_OPEN_NOFOLLOW,NULL)
        && !sqlite3_busy_timeout(*db,5000)
        && !sqlite3_exec(*db,"PRAGMA trusted_schema=OFF; PRAGMA temp_store=MEMORY; BEGIN; SELECT count(*) FROM sqlite_schema",NULL,NULL,NULL);
}

// Doctor uses the same read-only, rooted source as quick_check. Blood closes
// the snapshot with icebase_discard before sending the rollback probe.
int icebase_read_settings(void) {
    int dir = directory(root_fd,"var/lib/icebase");
    if (dir<0) return 0;
    sqlite3 *src = NULL;
    int ok = open_source(dir,0,&src);
    close(dir);
    if (!ok) { sqlite3_close(src); return 0; }
    db = src;
    return 1;
}

int icebase_health(int i) {
    if (i<0 || i>1) return 0;
    int dir = directory(root_fd,"var/lib/icebase");
    if (dir<0) return 0;
    sqlite3 *src = NULL;
    sqlite3_stmt *q = NULL;
    int ok = open_source(dir,i,&src) && !sqlite3_prepare_v2(src,"PRAGMA quick_check(1)",-1,&q,NULL)
        && sqlite3_step(q)==SQLITE_ROW && sqlite3_column_text(q,0)
        && !strcmp((const char *)sqlite3_column_text(q,0),"ok");
    sqlite3_finalize(q);
    sqlite3_close(src);
    close(dir);
    return ok;
}

static int snapshot(sqlite3 *src, const char *name) {
    sqlite3 *dst = NULL;
    int ok = !sqlite3_open_v2(name,&dst,SQLITE_OPEN_READWRITE|SQLITE_OPEN_CREATE|SQLITE_OPEN_NOFOLLOW,NULL);
    if (ok) {
        sqlite3_backup *b = sqlite3_backup_init(dst,"main",src,"main");
        ok = b && sqlite3_backup_step(b,-1)==SQLITE_DONE;
        if (sqlite3_backup_finish(b)) ok = 0;
    }
    return !sqlite3_close(dst) && ok;
}

// Two fixed ustar members. Reject sizes that do not fit the octal field.
static int member(int out, int dir, const char *name) {
    struct stat st;
    int fd = regular(dir,name,&st);
    if (fd<0) return 0;
    unsigned char h[512]={0}, buf[32768];
    char *p=(char *)h;
    strcpy(p,name);
    strcpy(p+100,"0000600");
    strcpy(p+108,"0000000");
    strcpy(p+116,"0000000");
    int ok = snprintf(p+124,12,"%011llo",(unsigned long long)st.st_size)==11;
    strcpy(p+136,"00000000000");
    memset(p+148,' ',8);
    p[156]='0';
    strcpy(p+257,"ustar");
    memcpy(p+263,"00",2);
    unsigned sum=0;
    for (int i=0;i<512;i++) sum+=h[i];
    snprintf(p+148,7,"%06o",sum);
    ok = ok && write_all(out,h,512);
    off_t left=st.st_size;
    while (ok && left>0) {
        ssize_t n=read(fd,buf,sizeof buf);
        ok=n>0 && n<=left && write_all(out,buf,n);
        if (ok) left-=n;
    }
    close(fd);
    return ok && !(st.st_size%512);
}

int icebase_backup(const char *dest) {
    int cwd=open(".",O_RDONLY|O_DIRECTORY);
    char name[PATH_MAX],tmp[64];
    int d=parent_fd(testing || *dest=='/' ? root_fd : cwd,dest,name);
    int data=directory(root_fd,"var/lib/icebase");
    struct stat st;
    if (d<0 || data<0 || !fstatat(d,name,&st,AT_SYMLINK_NOFOLLOW) || errno!=ENOENT) return 0;
    temp_name(tmp);
    if (fstat(d,&st) || (st.st_uid!=geteuid() && st.st_uid!=0) ||
        ((st.st_mode & 0022) && !(st.st_mode & S_ISVTX)) || mkdirat(d,tmp,0700)) return 0;
    int work=directory(d,tmp);
    sqlite3 *src[2]={NULL,NULL};
    int ok=work>=0 && open_source(data,0,&src[0]) && open_source(data,1,&src[1]) && !fchdir(work);
    for (int i=0;ok && i<2;i++) ok=snapshot(src[i],database_names[i]);
    for (int i=0;i<2;i++) sqlite3_close(src[i]);
    char archive[64];
    temp_name(archive);
    int out=openat(d,archive,O_CREAT|O_EXCL|O_WRONLY|O_NOFOLLOW,0600);
    unsigned char end[1024]={0};
    ok=ok && out>=0 && member(out,work,database_names[0]) && member(out,work,database_names[1])
        && write_all(out,end,sizeof end) && !fsync(out);
    if (out>=0 && close(out)) ok=0;
    if (ok) ok=publish(d,archive,name);
    if (!ok && out>=0) unlinkat(d,archive,0);
    for (int i=0;i<2;i++) unlinkat(work,database_names[i],0);
    fchdir(cwd);
    close(work);
    unlinkat(d,tmp,AT_REMOVEDIR);
    if (fsync(d)) ok=0;
    close(data);
    close(cwd);
    close(d);
    return ok;
}

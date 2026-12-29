// Only this process creates SQLite files. Never open an uploaded database.
// A single bounded staging slot, replaced on the next upload or error.
struct incoming_map {
    sqlite3 *sql;
    sqlite3_stmt *insert,*classes;
    SHA256_CTX sha;
    unsigned char h[MAP_HEAD];
    unsigned offset,count,depth;
    size_t len;
    char path[4096],dest[4096],line[MAP_LINE],cls[201],owner[201],method[161];
    int lo,hi,synthetic;
};
static struct incoming_map incoming;

static int map_path(char *path,const char *dir,const char *app,const char *build,const char *id) {
    if (!map_word(app,32,MAP_WORD "-") || !map_word(build,32,MAP_WORD ".-+") ||
        strlen(id)!=64 || strspn(id,MAP_HEX)!=64) return 0;
    // A digest also distinguishes builds differing only by case on macOS.
    char key[140],hex[65];
    unsigned char hash[32];
    int n=snprintf(key,sizeof key,"%s|%s|%s",app,build,id);
    if (!*dir || n<0 || n>=(int)sizeof key || !icebase_digest((unsigned char *)key,n,NULL,0,hash,32)) return 0;
    map_hex(hash,hex);
    n=snprintf(path,4096,"%s/map-%s.sqlite3",dir,hex);
    return n>0 && n<4096;
}

static void map_clear(struct incoming_map *m) {
    sqlite3_finalize(m->insert);
    sqlite3_finalize(m->classes);
    sqlite3_close(m->sql);
    if (m->path[0]) unlink(m->path);
    memset(m,0,sizeof *m);
}

void icebase_cancel_upload(const char *app) {
    if (incoming.sql && !strcmp((const char *)incoming.h+56,app)) map_clear(&incoming);
}

static int map_start(struct incoming_map *m,const char *dir,const char *app,const unsigned char *h) {
    map_clear(m);
    if (!*dir || memcmp(h+32,"IBMAP1\0",8) || !map_get(h+40) || map_get(h+40)>MAP_MAX/6 ||
        map_get(h+44)!=56 || map_get(h+48)!=MAP_HEAD || map_get(h+52)<=MAP_HEAD ||
        map_get(h+52)>MAP_MAX || h[88] || h[121] || h[186] || h[219] ||
        strcmp(app,(const char *)h+56) || !map_word((const char *)h+187,32,MAP_WORD ".-") ||
        !map_path(m->dest,dir,app,(const char *)h+89,(const char *)h+122)) return 400;
    // Reject nonzero padding, including bytes hidden after an embedded NUL.
    const unsigned start[]={56,89,122,187,256};
    for (int i=0;i<4;i++) {
        size_t end=start[i]+strlen((const char *)h+start[i]);
        for (size_t j=end;j<start[i+1];j++) if (h[j]) return 400;
    }
    char tmp[4096];
    if (snprintf(tmp,sizeof tmp,"%s/.upload-XXXXXX",dir)>=4096) return 400;
    int fd=mkstemp(tmp);
    if (fd<0) return 503;
    close(fd);
    strcpy(m->path,tmp);
    memcpy(m->h,h,MAP_HEAD);
    sha256_init(&m->sha);
    int ready=!sqlite3_open_v2(tmp,&m->sql,SQLITE_OPEN_READWRITE|SQLITE_OPEN_NOFOLLOW,NULL) &&
        !sqlite3_exec(m->sql,"PRAGMA journal_mode=OFF; PRAGMA cache_size=-2048; PRAGMA max_page_count=131072; BEGIN;"
            "CREATE TABLE meta(digest TEXT);"
            "CREATE TABLE classes(c TEXT PRIMARY KEY,owner TEXT) WITHOUT ROWID;"
            "CREATE TABLE frames(c TEXT,m TEXT,n INTEGER,lo INTEGER,hi INTEGER,a INTEGER,b INTEGER,"
            "mode TEXT,owner TEXT,name TEXT,synth INTEGER,PRIMARY KEY(c,m,n)) WITHOUT ROWID",NULL,NULL,NULL) &&
        !sqlite3_prepare_v2(m->sql,"INSERT INTO classes VALUES(?,?)",-1,&m->classes,NULL) &&
        !sqlite3_prepare_v2(m->sql,"INSERT INTO frames VALUES(?,?,?,?,?,?,?,?,?,?,?)",-1,&m->insert,NULL);
    return ready?0:503;
}

static int map_record(struct incoming_map *m) {
    char *s=m->line,*v[10];
    int n=0;
    while (s && n<10) v[n++]=strsep(&s," ");
    if (s || ++m->count>map_get(m->h+40)) return 0;
    if (n==4 && !strcmp(v[0],"C") && map_symbol(v[1],0) && map_symbol(v[2],0) &&
        map_num(v[3],&m->synthetic) && m->synthetic<=1) {
        strcpy(m->cls,v[1]);
        strcpy(m->owner,v[2]);
        m->depth=0;
        sqlite3_stmt *q=m->classes;
        return !sqlite3_bind_text(q,1,m->cls,-1,SQLITE_TRANSIENT) &&
            !sqlite3_bind_text(q,2,m->owner,-1,SQLITE_TRANSIENT) &&
            sqlite3_step(q)==SQLITE_DONE && !sqlite3_reset(q);
    }
    int lo,hi,a,b,synth;
    if (n!=10 || strcmp(v[0],"M") || !*m->cls || !map_symbol(v[1],1) ||
        !map_num(v[2],&lo) || !map_num(v[3],&hi) || lo>hi ||
        !map_num(v[4],&a) || !map_num(v[5],&b) || a>b ||
        !map_word(v[6],1,"NRI") || !map_symbol(v[7],0) || !map_symbol(v[8],1) ||
        !map_num(v[9],&synth) || synth>MAP_OUTLINE) return 0;
    if (*v[6]=='I') {
        if (!m->depth || ++m->depth>16 || lo!=m->lo || hi!=m->hi || strcmp(m->method,v[1])) return 0;
    } else {
        m->lo=lo; m->hi=hi; m->depth=1;
        strcpy(m->method,v[1]);
    }
    sqlite3_stmt *q=m->insert;
    return !sqlite3_bind_text(q,1,m->cls,-1,SQLITE_TRANSIENT) &&
        !sqlite3_bind_text(q,2,v[1],-1,SQLITE_TRANSIENT) && !sqlite3_bind_int(q,3,m->count) &&
        !sqlite3_bind_int(q,4,lo) && !sqlite3_bind_int(q,5,hi) && !sqlite3_bind_int(q,6,a) &&
        !sqlite3_bind_int(q,7,b) && !sqlite3_bind_text(q,8,v[6],-1,SQLITE_TRANSIENT) &&
        !sqlite3_bind_text(q,9,!strcmp(v[7],"-")?m->owner:v[7],-1,SQLITE_TRANSIENT) &&
        !sqlite3_bind_text(q,10,v[8],-1,SQLITE_TRANSIENT) && !sqlite3_bind_int(q,11,synth?synth:m->synthetic) &&
        sqlite3_step(q)==SQLITE_DONE && !sqlite3_reset(q);
}

static int map_queries(sqlite3 *symbols,sqlite3_stmt **classes,sqlite3_stmt **lookup) {
    return !sqlite3_prepare_v2(symbols,"SELECT owner FROM classes WHERE c=?",-1,classes,NULL) &&
        !sqlite3_prepare_v2(symbols,"SELECT lo,hi,a,b,mode,owner,name,synth FROM frames "
            "WHERE c=? AND m=? ORDER BY n LIMIT 4097",-1,lookup,NULL);
}

static int map_install(struct incoming_map *m) {
    unsigned char sum[32];
    char hex[65];
    sha256_final(&m->sha,sum);
    if (m->len || m->count!=map_get(m->h+40) || memcmp(sum,m->h,32)) return 400;
    map_hex(sum,hex);
    sqlite3_stmt *meta=NULL;
    int saved=!sqlite3_prepare_v2(m->sql,"INSERT INTO meta VALUES(?)",-1,&meta,NULL) &&
        !sqlite3_bind_text(meta,1,hex,64,SQLITE_TRANSIENT) && sqlite3_step(meta)==SQLITE_DONE;
    sqlite3_finalize(meta);
    if (!saved || sqlite3_exec(m->sql,"COMMIT",NULL,NULL,NULL)) return 503;
    if (!link(m->path,m->dest)) return 201;
    if (errno!=EEXIST) return 503;
    struct stat st;
    if (lstat(m->dest,&st) || !S_ISREG(st.st_mode)) return 503;
    sqlite3 *old=NULL;
    sqlite3_stmt *q=NULL,*classes=NULL,*lookup=NULL;
    int usable=!sqlite3_open_v2(m->dest,&old,SQLITE_OPEN_READONLY|SQLITE_OPEN_NOFOLLOW,NULL) &&
        map_queries(old,&classes,&lookup);
    int status=503;
    if (usable && !sqlite3_prepare_v2(old,"SELECT digest FROM meta",-1,&q,NULL) &&
        sqlite3_step(q)==SQLITE_ROW) {
        const unsigned char *digest=sqlite3_column_text(q,0);
        status=digest && sqlite3_column_bytes(q,0)==64 && !memcmp(digest,hex,64)?201:409;
    }
    int rc=sqlite3_errcode(old);
    sqlite3_finalize(q);
    sqlite3_finalize(classes);
    sqlite3_finalize(lookup);
    sqlite3_close(old);
    // Replace obsolete or damaged indexes atomically. Keep a working map
    // on conflicts and on transient errors such as SQLITE_BUSY.
    if (!usable && (rc==SQLITE_ERROR || rc==SQLITE_NOTADB || rc==SQLITE_CORRUPT))
        return rename(m->path,m->dest)?503:201;
    return status;
}

int icebase_chunk(const char *dir,const char *app,int offset,const unsigned char *data,size_t n) {
    struct incoming_map *m=&incoming;
    int status=400;
    if (!n || n>MAP_CHUNK || offset<0) return 400;
    if (!offset) {
        if (n<MAP_HEAD) goto done;
        int started=map_start(m,dir,app,data);
        if (started) { status=started; goto done; }
    } else if (!m->sql || (unsigned)offset!=m->offset || strcmp((char *)m->h+56,app)) return 409;
    if (n!=MAP_CHUNK && n!=map_get(m->h+52)-m->offset) goto done;
    if (n>map_get(m->h+52)-m->offset) goto done;
    size_t skip=offset?0:32;
    sha256_update(&m->sha,data+skip,n-skip);
    for (size_t i=offset?0:MAP_HEAD;i<n;i++) {
        if (data[i]=='\n') {
            m->line[m->len]=0;
            if (!map_record(m)) {
                int rc=sqlite3_errcode(m->sql);
                if (rc!=SQLITE_OK && rc!=SQLITE_CONSTRAINT) status=503;
                goto done;
            }
            m->len=0;
        } else {
            if (data[i]<32 || data[i]>126 || m->len>=MAP_LINE-1) goto done;
            m->line[m->len++]=(char)data[i];
        }
    }
    m->offset+=(unsigned)n;
    if (m->offset<map_get(m->h+52)) return 202;
    status=map_install(m);
done:
    map_clear(m);
    return status;
}

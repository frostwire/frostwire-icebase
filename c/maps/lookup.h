static sqlite3 *symbols;
static sqlite3_stmt *lookup,*classes;

void icebase_map_close(void) {
    sqlite3_finalize(classes);
    classes=NULL;
    sqlite3_finalize(lookup);
    sqlite3_close(symbols);
    lookup=NULL;
    symbols=NULL;
}

int icebase_map_open(const char *dir,const char *app,const char *build,const char *id) {
    char path[4096];
    if (map_path(path,dir,app,build,id) &&
        !sqlite3_open_v2(path,&symbols,SQLITE_OPEN_READONLY|SQLITE_OPEN_NOFOLLOW,NULL) &&
        map_queries(symbols,&classes,&lookup)) return 1;
    icebase_map_close();
    return 0;
}

// Negative means the class is outside this map. Zero means lookup failed.
int icebase_original(const char *cls,char *out,size_t cap) {
    if (!classes || sqlite3_reset(classes) ||
        sqlite3_bind_text(classes,1,cls,-1,SQLITE_TRANSIENT)) return 0;
    int rc=sqlite3_step(classes);
    if (rc==SQLITE_DONE) return -1;
    if (rc!=SQLITE_ROW) return 0;
    const unsigned char *owner=sqlite3_column_text(classes,0);
    int n=sqlite3_column_bytes(classes,0);
    if (!owner || n<=0 || (size_t)n>cap) return 0;
    memcpy(out,owner,n);
    return n;
}

// Return exactly one chain. Distinct matching ranges and overloads are
// ambiguous. Symbols use the restricted alphabet checked at import.
int icebase_translate(const char *cls,const char *method,int64_t line,char *out,size_t cap) {
    sqlite3_stmt *q=lookup;
    int known=icebase_original(cls,out,cap);
    if (known<=0) return known;
    if (!q || sqlite3_reset(q) ||
        sqlite3_bind_text(q,1,cls,-1,SQLITE_TRANSIENT) ||
        sqlite3_bind_text(q,2,method,-1,SQLITE_TRANSIENT)) return 0;
    int rc,count=0,depth=0;
    size_t len=0;
    while ((rc=sqlite3_step(q))==SQLITE_ROW) {
        if (++count>4096 || line>2147483647) return 0;
        int lo=sqlite3_column_int(q,0),hi=sqlite3_column_int(q,1);
        if ((lo || hi) && (line<lo || line>hi)) continue;
        int a=sqlite3_column_int(q,2),b=sqlite3_column_int(q,3);
        const unsigned char *mode=sqlite3_column_text(q,4);
        if (!mode || (depth && *mode!='I') || ++depth>16) return 0;
        int64_t source=*mode=='N'?line:a;
        if (b>a) {
            if (line<lo || line-lo>b-a) return 0;
            source+=line-lo;
        }
        int n=snprintf(out+len,cap-len,"%s{\"class\":\"%s\",\"method\":\"%s\",\"line\":%lld%s}",
            len?",":"[",sqlite3_column_text(q,5),sqlite3_column_text(q,6),(long long)source,
            sqlite3_column_int(q,7)==MAP_OUTLINE?",\"synthesized\":true,\"outline\":true":
            sqlite3_column_int(q,7)?",\"synthesized\":true":"");
        if (n<0 || (size_t)n>=cap-len) return 0;
        len+=n;
    }
    // R8 can omit unchanged methods with no positions. The owner is
    // still in out. Reserve -1 for absent classes and 0 for failures.
    if (rc!=SQLITE_DONE) return 0;
    if (!count) return -1-known;
    if (!len || len>=cap) return 0;
    out[len++]=']';
    return (int)len;
}

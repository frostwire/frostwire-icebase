// IBMAP1. Digest of bytes [32,end), magic, four little-endian words
// (record count, metadata offset, records offset, file size), metadata
// (NUL-padded app, build, full map id and compiler version), then records.
// Records have no pointers. One class sets the context for following methods.
#define MAP_HEAD 256
#define MAP_MAX (128u*1024*1024)
#define MAP_CHUNK (120u*1024)
#define MAP_LINE 1024
#define MAP_HEX "0123456789abcdef"
#define MAP_WORD "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_"

static unsigned map_get(const unsigned char *p) {
    return p[0] | (unsigned)p[1]<<8 | (unsigned)p[2]<<16 | (unsigned)p[3]<<24;
}
static void map_put(unsigned char *p,unsigned n) {
    for (int i=0;i<4;i++) p[i]=(unsigned char)(n>>(8*i));
}
static void map_hex(const unsigned char *bytes,char *hex) {
    for (int i=0;i<32;i++) {
        hex[2*i]=MAP_HEX[bytes[i]>>4];
        hex[2*i+1]=MAP_HEX[bytes[i]&15];
    }
    hex[64]=0;
}
static int map_word(const char *s,size_t max,const char *allowed) {
    return *s && strlen(s)<=max && !s[strspn(s,allowed)];
}
static int map_symbol(const char *s,int method) {
    if (method && (!strcmp(s,"<init>") || !strcmp(s,"<clinit>"))) return 1;
    return map_word(s,method?160:200,method?MAP_WORD "$-":MAP_WORD "$.-");
}
static int map_num(const char *s,int *out) {
    if (!s || !map_word(s,10,"0123456789")) return 0;
    long long n=atoll(s);
    if (n>2147483647) return 0;
    *out=(int)n;
    return 1;
}

// The final method field distinguishes outlines from other synthetic frames.
enum { MAP_SYNTHETIC=1, MAP_OUTLINE=2 };

struct packer {
    unsigned char h[MAP_HEAD];
    unsigned count;
    size_t skipped;
    char owner[201], pending[MAP_LINE];
    int synthetic, header, compiler, format;
};

static int map_emit(struct packer *p,FILE *out) {
    if (!p->pending[0]) return 1;
    if (fprintf(out,"%s %d\n",p->pending,p->synthetic)<0 || ftell(out)>MAP_MAX) return 0;
    p->pending[0]=p->synthetic=0;
    p->count++;
    return 1;
}

static int map_prefix(const char *s,const char *prefix) {
    return !strncmp(s,prefix,strlen(prefix));
}

static int map_comment(struct packer *p,const char *s) {
    if (map_prefix(s,"compiler: ")) {
        if (p->header || strcmp(s+10,"R8")) return 0;
        p->compiler=1;
    } else if (map_prefix(s,"compiler_version: ")) {
        if (p->header || !map_word(s+18,32,MAP_WORD ".-")) return 0;
        strcpy((char *)p->h+187,s+18);
    } else if (map_prefix(s,"pg_map_id: ")) {
        if (p->header || strlen(s+11)!=64 || strspn(s+11,MAP_HEX)!=64) return 0;
        strcpy((char *)p->h+122,s+11);
    } else if (map_prefix(s,"pg_map_hash: ")) {
        if (p->header || !map_prefix(s+13,"SHA-256 ") || !p->h[122] ||
            strcmp(s+21,(char *)p->h+122)) return 0;
        p->header=1;
    } else if (*s=='{') {
        if (!strcmp(s,"{\"id\":\"com.android.tools.r8.mapping\",\"version\":\"2.2\"}")) p->format=1;
        else if (!strcmp(s,"{\"id\":\"com.android.tools.r8.outline\"}")) p->synthetic=MAP_OUTLINE;
        else if (!strcmp(s,"{\"id\":\"com.android.tools.r8.synthesized\"}") ||
                 map_prefix(s,"{\"id\":\"com.android.tools.r8.outlineCallsite\",")) {
            if (!p->synthetic) p->synthetic=MAP_SYNTHETIC;
        }
        else if (!map_prefix(s,"{\"id\":\"sourceFile\",") &&
                 !map_prefix(s,"{\"id\":\"com.android.tools.r8.residualsignature\",") &&
                 !map_prefix(s,"{\"id\":\"com.android.tools.r8.rewriteFrame\",")) p->skipped++;
    }
    return 1;
}

static int map_line(struct packer *p,FILE *out,char *line) {
    char *s=line+strspn(line," \t");
    if (!*s) return 1;
    if (*s=='#') return map_comment(p,s+1+strspn(s+1," \t"));
    if (!p->header || !map_emit(p,out)) return 0;
    p->synthetic=0;
    char *to=strstr(s," -> ");
    if (!to || !to[4]) return 0;
    *to=0;
    to+=4;
    if (s==line) {
        char *colon=to+strlen(to)-1;
        if (*colon!=':') return 0;
        *colon=0;
        if (!map_symbol(s,0) || !map_symbol(to,0)) return 0;
        strcpy(p->owner,s);
        snprintf(p->pending,MAP_LINE,"C %s %s",to,s);
        return 1;
    }
    if (!*p->owner) return 0;
    char *open=strchr(s,'(');
    if (!open) return strchr(s,' ')!=NULL; // field
    char *pos=strchr(open,')');
    if (!pos || !map_symbol(to,1)) return 0;
    *open=0;
    pos++;
    int lo=0,hi=0,from=0,last=0;
    if (*s>='0' && *s<='9') {
        if (!map_num(strsep(&s,":"),&lo) || !s || !map_num(strsep(&s,":"),&hi) || !s || hi<lo) return 0;
    }
    char *method=strrchr(s,' ');
    if (!method) return 0;
    method++;
    char *dot=strrchr(method,'.'),*owner="-";
    if (dot) { *dot=0; owner=method; method=dot+1; }
    if (!map_symbol(owner,0) || !map_symbol(method,1)) return 0;
    // A single original position continues the preceding inline chain.
    char mode='N';
    if (*pos) {
        if (*pos++!=':' || !map_num(strsep(&pos,":"),&from)) return 0;
        mode=pos?'R':'I';
        last=from;
        if (pos && (!map_num(pos,&last) || last<from)) return 0;
    }
    snprintf(p->pending,MAP_LINE,"M %s %d %d %d %d %c %s %s",to,lo,hi,from,last,mode,owner,method);
    return 1;
}

static int map_pack(FILE *in,FILE *out,const char *app,const char *build) {
    struct packer p={0};
    strcpy((char *)p.h+32,"IBMAP1");
    strcpy((char *)p.h+56,app);
    strcpy((char *)p.h+89,build);
    if (fwrite(p.h,1,MAP_HEAD,out)!=MAP_HEAD) return 0;
    char line[65538],hex[65];
    unsigned char digest[32];
    SHA256_CTX sha;
    sha256_init(&sha);
    while (fgets(line,sizeof line,in)) {
        size_t n=strlen(line);
        if (!n || line[n-1]!='\n' || n>65536) return 0;
        if (p.header) sha256_update(&sha,(unsigned char *)line,n);
        line[strcspn(line,"\r\n")]=0;
        if (!map_line(&p,out,line)) return 0;
    }
    sha256_final(&sha,digest);
    map_hex(digest,hex);
    if (ferror(in) || !p.compiler || !p.format || !p.h[187] || strcmp(hex,(char *)p.h+122) ||
        !map_emit(&p,out) || !p.count) return 0;
    long size=ftell(out);
    if (size<MAP_HEAD || size>MAP_MAX) return 0;
    map_put(p.h+40,p.count);
    map_put(p.h+44,56);
    map_put(p.h+48,MAP_HEAD);
    map_put(p.h+52,(unsigned)size);
    sha256_init(&sha);
    sha256_update(&sha,p.h+32,MAP_HEAD-32);
    if (fseek(out,MAP_HEAD,SEEK_SET)) return 0;
    size_t n;
    while ((n=fread(line,1,sizeof line,out))) sha256_update(&sha,(unsigned char *)line,n);
    sha256_final(&sha,p.h);
    if (p.skipped) fprintf(stderr,"icebase: skipped %zu unknown metadata lines\n",p.skipped);
    return !ferror(out) && !fseek(out,0,SEEK_SET) && fwrite(p.h,1,MAP_HEAD,out)==MAP_HEAD;
}

int icebase_pack(const char *app,const char *build,const char *src,const char *dest) {
    if (!map_word(app,32,MAP_WORD "-") || !map_word(build,32,MAP_WORD ".-+")) return 0;
    if (!strcmp(src,dest)) return 0;
    FILE *in=fopen(src,"rb");
    if (!in) return 0;
    char tmp[4096];
    int ok=0;
    if (snprintf(tmp,sizeof tmp,"%s.XXXXXX",dest)<(int)sizeof tmp) {
        int fd=mkstemp(tmp);
        if (fd>=0) {
            FILE *out=fdopen(fd,"w+b");
            if (out) {
                ok=map_pack(in,out,app,build);
                if (fclose(out) || (ok && rename(tmp,dest))) ok=0;
            } else close(fd);
            if (!ok) unlink(tmp);
        }
    }
    fclose(in);
    return ok;
}

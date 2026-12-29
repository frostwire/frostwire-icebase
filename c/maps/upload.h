// Use the system curl already used by the installer. Headers go through
// stdin so the bearer never appears in process arguments. No redirects.
static int map_post(const char *url,const char *token,const char *app,unsigned off,
                    const unsigned char *data,size_t n,int last) {
    FILE *body=tmpfile(),*result=tmpfile();
    int ok=0,headers[2]={-1,-1};
    char text[512];
    int len=snprintf(text,sizeof text,"Authorization: Bearer %s\nX-Map-App: %s\nX-Map-Offset: %u\n",token,app,off);
    if (!body || !result || fwrite(data,1,n,body)!=n || fseek(body,0,SEEK_SET) ||
        len<0 || len>=(int)sizeof text || pipe(headers) || write(headers[1],text,len)!=len) goto done;
    close(headers[1]);
    headers[1]=-1;
    pid_t pid=fork();
    if (pid<0) goto done;
    if (!pid) {
        if (dup2(headers[0],0)<0 || dup2(fileno(result),1)<0 || dup2(fileno(body),3)<0 ||
            fcntl(3,F_SETFD,0)<0) _exit(126);
        unsetenv("ICEBASE_MAP_TOKEN");
        execlp("curl","curl","-q","-gsS","--max-time","30","-H","@-","-H","Content-Type: application/octet-stream",
            "--data-binary","@/dev/fd/3","-o","/dev/null","-w","%{http_code}","--",url,(char *)NULL);
        _exit(127);
    }
    int status;
    while (waitpid(pid,&status,0)<0) if (errno!=EINTR) goto done;
    char code[4]={0};
    ok=WIFEXITED(status) && !WEXITSTATUS(status) && !fseek(result,0,SEEK_SET) &&
        fread(code,1,3,result)==3;
    if (ok) ok=!strcmp(code,"503")?503:!strcmp(code,last?"201":"202");
done:
    if (body) fclose(body);
    if (headers[0]>=0) close(headers[0]);
    if (headers[1]>=0) close(headers[1]);
    if (result) fclose(result);
    return ok;
}

int icebase_upload(const char *source) {
    const char *token=getenv("ICEBASE_MAP_TOKEN"),*base=getenv("ICEBASE_URL");
    char url[2048];
    if (!token || strlen(token)<32 || !map_word(token,256,MAP_WORD ".~+/=-") || !base ||
        (strncmp(base,"https://",8) && (strncmp(base,"http://127.0.0.1:",17) ||
         !map_word(base+17,5,"0123456789"))) ||
        !map_word(strstr(base,"://")+3,1900,MAP_WORD ".-:")) return 0;
    snprintf(url,sizeof url,"%s/private/map",base);
    FILE *in=fopen(source,"rb");
    if (!in) return 0;
    unsigned char buf[MAP_CHUNK];
    char app[33];
    unsigned off=0;
    int ok=0;
    if (fseek(in,0,SEEK_END)) goto done;
    long size=ftell(in);
    if (size<=MAP_HEAD || size>MAP_MAX || fseek(in,0,SEEK_SET)) goto done;
    while (off<size) {
        size_t n=fread(buf,1,sizeof buf,in);
        if (!n || n>(unsigned)size-off) goto done;
        if (!off) {
            if (n<MAP_HEAD || buf[88] || map_get(buf+52)!=size) goto done;
            memcpy(app,buf+56,33);
            if (!map_word(app,32,MAP_WORD "-")) goto done;
        }
        int status=map_post(url,token,app,off,buf,n,off+n==(unsigned)size);
        if (status!=1) { ok=status; goto done; }
        off+=(unsigned)n;
    }
    ok=1;
done:
    fclose(in);
    return ok;
}

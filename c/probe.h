#include <arpa/inet.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <signal.h>

static int local_connection(int port) {
    if (port<1 || port>65535) return -1;
    int fd=socket(AF_INET,SOCK_STREAM,0);
    if (fd<0) return -1;
    signal(SIGPIPE,SIG_IGN);
    struct timeval timeout={5,0};
    struct sockaddr_in addr={.sin_family=AF_INET,.sin_port=htons(port),.sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    int ok=!setsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&timeout,sizeof timeout)
        && !setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&timeout,sizeof timeout)
        && !connect(fd,(struct sockaddr *)&addr,sizeof addr);
    if (!ok) { close(fd); return -1; }
    return fd;
}

// Type=exec reports success before the new process binds its socket. Another program
// may hold the port, so the answer has to be ours: reports are posted, never fetched.
int icebase_ready(int port) {
    if (testing) return 1;
    const char *ask="GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
    for (int i=0;i<40;i++) {
        usleep(100000);
        int fd=local_connection(port);
        if (fd<0) continue;
        char buf[14]={0};
        int ok=write_all(fd,ask,strlen(ask)) && read(fd,buf,13)==13 && !strncmp(buf,"HTTP/1.1 405 ",13);
        close(fd);
        if (ok) return 1;
    }
    return 0;
}

// One loopback request. No redirect, external address, or unbounded reply.
int icebase_probe(int port, const char *body, size_t n) {
    if (!n || n>2048) return 0;
    int fd=local_connection(port);
    if (fd<0) return 0;
    char buf[4096];
    int len=snprintf(buf,sizeof buf,"POST / HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/vnd.icebase.probe+json\r\nX-Icebase-Probe: rollback\r\nConnection: close\r\nContent-Length: %zu\r\n\r\n",n);
    int ok=len>0 && len<sizeof buf && write_all(fd,buf,len) && write_all(fd,body,n);
    size_t used=0;
    for (int i=0; ok && used<sizeof buf-1 && i<16; i++) {
        ssize_t got=read(fd,buf+used,sizeof buf-used-1);
        if (got<=0) break;
        used+=got;
        buf[used]=0;
        if (strstr(buf,"\r\n\r\nicebase-rolled-back")) break;
    }
    close(fd);
    return used && !strncmp(buf,"HTTP/1.1 200 ",13) && strstr(buf,"\r\n\r\nicebase-rolled-back");
}

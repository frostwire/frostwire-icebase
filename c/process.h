#include <pwd.h>
#include <termios.h>
#include <sys/wait.h>

// No shell, inherited credentials or caller-controlled arguments. In tests
// only the first PATH entry is eligible and must be the fake root's bin.
static const char *const actions[][12] = {
    {"useradd","--system","--user-group","--home-dir","/var/lib/icebase","--no-create-home","--shell","/usr/sbin/nologin","icebase"},
    {"userdel","icebase"},
    {"chown","-h","icebase:icebase","var/lib/icebase"},
    {"systemctl","daemon-reload"},
    {"systemctl","enable","icebase.service"},
    {"systemctl","start","icebase.service"},
    {"systemctl","restart","icebase.service"},
    {"systemctl","stop","icebase.service"},
    {"systemctl","disable","icebase.service"},
    {"systemctl","is-active","--quiet","icebase.service"},
    {"nginx","-t"},
    {"systemctl","reload","nginx"},
    {"systemctl","is-enabled","--quiet","icebase.service"}
};

static int program(char *path,const char *cmd) {
    if (testing) {
        const char *p = getenv("PATH");
        size_t n = p ? strcspn(p,":") : 0;
        struct stat a,b;
        if (!n || n > PATH_MAX-32 || *p != '/') return 0;
        snprintf(path,PATH_MAX,"%.*s",(int)n,p);
        if (lstat(path,&a) || fstatat(root_fd,"bin",&b,AT_SYMLINK_NOFOLLOW) ||
            !S_ISDIR(b.st_mode) || a.st_dev != b.st_dev || a.st_ino != b.st_ino) return 0;
        strcat(path,"/");
        strcat(path,cmd);
        return !lstat(path,&a) && S_ISREG(a.st_mode) && !access(path,X_OK);
    }
    snprintf(path,PATH_MAX,"/usr/sbin/%s",cmd);
    if (!access(path,X_OK)) return 1;
    snprintf(path,PATH_MAX,"/usr/bin/%s",cmd);
    return !access(path,X_OK);
}

int icebase_action(int id) {
    char path[PATH_MAX];
    if (id == 13) return program(path,"nginx");
    if (id == 14) return testing ? !faccessat(root_fd,"account",F_OK,0) : getpwnam("icebase") != NULL;
    if (id == 15) return isatty(0);
    if (id < 0 || (size_t)id >= sizeof actions / sizeof *actions || !program(path,actions[id][0])) return 0;
    pid_t pid = fork();
    if (pid < 0) return 0;
    if (!pid) {
        int null = open("/dev/null",O_RDWR);
        if (null < 0 || fchdir(root_fd)) _exit(126);
        for (int i=0;i<3;i++) if (dup2(null,i)<0) _exit(126);
        char *env[] = {"PATH=/usr/sbin:/usr/bin:/sbin:/bin","LANG=C",NULL};
        execve(path,(char *const *)actions[id],env);
        _exit(127);
    }
    int status;
    while (waitpid(pid,&status,0)<0) if (errno != EINTR) return 0;
    return WIFEXITED(status) && !WEXITSTATUS(status);
}

int icebase_input(int hide, const char *prompt, size_t n_prompt, char *out, size_t cap) {
    struct termios old,t;
    if (n_prompt > 256 || cap != 4096 || tcgetattr(0,&old)) return -1;
    t = old;
    t.c_lflag &= ~ECHO;
    if (hide && tcsetattr(0,TCSANOW,&t)) return -1;
    // Switch off echo before the password prompt becomes visible.
    ssize_t n = write_all(1,prompt,n_prompt) ? read(0,out,cap) : -1;
    if (hide) {
        tcsetattr(0,TCSANOW,&old);
        write_all(1,"\n",1);
    }
    return n>0 && out[n-1]=='\n' && !memchr(out,0,n) ? (int)n-1 : -1;
}

int icebase_bcrypt(const char *plain, const char *seed, size_t n, char *out, size_t cap) {
    char salt[30];
    return n==16 && cap==61 && *plain && strlen(plain)<=72 &&
        _crypt_gensalt_blowfish_rn("$2b$",11,seed,16,salt,sizeof salt) &&
        _crypt_blowfish_rn(plain,salt,out,61);
}

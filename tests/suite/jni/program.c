// needs: libc.so program
// A program of its own, not a library: what an app starts with ProcessBuilder.
typedef unsigned long u64;
long read(int, void *, u64), write(int, const void *, u64);
int snprintf(char *, u64, const char *, ...), strcmp(const char *, const char *), usleep(unsigned), pthread_create(long *, void *, void *(*)(void *), void *), pthread_join(long, void **), printf(const char *, ...);
char *getcwd(char *, u64), *getenv(const char *);
void *malloc(u64), free(void *), abort(void), __libc_init(void *, void *, int (*)(int, char **, char **), void *);
static void *half(void *x) { long n = 0; for (long i = 0; i < 1000000; i++) n += i ^ (long)x; return (void *)n; }
int timerfd_create(int, int), timerfd_settime(int, int, const long *, long *), raise(int), pclose(void *); void *popen(const char *, const char *), (*signal(int, void (*)(int)))(int); char *fgets(char *, int, void *);
static volatile int rang; static void bell(int s) { rang = s; }
// ---- one that starts others ----
int fork(void), vfork(void), pipe(int *), pipe2(int *, int), dup2(int, int), close(int), execve(const char *, char *const *, char *const *), waitpid(int, int *, int), kill(int, int), access(const char *, int), chdir(const char *), getpid(void); void _exit(int); int *__errno(void); int system(const char *); u64 strlen(const char *);
#define OK(x) do { k++; if (!(x)) return k; } while (0)
static int number = 7;
/// 0, or which step went wrong. `me`: this program, `lib`: another library of the app
static int parent(char *me, char *lib, char **e) {
    int k = 0, to[2], from[2], err[2], st = -1, pid; char b[300]; char *v[] = { me, "copy", 0 }, *none[] = { "nihil", 0 }, *sleep[] = { me, "sleep", 0 }; long n, all = 0;
    OK(access(lib, 0) == 0); OK(waitpid(-1, &st, 0) == -1 && *__errno() == 10);
    // what goes in comes back, each bit turned; this side keeps its files and its variables
    OK(pipe(to) == 0 && pipe(from) == 0); int mark = 11;
    pid = fork(); if (pid == 0) { mark = 12; int me = getpid(); dup2(to[0], 0); dup2(from[1], 1); close(to[0]); close(to[1]); close(from[0]); close(from[1]); chdir("/"); if (me == 4321) _exit(9); execve(v[0], v, e); _exit(1); }
    OK(pid > 0 && pid != getpid() && mark == 11); close(to[0]); close(from[1]); OK(write(to[1], "abc", 3) == 3); OK(waitpid(pid, &st, 1) == 0); close(to[1]);
    while ((n = read(from[0], b + all, 100)) > 0) all += n; close(from[0]); OK(all == 3 && b[0] == ('a' ^ 1) && b[2] == ('c' ^ 1)); OK(waitpid(pid, &st, 0) == pid && st == 0); OK(getcwd(b, 200) && b[1]);
    // what is not there says so through a pipe that exec would have closed
    OK(pipe2(err, 02000000) == 0); pid = vfork(); if (pid == 0) { execve(none[0], none, e); int x = *__errno(); write(err[1], &x, 4); _exit(127); }
    close(err[1]); OK(read(err[0], &st, 4) == 4 && st == 2); close(err[0]); OK(waitpid(-1, &st, 0) == pid && st == 127 << 8);
    pid = fork(); if (pid == 0) _exit(3); OK(waitpid(pid, &st, 0) == pid && st == 3 << 8); OK(waitpid(pid, &st, 0) == -1);
    // one that would go on for ever
    OK(pipe(from) == 0); pid = fork(); if (pid == 0) { dup2(from[1], 1); execve(sleep[0], sleep, e); _exit(1); } close(from[1]); OK(read(from[0], b, 1) == 1); OK(kill(pid, 0) == 0 && kill(pid, 15) == 0); OK(waitpid(pid, &st, 0) == pid && st == 15); close(from[0]);
    OK(system("exit 5") == 5 << 8); snprintf(b, 300, "echo from cangkang | %s copy | %s copy", me, me); OK(system(b) == 0);
    return number == 7 ? 0 : 99;
}
static int run(int n, char **a, char **e) {
    if (n > 2 && !strcmp(a[1], "parent")) return parent(a[0], a[2], e);
    if (n > 1 && !strcmp(a[1], "copy")) { char *b = malloc(70000); long k, all = 0; while ((k = read(0, b, 70000)) > 0) { for (long i = 0; i < k; i++) b[i] ^= 1; for (long o = 0; o < k;) o += write(1, b + o, k - o); all += k; } free(b); char s[40]; write(2, s, snprintf(s, 40, "%ld", all)); return 0; }
    if (n > 1 && !strcmp(a[1], "fall")) abort();
    if (n > 1 && !strcmp(a[1], "sleep")) { write(1, "x", 1); for (;;) usleep(100000); }
    // nothing is held back in it, a timer that is read wakes it up, and it can start itself
    if (n > 1 && !strcmp(a[1], "lagi")) {
        signal(10, bell); raise(10); if (rang != 10) return 1;
        int f = timerfd_create(1, 0); long at[4] = { 0, 0, 0, 5000000 }, k = 0; timerfd_settime(f, 0, at, 0); if (read(f, &k, 8) != 8 || k != 1) return 2;
        char s[300]; snprintf(s, 300, "%s x", a[0]); void *p = popen(s, "r"); if (!p || !fgets(s, 300, p) || s[0] != '2' || s[2] != 'x') return 3; return pclose(p) == 42 << 8 ? 5 : 4;
    }
    // much on the error output, whoever reads that
    if (n > 1 && !strcmp(a[1], "ribut")) { char b[1000]; for (int i = 0; i < 1000; i++) b[i] = 'e'; for (int i = 0; i < 400; i++) write(2, b, 1000); write(1, "sudah", 5); return 7; }
    long t[2]; void *r[2]; for (long i = 0; i < 2; i++) pthread_create(t + i, 0, half, (void *)i); for (int i = 0; i < 2; i++) pthread_join(t[i], r + i);
    char d[200]; printf("%d", n); for (int i = 1; i < n; i++) printf("[%s]", a[i]); printf(" %s %s %ld\n", getcwd(d, 200), getenv("TINYDROID_NAME"), (long)r[0] - (long)r[1]);
    return 42;
}
__attribute__((naked)) void _start(void) { __asm__("mov x0, sp\n b begin"); }
__attribute__((used)) void begin(void *args) { static void *none[4]; static struct { void *a, *b, *c; } s = { none, none, none }; __libc_init(args, 0, run, &s); }

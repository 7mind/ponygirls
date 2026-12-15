/* Chronicle's static musl image: the answers of dlsym that the JDK's secure directory streams depend on.
 *
 * The JDK's libnio (UnixNativeDispatcher.c, Java_sun_nio_fs_UnixNativeDispatcher_init) sets SUPPORTS_OPENAT, without
 * which Files.newDirectoryStream never returns a SecureDirectoryStream, only when dlsym(RTLD_DEFAULT, ...) finds
 * openat64, fstatat64, unlinkat, renameat and fdopendir. A statically linked musl executable answers no dlsym, so the
 * capability is never set there, although musl's libc.a, which is linked into the image, has every one of them.
 *
 * The image is linked with -Wl,--wrap=dlsym: every undefined reference to dlsym (the JDK's static libraries, the
 * image's own code) resolves to __wrap_dlsym below, and __real_dlsym is musl's own dlsym. This object answers those
 * five names, for RTLD_DEFAULT only, with the functions of the statically linked libc, and gives every other lookup
 * (another name, another handle, a null name) to musl unchanged: in a static musl executable, not found, with musl's
 * own dlerror text. Not answered on purpose: statx (UnixNativeDispatcher: it would change how every stat is made) and
 * copy_file_range (FileDispatcherImpl, LinuxNativeDispatcher: it would change how files are copied). The build of the
 * image fails when the audited libnio looks up any other default-handle name (nix/pkg/chronicle/native-streams.nix).
 *
 * musl has no LFS64 names (since 1.2.4); on x86_64 its openat and fstatat ARE the 64-bit functions: off_t is 64 bits
 * and struct stat is the kernel's 144-byte struct stat, the layout the JDK's object reads (checked below). */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h> /* renameat */
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#if !defined(__x86_64__) || !defined(__linux__)
#error "static_dlsym.c: only x86_64 Linux musl is audited"
#endif

/* What copy_stat_attributes in UnixNativeDispatcher.o of the audited Graal's musl libnio.a reads after fstatat: the
 * offset and the width of each member it loads. */
#define MEMBER(m, offset, width) \
    _Static_assert(offsetof(struct stat, m) == (offset) && sizeof(((struct stat *)0)->m) == (width), #m)
_Static_assert(sizeof(off_t) == 8, "64-bit off_t");
_Static_assert(sizeof(struct stat) == 144, "x86_64 struct stat");
MEMBER(st_dev, 0x0, 8);
MEMBER(st_ino, 0x8, 8);
MEMBER(st_nlink, 0x10, 8);
MEMBER(st_mode, 0x18, 4);
MEMBER(st_uid, 0x1c, 4);
MEMBER(st_gid, 0x20, 4);
MEMBER(st_rdev, 0x28, 8);
MEMBER(st_size, 0x30, 8);
MEMBER(st_atim, 0x48, 16);
MEMBER(st_mtim, 0x58, 16);
MEMBER(st_ctim, 0x68, 16);
_Static_assert(offsetof(struct timespec, tv_sec) == 0 && sizeof(((struct timespec *)0)->tv_sec) == 8, "tv_sec");
_Static_assert(offsetof(struct timespec, tv_nsec) == 8 && sizeof(((struct timespec *)0)->tv_nsec) == 8, "tv_nsec");
#undef MEMBER

/* The JDK's own types of these pointers (UnixNativeDispatcher.c); initialising each with the libc function fails the
 * compilation when the prototypes disagree. openat stays variadic: the JDK calls it as int (*)(int, const char *, int,
 * ...) with the mode as the fourth argument. */
typedef int jdk_openat_func(int, const char *, int, ...);
typedef int jdk_fstatat_func(int, const char *, struct stat *, int);
typedef int jdk_unlinkat_func(int, const char *, int);
typedef int jdk_renameat_func(int, const char *, int, const char *);
typedef DIR *jdk_fdopendir_func(int);

void *__real_dlsym(void *restrict handle, const char *restrict name);
void *__wrap_dlsym(void *restrict handle, const char *restrict name);

static void *function(void (*f)(void)) {
    return (void *)(uintptr_t)f;
}

void *__wrap_dlsym(void *restrict handle, const char *restrict name) {
    if (handle == RTLD_DEFAULT && name != NULL) {
        static jdk_openat_func *const open_at = openat;
        static jdk_fstatat_func *const fstat_at = fstatat;
        static jdk_unlinkat_func *const unlink_at = unlinkat;
        static jdk_renameat_func *const rename_at = renameat;
        static jdk_fdopendir_func *const fd_opendir = fdopendir;
        if (strcmp(name, "openat64") == 0) return function((void (*)(void))open_at);
        if (strcmp(name, "fstatat64") == 0) return function((void (*)(void))fstat_at);
        if (strcmp(name, "unlinkat") == 0) return function((void (*)(void))unlink_at);
        if (strcmp(name, "renameat") == 0) return function((void (*)(void))rename_at);
        if (strcmp(name, "fdopendir") == 0) return function((void (*)(void))fd_opendir);
    }
    return __real_dlsym(handle, name);
}

/* The self-test of static_dlsym.c, run by its build (nix/pkg/chronicle/static-dlsym.nix): a static musl program
 * linked with the object and -Wl,--wrap=dlsym, as Chronicle's image is linked. It gets each answered function through
 * dlsym(RTLD_DEFAULT, name) under the type the JDK calls it with and uses it for real in a fresh directory below the
 * working directory; it shows that every other lookup gives exactly musl's own answer. Any failure ends the program
 * with status 1, which fails the build.
 *
 * jdk_unix_constants.h is written by the build from the audited JDK's sun.nio.fs.UnixConstants (the values the Java
 * side passes to these functions and compares their errors with): each one that musl defines must have musl's value. */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "jdk_unix_constants.h"

typedef int jdk_openat_func(int, const char *, int, ...);
typedef int jdk_fstatat_func(int, const char *, struct stat *, int);
typedef int jdk_unlinkat_func(int, const char *, int);
typedef int jdk_renameat_func(int, const char *, int, const char *);
typedef DIR *jdk_fdopendir_func(int);

void *__real_dlsym(void *restrict handle, const char *restrict name);

static int failures;

static void check(int holds, const char *what) {
    printf("%s: %s\n", holds ? "ok" : "FAILED", what);
    if (!holds) failures++;
}

static void *answered(const char *name) {
    void *f = dlsym(RTLD_DEFAULT, name);
    if (f == NULL) {
        printf("FAILED: dlsym(RTLD_DEFAULT, %s) found nothing\n", name);
        exit(1);
    }
    return f;
}

/* The lookup through the object and musl's own lookup of the same handle and name: both find nothing, with the same
 * dlerror text. */
static void passed_to_musl(void *handle, const char *name, const char *what) {
    void *wrapped = dlsym(handle, name);
    const char *e = dlerror();
    char wrapped_error[256];
    snprintf(wrapped_error, sizeof wrapped_error, "%s", e == NULL ? "" : e);
    void *real = __real_dlsym(handle, name);
    e = dlerror();
    check(wrapped == NULL && real == NULL && e != NULL && strcmp(wrapped_error, e) == 0, what);
}

static int same_time(struct timespec a, struct timespec b) {
    return a.tv_sec == b.tv_sec && a.tv_nsec == b.tv_nsec;
}

/* A descriptor of its own (a duplicate would share the read position of the directory with dir). */
static int listed(jdk_fdopendir_func *fd_opendir, int dir, const char *name) {
    int fd = openat(dir, ".", O_RDONLY | O_DIRECTORY);
    if (fd < 0) return 0;
    DIR *d = fd_opendir(fd);
    if (d == NULL) {
        close(fd);
        return 0;
    }
    int found = 0;
    for (struct dirent *e = readdir(d); e != NULL; e = readdir(d))
        if (strcmp(e->d_name, name) == 0) found = 1;
    closedir(d);
    return found;
}

int main(void) {
    jdk_openat_func *open_at = (jdk_openat_func *)answered("openat64");
    jdk_fstatat_func *fstat_at = (jdk_fstatat_func *)answered("fstatat64");
    jdk_unlinkat_func *unlink_at = (jdk_unlinkat_func *)answered("unlinkat");
    jdk_renameat_func *rename_at = (jdk_renameat_func *)answered("renameat");
    jdk_fdopendir_func *fd_opendir = (jdk_fdopendir_func *)answered("fdopendir");

    umask(022);
    char template[] = "static-dlsym-test.XXXXXX";
    if (mkdtemp(template) == NULL) {
        perror("mkdtemp");
        return 1;
    }
    int top = open(template, O_RDONLY | O_DIRECTORY);
    if (top < 0 || mkdirat(top, "held", 0700) != 0 || symlinkat("entry", top, "link") != 0) {
        perror("fixture");
        return 1;
    }
    int held = openat(top, "held", O_RDONLY | O_DIRECTORY | O_NOFOLLOW);

    /* openat64: an exclusive creation with a mode, as UnixChannelFactory asks for one. */
    int fd = open_at(top, "entry", O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0640);
    check(fd >= 0 && write(fd, "chronicle", 9) == 9, "openat64 creates entry exclusively");
    check(open_at(top, "entry", O_WRONLY | O_CREAT | O_EXCL, 0640) < 0 && errno == EEXIST,
          "openat64 refuses an existing entry with EEXIST");
    check(open_at(top, "link", O_RDONLY | O_NOFOLLOW) < 0 && errno == ELOOP,
          "openat64 with O_NOFOLLOW refuses a symbolic link with ELOOP");

    /* fstatat64: every field the JDK reads, against fstat of the same open file. */
    struct stat named, opened;
    check(fstat_at(top, "entry", &named, AT_SYMLINK_NOFOLLOW) == 0 && fstat(fd, &opened) == 0, "fstatat64 and fstat");
    check(named.st_dev == opened.st_dev && named.st_ino == opened.st_ino, "same device and inode");
    check(named.st_mode == opened.st_mode && named.st_mode == (S_IFREG | 0640), "same mode, the one created");
    check(named.st_nlink == opened.st_nlink && named.st_nlink == 1, "same link count");
    check(named.st_uid == opened.st_uid && named.st_uid == geteuid(), "same owner, this process");
    check(named.st_gid == opened.st_gid && named.st_rdev == opened.st_rdev, "same group and rdev");
    check(named.st_size == opened.st_size && named.st_size == 9, "same size, the bytes written");
    check(same_time(named.st_atim, opened.st_atim) && same_time(named.st_mtim, opened.st_mtim)
              && same_time(named.st_ctim, opened.st_ctim),
          "same access, modification and change times");
    struct stat symbolic;
    check(fstat_at(top, "link", &symbolic, AT_SYMLINK_NOFOLLOW) == 0 && S_ISLNK(symbolic.st_mode),
          "fstatat64 with AT_SYMLINK_NOFOLLOW reads the link itself");
    close(fd);

    /* fdopendir: the directory listed through the stream it gives to readdir. */
    check(listed(fd_opendir, top, "entry") && listed(fd_opendir, top, "held"), "fdopendir lists the directory");
    int file = openat(top, "entry", O_RDONLY);
    errno = 0;
    check(fd_opendir(file) == NULL && errno == ENOTDIR, "fdopendir refuses a regular file with ENOTDIR");
    close(file);

    /* renameat: from one held directory into another. */
    check(rename_at(top, "entry", held, "moved") == 0, "renameat moves entry between held directories");
    struct stat moved;
    check(fstat_at(held, "moved", &moved, AT_SYMLINK_NOFOLLOW) == 0 && moved.st_ino == named.st_ino,
          "the moved file is the created one");
    check(fstat_at(top, "entry", &moved, AT_SYMLINK_NOFOLLOW) != 0 && errno == ENOENT, "the old name is gone");

    /* unlinkat: a file, then a directory. */
    check(unlink_at(held, "moved", 0) == 0 && fstat_at(held, "moved", &moved, AT_SYMLINK_NOFOLLOW) != 0
              && errno == ENOENT,
          "unlinkat deletes a file");
    close(held);
    check(unlink_at(top, "held", AT_REMOVEDIR) == 0 && fstat_at(top, "held", &moved, AT_SYMLINK_NOFOLLOW) != 0
              && errno == ENOENT,
          "unlinkat with AT_REMOVEDIR deletes a directory");
    unlink_at(top, "link", 0);
    close(top);
    check(rmdir(template) == 0, "nothing else was left in the directory");

    /* Everything the object does not answer is musl's. */
    passed_to_musl(RTLD_DEFAULT, "statx", "a name the object does not answer is not found");
    passed_to_musl(RTLD_DEFAULT, NULL, "a null name is musl's");
    passed_to_musl(RTLD_NEXT, "openat64", "an answered name through RTLD_NEXT is musl's");
    passed_to_musl((void *)&failures, "fstatat64", "an answered name through another handle is musl's");

    return failures == 0 ? 0 : 1;
}

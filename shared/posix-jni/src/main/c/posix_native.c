#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include "manure_storage_PosixNative.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/magic.h>
#include <linux/fs.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/socket.h>
#include <sys/sysmacros.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>

#ifndef __linux__
#error "Manure POSIX bridge requires Linux"
#endif
_Static_assert(sizeof(off_t) >= 8, "64-bit offsets required");
_Static_assert(sizeof(jlong) >= sizeof(ino_t), "inode identity must fit jlong");
_Static_assert(sizeof(jlong) >= sizeof(dev_t), "device identity must fit jlong");

#define JNI_METHOD(name) Java_manure_storage_PosixNative_##name
#define UNUSED_SELF (void)self

/* No cached JNI references or mutable C registry. Never replace a pending JVM exception. */
static void failure(JNIEnv *env, int error, const char *operation) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass cls = (*env)->FindClass(env, "manure/storage/NativeFailure");
    if (cls == NULL) return;
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>", "(ILjava/lang/String;)V");
    if (ctor != NULL) {
        jstring label = (*env)->NewStringUTF(env, operation); /* constant ASCII only */
        if (label != NULL) {
            jobject ex = (*env)->NewObject(env, cls, ctor, (jint)error, label);
            if (ex != NULL) {
                (void)(*env)->Throw(env, (jthrowable)ex);
                (*env)->DeleteLocalRef(env, ex);
            }
            (*env)->DeleteLocalRef(env, label);
        }
    }
    (*env)->DeleteLocalRef(env, cls);
}

static void *allocate(JNIEnv *env, size_t size) {
    void *p = malloc(size == 0 ? 1 : size);
    if (p == NULL) {
        jclass cls = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (cls != NULL) {
            (void)(*env)->ThrowNew(env, cls, "native allocation failed");
            (*env)->DeleteLocalRef(env, cls);
        }
    }
    return p;
}

/* Cleanup close is deliberately not retried, even on EINTR (Linux). */
static void discard(int fd) { if (fd >= 0) (void)close(fd); }
static int valid_fd(JNIEnv *env, jint fd, const char *op) {
    if (fd < 0) { failure(env, EBADF, op); return 0; }
    return 1;
}

static char *bytes(JNIEnv *env, jbyteArray array, const char *op, size_t *length) {
    if (array == NULL) { failure(env, EINVAL, op); return NULL; }
    jsize n = (*env)->GetArrayLength(env, array);
    char *s = allocate(env, (size_t)n + 1);
    if (s == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, array, 0, n, (jbyte *)s);
    if ((*env)->ExceptionCheck(env)) { free(s); return NULL; }
    s[n] = '\0';
    if (n == 0 || memchr(s, '\0', (size_t)n) != NULL) {
        free(s); failure(env, EINVAL, op); return NULL;
    }
    *length = (size_t)n;
    return s;
}
static int is_component(const char *s, size_t n) {
    return n > 0 && memchr(s, '/', n) == NULL &&
        !(n == 1 && s[0] == '.') && !(n == 2 && s[0] == '.' && s[1] == '.');
}
static char *component(JNIEnv *env, jbyteArray array, const char *op) {
    size_t n;
    char *s = bytes(env, array, op, &n);
    if (s != NULL && !is_component(s, n)) {
        free(s); failure(env, EINVAL, op); return NULL;
    }
    return s;
}
static int directory_at(int fd, const char *name) {
    int result;
    do { result = openat(fd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC); }
    while (result < 0 && errno == EINTR);
    return result;
}
static int stat_fd(int fd, struct stat *st) {
    int r;
    do { r = fstat(fd, st); } while (r < 0 && errno == EINTR);
    return r;
}
static int regular_stat(JNIEnv *env, int fd, const char *op, struct stat *st) {
    if (!valid_fd(env, fd, op)) return 0;
    if (stat_fd(fd, st) < 0) { failure(env, errno, op); return 0; }
    if (!S_ISREG(st->st_mode)) {
        failure(env, S_ISDIR(st->st_mode) ? EISDIR : EINVAL, op); return 0;
    }
    return 1;
}
static int regular_fd(JNIEnv *env, int fd, const char *op) {
    struct stat st;
    return regular_stat(env, fd, op, &st);
}
static int valid_range(JNIEnv *env, jlong offset, jsize length, const char *op) {
    if (offset < 0 || length < 0 || offset > INT64_MAX - (int64_t)length) {
        failure(env, EINVAL, op); return 0;
    }
    return 1;
}

JNIEXPORT void JNICALL JNI_METHOD(check)(JNIEnv *env, jobject self) {
    UNUSED_SELF;
    /* Force a real JNI call at factory time; platform/offset requirements are compile-time. */
    (void)env;
}
JNIEXPORT jint JNICALL JNI_METHOD(openRoot)(JNIEnv *env, jobject self, jbyteArray path) {
    UNUSED_SELF;
    const char *op = "openRoot";
    size_t n;
    char *s = bytes(env, path, op, &n);
    if (s == NULL) return -1;
    /* Root '/' is valid; reject ambiguous empty/dot components before any opens. */
    if (s[0] != '/') { free(s); failure(env, EINVAL, op); return -1; }
    for (size_t start = 1; start < n;) {
        size_t end = start;
        while (end < n && s[end] != '/') ++end;
        if (!is_component(s + start, end - start) || end + 1 == n) {
            free(s); failure(env, EINVAL, op); return -1;
        }
        start = end + 1;
    }
    int fd = directory_at(AT_FDCWD, "/");
    int error = fd < 0 ? errno : 0;
    for (size_t start = 1; fd >= 0 && start < n;) {
        size_t end = start;
        while (end < n && s[end] != '/') ++end;
        s[end] = '\0';
        int child = directory_at(fd, s + start);
        error = child < 0 ? errno : 0;
        discard(fd);
        fd = child;
        start = end + 1;
    }
    free(s);
    if (fd < 0) failure(env, error, op);
    return fd;
}
JNIEXPORT jint JNICALL JNI_METHOD(openDirectory)(JNIEnv *env, jobject self, jint parent, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "openDirectory";
    if (!valid_fd(env, parent, op)) return -1;
    char *s = component(env, name, op);
    if (s == NULL) return -1;
    int fd = directory_at(parent, s);
    int error = errno;
    free(s);
    if (fd < 0) failure(env, error, op);
    return fd;
}
JNIEXPORT void JNICALL JNI_METHOD(mkdir)(JNIEnv *env, jobject self, jint parent, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "mkdir";
    if (!valid_fd(env, parent, op)) return;
    char *s = component(env, name, op);
    if (s == NULL) return;
    int r;
    do { r = mkdirat(parent, s, 0700); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (r < 0) failure(env, error, op);
}
JNIEXPORT jint JNICALL JNI_METHOD(createFile)(JNIEnv *env, jobject self, jint parent, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "createFile";
    if (!valid_fd(env, parent, op)) return -1;
    char *s = component(env, name, op);
    if (s == NULL) return -1;
    int fd;
    do { fd = openat(parent, s, O_RDWR | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, 0600); }
    while (fd < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (fd < 0) { failure(env, error, op); return -1; }
    if (!regular_fd(env, fd, op)) { discard(fd); return -1; }
    return fd;
}
JNIEXPORT jint JNICALL JNI_METHOD(openFile)(JNIEnv *env, jobject self, jint parent, jbyteArray name, jboolean writable) {
    UNUSED_SELF;
    const char *op = "openFile";
    if (!valid_fd(env, parent, op)) return -1;
    char *s = component(env, name, op);
    if (s == NULL) return -1;
    int pin;
    do { pin = openat(parent, s, O_PATH | O_NOFOLLOW | O_CLOEXEC); }
    while (pin < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (pin < 0) { failure(env, error, op); return -1; }
    struct stat before, after;
    if (stat_fd(pin, &before) < 0) { error = errno; goto fail_pin; }
    if (!S_ISREG(before.st_mode)) {
        error = S_ISLNK(before.st_mode) ? ELOOP : (S_ISDIR(before.st_mode) ? EISDIR : EINVAL);
        goto fail_pin;
    }
    /* Explicit trusted-procfs pinned-inode reopen. Never reopen the payload name.
     * The process must have genuine procfs at /proc, with its own /proc/self/fd;
     * privileged mount/namespace manipulation and concurrent external close of
     * our descriptors are outside the threat model. Verify procfs before open. */
    int proc = directory_at(AT_FDCWD, "/proc");
    if (proc < 0) { error = errno; goto fail_pin; }
    struct statfs fs;
    if (fstatfs(proc, &fs) < 0) { error = errno; discard(proc); goto fail_pin; }
    if ((unsigned long)fs.f_type != (unsigned long)PROC_SUPER_MAGIC) {
        error = ENOTSUP; discard(proc); goto fail_pin;
    }
    int proc_fds;
    do { proc_fds = openat(proc, "self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC); }
    while (proc_fds < 0 && errno == EINTR);
    error = errno;
    discard(proc);
    if (proc_fds < 0) goto fail_pin;
    if (fstatfs(proc_fds, &fs) < 0) { error = errno; discard(proc_fds); goto fail_pin; }
    if ((unsigned long)fs.f_type != (unsigned long)PROC_SUPER_MAGIC) {
        error = ENOTSUP; discard(proc_fds); goto fail_pin;
    }
    char number[32];
    int count = snprintf(number, sizeof(number), "%d", pin);
    if (count < 0 || (size_t)count >= sizeof(number)) {
        error = EOVERFLOW; discard(proc_fds); goto fail_pin;
    }
    int fd;
    do { fd = openat(proc_fds, number, (writable ? O_RDWR : O_RDONLY) | O_CLOEXEC | O_NONBLOCK); }
    while (fd < 0 && errno == EINTR);
    error = errno;
    discard(proc_fds);
    if (fd < 0) goto fail_pin;
    if (stat_fd(fd, &after) < 0) { error = errno; discard(fd); goto fail_pin; }
    if (!S_ISREG(after.st_mode) || before.st_dev != after.st_dev || before.st_ino != after.st_ino) {
        error = ESTALE; discard(fd); goto fail_pin;
    }
    discard(pin);
    return fd;
fail_pin:
    discard(pin);
    failure(env, error, op);
    return -1;
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(identity)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "identity";
    if (!valid_fd(env, fd, op)) return NULL;
    struct stat st;
    if (stat_fd(fd, &st) < 0) { failure(env, errno, op); return NULL; }
    jlong values[2] = {(jlong)st.st_dev, (jlong)st.st_ino};
    jlongArray result = (*env)->NewLongArray(env, 2);
    if (result != NULL) (*env)->SetLongArrayRegion(env, result, 0, 2, values);
    return result;
}
JNIEXPORT void JNICALL JNI_METHOD(lockRoot)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "lockRoot";
    if (!valid_fd(env, fd, op)) return;
    struct stat st;
    if (stat_fd(fd, &st) < 0) { failure(env, errno, op); return; }
    if (!S_ISDIR(st.st_mode)) { failure(env, ENOTDIR, op); return; }
    int r;
    do { r = flock(fd, LOCK_EX | LOCK_NB); } while (r < 0 && errno == EINTR);
    if (r < 0) failure(env, errno, op);
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(filesystemIdentity)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "filesystemIdentity";
    if (!valid_fd(env, fd, op)) return NULL;
    struct stat st;
    struct statfs fs;
    if (stat_fd(fd, &st) < 0 || fstatfs(fd, &fs) < 0) { failure(env, errno, op); return NULL; }
    if (!S_ISDIR(st.st_mode)) { failure(env, ENOTDIR, op); return NULL; }
    jlong values[3] = {(jlong)fs.f_type, (jlong)major(st.st_dev), (jlong)minor(st.st_dev)};
    jlongArray result = (*env)->NewLongArray(env, 3);
    if (result != NULL) (*env)->SetLongArrayRegion(env, result, 0, 3, values);
    return result;
}
JNIEXPORT jint JNICALL JNI_METHOD(kind)(JNIEnv *env, jobject self, jint parent, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "kind";
    if (!valid_fd(env, parent, op)) return 0;
    char *s = component(env, name, op);
    if (s == NULL) return 0;
    struct stat st;
    int r;
    do { r = fstatat(parent, s, &st, AT_SYMLINK_NOFOLLOW); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (r < 0) { failure(env, error, op); return 0; }
    if (S_ISREG(st.st_mode)) return 1;
    if (S_ISDIR(st.st_mode)) return 2;
    if (S_ISLNK(st.st_mode)) return 3;
    return 4;
}

JNIEXPORT jobjectArray JNICALL JNI_METHOD(entries)(JNIEnv *env, jobject self, jint directory, jint max_entries) {
    UNUSED_SELF;
    const char *op = "entries";
    if (!valid_fd(env, directory, op)) return NULL;
    if (max_entries < 0) { failure(env, EINVAL, op); return NULL; }
    int fd = directory_at(directory, "."); /* new open-file description, not dup */
    if (fd < 0) { failure(env, errno, op); return NULL; }
    DIR *dir = fdopendir(fd);
    if (dir == NULL) { int error = errno; discard(fd); failure(env, error, op); return NULL; }
    char **names = NULL;
    size_t count = 0, capacity = 0;
    int error = 0;
    for (;;) {
        errno = 0;
        struct dirent *entry = readdir(dir);
        if (entry == NULL) { error = errno; break; }
        if (strcmp(entry->d_name, ".") == 0 || strcmp(entry->d_name, "..") == 0) continue;
        if (count >= (size_t)max_entries) { error = EOVERFLOW; break; }
        if (count == capacity) {
            size_t next = capacity == 0 ? 16 : capacity * 2;
            if (next > (size_t)max_entries) next = (size_t)max_entries;
            if (next > SIZE_MAX / sizeof(*names)) { error = EOVERFLOW; break; }
            char **grown = allocate(env, next * sizeof(*names));
            if (grown == NULL) break;
            if (count > 0) memcpy(grown, names, count * sizeof(*names));
            free(names); names = grown; capacity = next;
        }
        size_t length = strlen(entry->d_name);
        names[count] = allocate(env, length + 1);
        if (names[count] == NULL) break;
        memcpy(names[count], entry->d_name, length + 1);
        ++count;
    }
    if (closedir(dir) < 0 && error == 0) error = errno;
    jobjectArray result = NULL;
    if (error == 0 && !(*env)->ExceptionCheck(env)) {
        jclass byte_array = (*env)->FindClass(env, "[B");
        if (byte_array != NULL) {
            result = (*env)->NewObjectArray(env, (jsize)count, byte_array, NULL);
            (*env)->DeleteLocalRef(env, byte_array);
        }
        for (size_t i = 0; result != NULL && i < count && !(*env)->ExceptionCheck(env); ++i) {
            jsize n = (jsize)strlen(names[i]);
            jbyteArray value = (*env)->NewByteArray(env, n);
            if (value == NULL) break;
            (*env)->SetByteArrayRegion(env, value, 0, n, (const jbyte *)names[i]);
            if (!(*env)->ExceptionCheck(env)) (*env)->SetObjectArrayElement(env, result, (jsize)i, value);
            (*env)->DeleteLocalRef(env, value);
        }
    }
    for (size_t i = 0; i < count; ++i) free(names[i]);
    free(names);
    if (error != 0) failure(env, error, op);
    return result;
}
JNIEXPORT jbyteArray JNICALL JNI_METHOD(read)(JNIEnv *env, jobject self, jint fd, jlong offset, jint max_bytes) {
    UNUSED_SELF;
    const char *op = "read";
    if (!valid_range(env, offset, max_bytes, op) || !regular_fd(env, fd, op)) return NULL;
    char *data = allocate(env, (size_t)max_bytes);
    if (data == NULL) return NULL;
    size_t done = 0;
    while (done < (size_t)max_bytes) {
        ssize_t n = pread(fd, data + done, (size_t)max_bytes - done, (off_t)offset + (off_t)done);
        if (n < 0) {
            if (errno == EINTR) continue;
            int error = errno; free(data); failure(env, error, op); return NULL;
        }
        if (n == 0) break;
        done += (size_t)n;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize)done);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize)done, (const jbyte *)data);
    free(data);
    return result;
}
JNIEXPORT void JNICALL JNI_METHOD(write)(JNIEnv *env, jobject self, jint fd, jlong offset, jbyteArray bytes_array) {
    UNUSED_SELF;
    const char *op = "write";
    if (bytes_array == NULL) { failure(env, EINVAL, op); return; }
    jsize length = (*env)->GetArrayLength(env, bytes_array);
    if (!valid_range(env, offset, length, op) || !regular_fd(env, fd, op)) return;
    char *data = allocate(env, (size_t)length);
    if (data == NULL) return;
    (*env)->GetByteArrayRegion(env, bytes_array, 0, length, (jbyte *)data);
    if ((*env)->ExceptionCheck(env)) { free(data); return; }
    size_t done = 0;
    while (done < (size_t)length) {
        ssize_t n = pwrite(fd, data + done, (size_t)length - done, (off_t)offset + (off_t)done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            int error = n == 0 ? EIO : errno;
            free(data); failure(env, error, op); return;
        }
        done += (size_t)n;
    }
    free(data);
}
JNIEXPORT jlong JNICALL JNI_METHOD(size)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "size";
    struct stat st;
    if (!regular_stat(env, fd, op, &st)) return -1;
    if (st.st_size < 0 || (uintmax_t)st.st_size > (uintmax_t)INT64_MAX) {
        failure(env, EOVERFLOW, op); return -1;
    }
    return (jlong)st.st_size;
}
JNIEXPORT void JNICALL JNI_METHOD(truncate)(JNIEnv *env, jobject self, jint fd, jlong size) {
    UNUSED_SELF;
    const char *op = "truncate";
    if (!valid_range(env, size, 0, op) || !regular_fd(env, fd, op)) return;
    int r;
    do { r = ftruncate(fd, (off_t)size); } while (r < 0 && errno == EINTR);
    if (r < 0) failure(env, errno, op);
}
JNIEXPORT void JNICALL JNI_METHOD(sync)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "sync";
    if (!valid_fd(env, fd, op)) return;
    int r;
    do { r = fsync(fd); } while (r < 0 && errno == EINTR);
    if (r < 0) failure(env, errno, op);
}
JNIEXPORT void JNICALL JNI_METHOD(move)(JNIEnv *env, jobject self, jint source_parent, jbyteArray source,
                                         jint destination_parent, jbyteArray destination) {
    UNUSED_SELF;
    const char *op = "move";
    if (!valid_fd(env, source_parent, op) || !valid_fd(env, destination_parent, op)) return;
    char *s = component(env, source, op);
    if (s == NULL) return;
    char *d = component(env, destination, op);
    if (d == NULL) { free(s); return; }
    int r;
    do { r = renameat(source_parent, s, destination_parent, d); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s); free(d);
    if (r < 0) failure(env, error, op);
}
JNIEXPORT void JNICALL JNI_METHOD(moveNew)(JNIEnv *env, jobject self, jint source_parent, jbyteArray source,
                                            jint destination_parent, jbyteArray destination) {
    UNUSED_SELF;
    const char *op = "moveNew";
    if (!valid_fd(env, source_parent, op) || !valid_fd(env, destination_parent, op)) return;
    char *s = component(env, source, op);
    if (s == NULL) return;
    char *d = component(env, destination, op);
    if (d == NULL) { free(s); return; }
    int r;
    do { r = renameat2(source_parent, s, destination_parent, d, RENAME_NOREPLACE); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s); free(d);
    if (r < 0) failure(env, error, op);
}
JNIEXPORT void JNICALL JNI_METHOD(unlink)(JNIEnv *env, jobject self, jint parent, jbyteArray name, jboolean directory) {
    UNUSED_SELF;
    const char *op = "unlink";
    if (!valid_fd(env, parent, op)) return;
    char *s = component(env, name, op);
    if (s == NULL) return;
    int r;
    do { r = unlinkat(parent, s, directory ? AT_REMOVEDIR : 0); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (r < 0) failure(env, error, op);
}
JNIEXPORT jint JNICALL JNI_METHOD(claim)(JNIEnv *env, jobject self, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "claim";
    size_t n;
    char *s = bytes(env, name, op, &n);
    if (s == NULL) return -1;
    struct sockaddr_un address = {0};
    if (n > sizeof(address.sun_path) - 1) {
        free(s); failure(env, EINVAL, op); return -1;
    }
    address.sun_family = AF_UNIX;
    memcpy(address.sun_path + 1, s, n);
    free(s);
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) { failure(env, errno, op); return -1; }
    if (bind(fd, (const struct sockaddr *)&address,
             (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + n)) < 0) {
        int error = errno; discard(fd); failure(env, error, op); return -1;
    }
    return fd;
}
JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "close";
    if (!valid_fd(env, fd, op)) return;
    if (close(fd) < 0) failure(env, errno, op); /* no EINTR retry */
}

/* Facts of an inode and of a name, the search-only root walk, the non-replacing link and the continuing listing.
 * The conventions above hold: descriptors are validated before any syscall, labels are fixed, errno is saved
 * before cleanup, every descriptor is closed once and every allocation released; no mutable native state. */
_Static_assert(sizeof(jlong) >= sizeof(uid_t), "uid must fit jlong");
_Static_assert(sizeof(jlong) >= sizeof(mode_t), "mode must fit jlong");
_Static_assert(sizeof(jlong) >= sizeof(nlink_t), "link count must fit jlong");

/* {dev, ino, uid, full st_mode, nlink}: each widened to jlong directly (no signed 32-bit step); unsigned 64-bit
 * values keep their bit pattern, as in identity. */
static jlongArray inode_facts(JNIEnv *env, const struct stat *st) {
    jlong values[5] = {(jlong)st->st_dev, (jlong)st->st_ino, (jlong)st->st_uid, (jlong)st->st_mode,
                       (jlong)st->st_nlink};
    jlongArray result = (*env)->NewLongArray(env, 5);
    if (result != NULL) (*env)->SetLongArrayRegion(env, result, 0, 5, values);
    return result;
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(stat)(JNIEnv *env, jobject self, jint fd) {
    UNUSED_SELF;
    const char *op = "stat";
    if (!valid_fd(env, fd, op)) return NULL;
    struct stat st;
    if (stat_fd(fd, &st) < 0) { failure(env, errno, op); return NULL; }
    return inode_facts(env, &st);
}
JNIEXPORT jlongArray JNICALL JNI_METHOD(statAt)(JNIEnv *env, jobject self, jint directory, jbyteArray name) {
    UNUSED_SELF;
    const char *op = "statAt";
    if (!valid_fd(env, directory, op)) return NULL;
    char *s = component(env, name, op);
    if (s == NULL) return NULL;
    struct stat st;
    int r;
    /* No child descriptor: a FIFO is not opened (cannot block) and no classic lock can be dropped by a close. */
    do { r = fstatat(directory, s, &st, AT_SYMLINK_NOFOLLOW); } while (r < 0 && errno == EINTR);
    int error = errno;
    free(s);
    if (r < 0) { failure(env, error, op); return NULL; }
    return inode_facts(env, &st);
}

/* openRoot's grammar: '/' then single components separated by one '/', no trailing '/'. */
static int absolute_path(const char *s, size_t n) {
    if (s[0] != '/') return 0;
    for (size_t start = 1; start < n;) {
        size_t end = start;
        while (end < n && s[end] != '/') ++end;
        if (!is_component(s + start, end - start) || end + 1 == n) return 0;
        start = end + 1;
    }
    return 1;
}
static int search_at(int fd, const char *name) {
    int result;
    do { result = openat(fd, name, O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC); }
    while (result < 0 && errno == EINTR);
    return result;
}
JNIEXPORT jint JNICALL JNI_METHOD(openRootSearch)(JNIEnv *env, jobject self, jbyteArray path) {
    UNUSED_SELF;
    const char *op = "openRootSearch";
    size_t n;
    char *s = bytes(env, path, op, &n);
    if (s == NULL) return -1;
    if (!absolute_path(s, n)) { free(s); failure(env, EINVAL, op); return -1; }
    /* "/" alone is the final directory and is opened for reading; otherwise it is the first ancestor. */
    int fd = n == 1 ? directory_at(AT_FDCWD, "/") : search_at(AT_FDCWD, "/");
    int error = fd < 0 ? errno : 0;
    for (size_t start = 1; fd >= 0 && start < n;) {
        size_t end = start;
        while (end < n && s[end] != '/') ++end;
        s[end] = '\0';
        /* Ancestors need search permission only; the final component is opened for reading. The previous
         * descriptor is closed exactly once, after the errno of this open is saved. */
        int child = end == n ? directory_at(fd, s + start) : search_at(fd, s + start);
        error = child < 0 ? errno : 0;
        discard(fd);
        fd = child;
        start = end + 1;
    }
    free(s);
    if (fd < 0) failure(env, error, op);
    return fd;
}

JNIEXPORT void JNICALL JNI_METHOD(linkNew)(JNIEnv *env, jobject self, jint parent, jbyteArray source,
                                            jbyteArray destination) {
    UNUSED_SELF;
    const char *op = "linkNew";
    if (!valid_fd(env, parent, op)) return;
    char *s = component(env, source, op);
    if (s == NULL) return;
    char *d = component(env, destination, op);
    if (d == NULL) { free(s); return; }
    /* Flags 0: the source is not followed; linkat never replaces an existing destination (EEXIST). Not retried on
     * EINTR: after an interrupted success a retry would report EEXIST for this call's own link. */
    int r = linkat(parent, s, parent, d, 0);
    int error = errno;
    free(s); free(d);
    if (r < 0) failure(env, error, op);
}

/* struct linux_dirent64: d_ino (8 bytes), d_off (8), d_reclen (2), d_type (1), then the NUL-terminated name. */
#define DIRENT64_RECLEN ((size_t)16)
#define DIRENT64_NAME ((size_t)19)
static int dot_name(const char *name, size_t n) {
    return (n == 1 && name[0] == '.') || (n == 2 && name[0] == '.' && name[1] == '.');
}
static size_t record_length(const char *record) {
    uint16_t length;
    memcpy(&length, record + DIRENT64_RECLEN, sizeof(length));
    return (size_t)length;
}
/* Validates every record of one batch of `filled` bytes: the header and a nonempty name with its NUL lie inside
 * the record, the record inside the batch, and each record advances. Counts the names other than "." and "..". */
static int batch_names(const char *buffer, size_t filled, size_t *names) {
    size_t count = 0;
    for (size_t at = 0; at < filled;) {
        size_t left = filled - at;
        if (left < DIRENT64_NAME + 2) return 0;
        size_t length = record_length(buffer + at);
        if (length < DIRENT64_NAME + 2 || length > left) return 0;
        const char *name = buffer + at + DIRENT64_NAME;
        const char *end = memchr(name, '\0', length - DIRENT64_NAME);
        if (end == NULL || end == name || memchr(name, '/', (size_t)(end - name)) != NULL) return 0;
        if (!dot_name(name, (size_t)(end - name))) ++count;
        at += length;
    }
    *names = count;
    return 1;
}
JNIEXPORT jobjectArray JNICALL JNI_METHOD(readEntries)(JNIEnv *env, jobject self, jint directory, jint max_bytes) {
    UNUSED_SELF;
    const char *op = "readEntries";
    if (!valid_fd(env, directory, op)) return NULL;
    if (max_bytes <= 0) { failure(env, EINVAL, op); return NULL; }
    char *buffer = allocate(env, (size_t)max_bytes);
    if (buffer == NULL) return NULL;
    size_t filled = 0, count = 0;
    for (;;) {
        /* The caller's own description: its position advances past what is returned, never rewound. EINTR is
         * retried: getdents64 advances the position only when it returns records. A record that does not fit
         * at all is the kernel's EINVAL, never a silent end or a larger request. */
        long n = syscall(SYS_getdents64, (unsigned int)directory, buffer, (unsigned int)max_bytes);
        if (n < 0) {
            if (errno == EINTR) continue;
            int error = errno;
            free(buffer); failure(env, error, op); return NULL;
        }
        if ((unsigned long)n > (unsigned long)max_bytes) { free(buffer); failure(env, EIO, op); return NULL; }
        filled = (size_t)n;
        if (filled == 0) break; /* kernel end of directory: the only empty answer */
        if (!batch_names(buffer, filled, &count)) { free(buffer); failure(env, EIO, op); return NULL; }
        if (count > 0) break; /* a batch of only "." and ".." continues */
    }
    if (count > (size_t)INT32_MAX) { free(buffer); failure(env, EOVERFLOW, op); return NULL; }
    jobjectArray result = NULL;
    jclass byte_array = (*env)->FindClass(env, "[B");
    if (byte_array != NULL) {
        result = (*env)->NewObjectArray(env, (jsize)count, byte_array, NULL);
        (*env)->DeleteLocalRef(env, byte_array);
    }
    for (size_t at = 0, i = 0; result != NULL && i < count && at < filled;) {
        const char *name = buffer + at + DIRENT64_NAME;
        size_t length = strlen(name); /* NUL inside the record, validated above */
        at += record_length(buffer + at);
        if (dot_name(name, length)) continue;
        jbyteArray value = (*env)->NewByteArray(env, (jsize)length);
        if (value != NULL) {
            (*env)->SetByteArrayRegion(env, value, 0, (jsize)length, (const jbyte *)name);
            if (!(*env)->ExceptionCheck(env)) (*env)->SetObjectArrayElement(env, result, (jsize)i, value);
            (*env)->DeleteLocalRef(env, value);
        }
        if ((*env)->ExceptionCheck(env)) { (*env)->DeleteLocalRef(env, result); result = NULL; }
        ++i;
    }
    free(buffer);
    return result;
}

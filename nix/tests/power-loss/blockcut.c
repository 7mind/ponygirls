/* The power switch of the power-loss acceptance of shared/clickhouse-runtime (nix/tests/with-power-loss-clickhouse.py).
 *
 * Preloaded into lklfuse, which runs Linux's ext4 in user space over one image file, it sees every write and every
 * flush that the file system sends to its block device: LKL's block backend is pwrite() and fdatasync() on the image.
 * It counts them as events in a file it shares with the fixture, and at the event the fixture armed it takes the power
 * away: the write that is the event reaches the image not at all, or only in its first bytes (a torn write); the
 * server's process group is killed and then this process, with everything the kernel inside held in memory. No event
 * follows the cut: only one thread runs kernel code in LKL, and this one holds it. Flushes are counted to show that
 * there are none: LKL's block device has no write cache, so every write that completed is on the image.
 *
 * It does nothing to a descriptor that is not the image, and nothing at all without BLOCKCUT_IMAGE and BLOCKCUT_CONTROL. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <unistd.h>

/* The shared file: 8-byte fields in this order, which with-power-loss-clickhouse.py names the same way. */
struct control {
  uint64_t events;         /* writes and flushes of the image so far */
  uint64_t writes;
  uint64_t flushes;
  uint64_t cut_at;         /* the power goes at the first event with this number or a later one; 0: not armed */
  uint64_t tear_bytes;     /* of a write that is the cut event, so many bytes still reach the image */
  int64_t kill_group;      /* a process group that is killed at the cut, before this process; 0: none */
  uint64_t fired_event;    /* the cut: its event, */
  uint64_t fired_kind;     /* 1 a write, 2 a flush, */
  uint64_t fired_offset;   /* where the write was, */
  uint64_t fired_length;   /* how long, */
  uint64_t fired_written;  /* and how much of it reached the image */
};

static struct control *control;
static dev_t image_device;
static ino_t image_inode;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static ssize_t (*real_pwrite)(int, const void *, size_t, off_t);
static ssize_t (*real_pwritev)(int, const struct iovec *, int, off_t);
static int (*real_fdatasync)(int);
static int (*real_fsync)(int);

__attribute__((constructor)) static void blockcut_start(void) {
  real_pwrite = dlsym(RTLD_NEXT, "pwrite64");
  real_pwritev = dlsym(RTLD_NEXT, "pwritev64");
  real_fdatasync = dlsym(RTLD_NEXT, "fdatasync");
  real_fsync = dlsym(RTLD_NEXT, "fsync");
  const char *image = getenv("BLOCKCUT_IMAGE"), *shared = getenv("BLOCKCUT_CONTROL");
  struct stat found;
  if (!image || !shared || stat(image, &found) != 0) return;
  int descriptor = open(shared, O_RDWR | O_CLOEXEC);
  if (descriptor < 0) abort();
  void *mapped = mmap(NULL, sizeof(struct control), PROT_READ | PROT_WRITE, MAP_SHARED, descriptor, 0);
  close(descriptor);
  if (mapped == MAP_FAILED) abort();
  image_device = found.st_dev;
  image_inode = found.st_ino;
  control = mapped;
}

static int is_image(int descriptor) {
  struct stat found;
  return control && fstat(descriptor, &found) == 0 && found.st_dev == image_device && found.st_ino == image_inode;
}

static void power_off(uint64_t event, uint64_t kind, off_t offset, size_t length, size_t written) {
  control->fired_kind = kind;
  control->fired_offset = (uint64_t)offset;
  control->fired_length = length;
  control->fired_written = written;
  control->fired_event = event;
  if (control->kill_group > 1) kill(-(pid_t)control->kill_group, SIGKILL);
  kill(getpid(), SIGKILL);
  for (;;) pause();
}

static int due(uint64_t event) {
  uint64_t at = __atomic_load_n(&control->cut_at, __ATOMIC_SEQ_CST);
  return at != 0 && event >= at;
}

static ssize_t image_write(int descriptor, const void *buffer, size_t length, off_t offset) {
  pthread_mutex_lock(&lock);
  uint64_t event = ++control->events;
  control->writes++;
  if (due(event)) {
    size_t torn = control->tear_bytes < length ? (size_t)control->tear_bytes : length;
    size_t written = 0;
    while (written < torn) {
      ssize_t count = real_pwrite(descriptor, (const char *)buffer + written, torn - written, offset + (off_t)written);
      if (count <= 0) abort();
      written += (size_t)count;
    }
    power_off(event, 1, offset, length, written);
  }
  ssize_t result = real_pwrite(descriptor, buffer, length, offset);
  pthread_mutex_unlock(&lock);
  return result;
}

static int image_flush(int descriptor, int (*flush)(int)) {
  pthread_mutex_lock(&lock);
  uint64_t event = ++control->events;
  control->flushes++;
  if (due(event)) power_off(event, 2, 0, 0, 0);
  int result = flush(descriptor);
  pthread_mutex_unlock(&lock);
  return result;
}

ssize_t pwrite64(int descriptor, const void *buffer, size_t length, off_t offset) {
  return is_image(descriptor) ? image_write(descriptor, buffer, length, offset) : real_pwrite(descriptor, buffer, length, offset);
}
ssize_t pwrite(int descriptor, const void *buffer, size_t length, off_t offset) { return pwrite64(descriptor, buffer, length, offset); }

/* Each segment of a vectored write is an event of its own, as LKL's backend sends a request's segments one by one. */
ssize_t pwritev64(int descriptor, const struct iovec *segments, int count, off_t offset) {
  if (!is_image(descriptor)) return real_pwritev(descriptor, segments, count, offset);
  ssize_t total = 0;
  for (int index = 0; index < count; index++) {
    ssize_t done = image_write(descriptor, segments[index].iov_base, segments[index].iov_len, offset + total);
    if (done < 0) return total > 0 ? total : done;
    total += done;
    if ((size_t)done < segments[index].iov_len) break;
  }
  return total;
}
ssize_t pwritev(int descriptor, const struct iovec *segments, int count, off_t offset) { return pwritev64(descriptor, segments, count, offset); }

int fdatasync(int descriptor) { return is_image(descriptor) ? image_flush(descriptor, real_fdatasync) : real_fdatasync(descriptor); }
int fsync(int descriptor) { return is_image(descriptor) ? image_flush(descriptor, real_fsync) : real_fsync(descriptor); }

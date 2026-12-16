package manure.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Explicit Linux JNI primitives. The caller owns every returned descriptor and
 * must serialize use/close: a closed integer can be reused by the OS. There is
 * no process-global descriptor/claim registry, implicit loader or fallback.
 * Paths are raw bytes, not JNI modified UTF-8. Children are single components.
 * Primitive success does not implement a publication or recovery protocol.
 */
public final class PosixNative {
    public static final int REGULAR = 1;
    public static final int DIRECTORY = 2;
    public static final int SYMLINK = 3;
    public static final int OTHER = 4;

    private PosixNative() {}

    @SuppressWarnings("restricted") // This explicitly selected factory is the native boundary.
    public static PosixNative shared(String absoluteLibraryPath) throws IOException {
        Objects.requireNonNull(absoluteLibraryPath, "absoluteLibraryPath");
        if (!Path.of(absoluteLibraryPath).isAbsolute())
            throw new IllegalArgumentException("native library path must be absolute");
        System.load(absoluteLibraryPath);
        return linked();
    }

    /** Requires build-time static JNI registration; never loads a shared library. */
    public static PosixNative linked() throws IOException {
        PosixNative result = new PosixNative();
        result.check();
        return result;
    }

    private native void check() throws NativeFailure;
    public native int openRoot(byte[] absolutePath) throws NativeFailure;
    public native int openDirectory(int parent, byte[] name) throws NativeFailure;
    public native void mkdir(int parent, byte[] name) throws NativeFailure;
    public native int createFile(int parent, byte[] name) throws NativeFailure;
    public native int openFile(int parent, byte[] name, boolean writable) throws NativeFailure;
    /** Unsigned kernel dev/ino bit patterns. */
    public native long[] identity(int fd) throws NativeFailure;
    /** Nonblocking inode flock; the descriptor owns it until close, across network namespaces. */
    public native void lockRoot(int fd) throws NativeFailure;
    /** Descriptor filesystem type and device major/minor; observations, not durable ownership. */
    public native long[] filesystemIdentity(int fd) throws NativeFailure;
    public native int kind(int parent, byte[] name) throws NativeFailure;
    /** Independent enumeration; EOVERFLOW rather than silently truncated cleanup. */
    public native byte[][] entries(int directory, int maxEntries) throws NativeFailure;
    /** Reads up to maxBytes, stopping at EOF; offset/length must fit signed off_t. */
    public native byte[] read(int fd, long offset, int maxBytes) throws NativeFailure;
    /** Completes all positional writes or throws; failure may follow partial progress. */
    public native void write(int fd, long offset, byte[] bytes) throws NativeFailure;
    /** Current regular-file byte length, including holes. */
    public native long size(int fd) throws NativeFailure;
    /** Changes regular-file length; nonnegative signed 64-bit byte length only. */
    public native void truncate(int fd, long size) throws NativeFailure;
    public native void sync(int fd) throws NativeFailure;
    public native void move(int sourceParent, byte[] source, int destinationParent,
                            byte[] destination) throws NativeFailure;
    public native void moveNew(int sourceParent, byte[] source, int destinationParent,
                               byte[] destination) throws NativeFailure;
    public native void unlink(int parent, byte[] name, boolean directory) throws NativeFailure;
    /** Name excludes the initial abstract-namespace NUL, which the bridge adds. */
    public native int claim(byte[] abstractSocketName) throws NativeFailure;
    /** Closes once, including EINTR: the Linux descriptor must never be retried. */
    public native void close(int fd) throws NativeFailure;
    /**
     * Facts of the held descriptor's inode (fstat): exactly {dev, ino, uid, full st_mode with type and special bits,
     * nlink}. Each is the kernel value widened without a signed 32-bit step; unsigned 64-bit dev, ino and nlink keep
     * their bit pattern (read with Long's unsigned methods). Opens and closes nothing.
     */
    public native long[] stat(int fd) throws NativeFailure;
    /**
     * The same five facts of one raw component of the directory, not followed (fstatat AT_SYMLINK_NOFOLLOW): a
     * symlink's own inode, a FIFO without blocking. No descriptor of the child is opened, so no lock is touched.
     */
    public native long[] statAt(int directory, byte[] name) throws NativeFailure;
    /**
     * openRoot's raw absolute path grammar, validated before any open (EINVAL); "/" is a valid final directory.
     * "/" and every ancestor are opened search-only (O_PATH|O_DIRECTORY|O_NOFOLLOW) and closed; only the final
     * directory is opened for reading (O_RDONLY|O_DIRECTORY|O_NOFOLLOW) and returned. A symlinked component fails
     * (ENOTDIR), an unreadable final directory fails (EACCES); the errno is that of the open that failed.
     */
    public native int openRootSearch(byte[] absolutePath) throws NativeFailure;
    /**
     * linkat(parent, source, parent, destination, 0): a symlink source is linked itself, never followed; an existing
     * destination of any type fails with EEXIST and is left as it was. Never retried on EINTR (a retry after an
     * interrupted success would report EEXIST for this call's own link). No unlink, copy, rollback or fsync.
     */
    public native void linkNew(int parent, byte[] source, byte[] destination) throws NativeFailure;
    /**
     * Continues the scan of the caller's own open-file description: getdents64 with a buffer of maxBytes (positive),
     * returning the raw names of one batch except "." and "..". A batch of only those continues; an empty array
     * means kernel end of directory and nothing else, and stays empty on repeated calls. No rewind and no snapshot:
     * an independent scan needs a separately opened directory; names changed during a scan may or may not appear.
     * EINVAL from a positive budget means the next record does not fit: the position stays before that record (and
     * after any "."/".." this call consumed), so a larger budget continues there. A failure after a successful read
     * (EIO for a malformed batch, OutOfMemoryError while building the result) loses that batch: abandon the scan.
     */
    public native byte[][] readEntries(int directory, int maxBytes) throws NativeFailure;
}

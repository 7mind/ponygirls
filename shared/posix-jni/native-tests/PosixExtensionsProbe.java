package manure.storage;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * The five extension primitives (stat, statAt, openRootSearch, linkNew, readEntries) under identical scenarios on
 * an explicitly selected bridge: {@code --shared <absolute .so>} in a JVM, or {@code --linked} in a static image.
 * Groups: linkage, metadata, entries, search, link (default: all, in this order). {@code protected <dir> <name>} is
 * the hard-link observation on a prepared machine: a sticky shared directory holding a file of another owner.
 * Every other payload lives in a temporary tree this run owns and removes. Refusals are told by errno and fixed
 * operation label, never by message text.
 */
public final class PosixExtensionsProbe {
    private static final int EPERM = 1, ENOENT = 2, EBADF = 9, EACCES = 13, EEXIST = 17, ENOTDIR = 20,
        EINVAL = 22, EOVERFLOW = 75;
    private static final long S_IFMT = 0170000, S_IFREG = 0100000, S_IFDIR = 0040000, S_IFLNK = 0120000,
        S_IFIFO = 0010000, S_ISVTX = 01000;
    // Linux x86_64 open(2) flags, as /proc/self/fdinfo reports them.
    private static final int O_ACCMODE = 03, O_RDONLY = 0, O_DIRECTORY = 0200000, O_NOFOLLOW = 0400000,
        O_CLOEXEC = 02000000, O_PATH = 010000000;
    private static final int DEV = 0, INO = 1, UID = 2, MODE = 3, NLINK = 4;
    private static final List<String> GROUPS = List.of("linkage", "metadata", "entries", "search", "link");

    private final PosixNative api;
    private int assertions;
    private int batches; // nonempty batches of the last scan

    private PosixExtensionsProbe(PosixNative api) { this.api = api; }

    @FunctionalInterface private interface Action { void run() throws Exception; }
    @FunctionalInterface private interface Body { void run(Path temp, int root) throws Exception; }

    private static byte[] b(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String hex(byte[] value) { return HexFormat.of().formatHex(value); }

    private void check(boolean condition, String what) {
        ++assertions;
        if (!condition) throw new AssertionError("extension assertion " + assertions + " failed: " + what);
    }
    private void fails(int errno, String operation, Action action) throws Exception {
        try {
            action.run();
        } catch (NativeFailure failure) {
            check(failure.errno() == errno, operation + " errno " + failure.errno() + " instead of " + errno);
            check(failure.operation().equals(operation), "label " + failure.operation() + " instead of " + operation);
            return;
        }
        throw new AssertionError("expected " + operation + " to fail with errno " + errno);
    }

    private static long fdCount() throws Exception {
        try (var paths = Files.list(Path.of("/proc/self/fd"))) { return paths.count(); }
    }
    private static int fdFlags(int fd) throws Exception {
        for (String line : Files.readAllLines(Path.of("/proc/self/fdinfo/" + fd)))
            if (line.startsWith("flags:")) return Integer.parseInt(line.substring(6).trim(), 8);
        throw new AssertionError("no flags in fdinfo of " + fd);
    }
    private static long effectiveUid() throws Exception {
        for (String line : Files.readAllLines(Path.of("/proc/self/status")))
            if (line.startsWith("Uid:")) return Long.parseLong(line.substring(4).trim().split("\\s+")[1]);
        throw new AssertionError("no Uid line in /proc/self/status");
    }
    private static String protectedHardlinks() {
        try { return Files.readString(Path.of("/proc/sys/fs/protected_hardlinks")).trim(); }
        catch (Exception unreadable) { return "unreadable"; }
    }
    private static int tool(String... command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().remove("LD_PRELOAD"); // a sanitizer preload belongs to the JNI JVM, not host tools
        // No pipe stays open in this process: the descriptor count before == after holds across tool runs.
        return builder.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT)
            .start().waitFor();
    }
    private void chmod(String mode, Path path) throws Exception {
        check(tool("chmod", mode, path.toString()) == 0, "chmod " + mode);
    }

    /** The JDK's no-follow facts in the bridge's order and widths (unix:uid, mode and nlink are unsigned ints). */
    private static long[] jdkFacts(Path path) throws Exception {
        Map<String, Object> a = Files.readAttributes(path, "unix:dev,ino,uid,mode,nlink", LinkOption.NOFOLLOW_LINKS);
        return new long[]{(Long) a.get("dev"), (Long) a.get("ino"), Integer.toUnsignedLong((Integer) a.get("uid")),
            Integer.toUnsignedLong((Integer) a.get("mode")), Integer.toUnsignedLong((Integer) a.get("nlink"))};
    }
    private void sameFacts(long[] ours, long[] expected, String what) {
        check(ours.length == 5, what + ": five facts");
        String[] names = {"dev", "ino", "uid", "mode", "nlink"};
        for (int i = 0; i < 5; ++i)
            check(ours[i] == expected[i], what + " " + names[i] + " " + Long.toUnsignedString(ours[i]) + " != "
                + Long.toUnsignedString(expected[i]));
    }
    private static boolean sameInode(long[] left, long[] right) {
        return left[DEV] == right[DEV] && left[INO] == right[INO];
    }

    /** Runs one group in an owned temporary tree, opened with the old openRoot; modes restored, tree removed. */
    private void group(String name, Body body) throws Exception {
        int before = assertions;
        long started = System.nanoTime();
        long fds = fdCount();
        Path temp = Files.createTempDirectory("posix-jni-extensions-" + name + "-");
        int root = -1;
        Throwable primary = null;
        try {
            root = api.openRoot(b(temp.toString()));
            body.run(temp, root);
        } catch (Throwable failure) {
            primary = failure;
            throw failure;
        } finally {
            try {
                if (root >= 0) { removeChildren(root, temp); api.close(root); }
                Files.delete(temp);
            } catch (Throwable cleanup) {
                if (primary == null) throw cleanup;
                primary.addSuppressed(cleanup);
            }
        }
        check(fdCount() == fds, name + ": descriptors of the process before == after");
        System.out.println("PASS PosixExtensionsProbe group=" + name + " assertions=" + (assertions - before)
            + " ms=" + (System.nanoTime() - started) / 1_000_000);
    }
    /** Removes an owned tree by raw names through the old primitives, restoring owner modes on the way. */
    private void removeChildren(int directory, Path path) throws Exception {
        for (byte[] name : api.entries(directory, 1 << 20)) {
            int kind = api.kind(directory, name);
            if (kind == PosixNative.DIRECTORY) {
                Path child = path.resolve(new String(name, StandardCharsets.UTF_8));
                Files.setPosixFilePermissions(child, PosixFilePermissions.fromString("rwx------"));
                int fd = api.openDirectory(directory, name);
                try { removeChildren(fd, child); } finally { api.close(fd); }
            }
            api.unlink(directory, name, kind == PosixNative.DIRECTORY);
        }
    }

    // ---------------------------------------------------------------------------------------------------- linkage
    /** The handshake the next unit performs: each descriptor method EBADF, the path-only method EINVAL. */
    private void linkage() throws Exception {
        group("linkage", (temp, root) -> {
            fails(EBADF, "stat", () -> api.stat(-1));
            fails(EBADF, "statAt", () -> api.statAt(-1, b("name")));
            fails(EBADF, "linkNew", () -> api.linkNew(-1, b("name"), b("other")));
            fails(EBADF, "readEntries", () -> api.readEntries(-1, 4096));
            fails(EINVAL, "openRootSearch", () -> api.openRootSearch(b("relative")));
            for (int fd : new int[]{-100 /* AT_FDCWD */, Integer.MIN_VALUE}) {
                fails(EBADF, "stat", () -> api.stat(fd));
                fails(EBADF, "statAt", () -> api.statAt(fd, b("tmp")));
                fails(EBADF, "linkNew", () -> api.linkNew(fd, b("a"), b("b")));
                fails(EBADF, "readEntries", () -> api.readEntries(fd, 4096));
            }
        });
    }

    // --------------------------------------------------------------------------------------------------- metadata
    private void metadata() throws Exception {
        group("metadata", (temp, root) -> {
            Files.write(temp.resolve("file"), b("content"));
            Files.write(temp.resolve("control"), b("control"));
            Files.createDirectory(temp.resolve("dir"));
            Files.createSymbolicLink(temp.resolve("link"), Path.of("file"));
            Files.createSymbolicLink(temp.resolve("dangling"), Path.of("missing"));
            check(tool("mkfifo", temp.resolve("fifo").toString()) == 0, "mkfifo");
            long[] control = api.statAt(root, b("control"));
            Map<String, Object> controlTimes = Files.readAttributes(temp.resolve("control"), "unix:lastModifiedTime,ctime",
                LinkOption.NOFOLLOW_LINKS);

            // Named facts against the JDK's no-follow facts, field by field; the type is in the full mode.
            Map<String, Long> types = Map.of("file", S_IFREG, "control", S_IFREG, "dir", S_IFDIR, "link", S_IFLNK,
                "dangling", S_IFLNK, "fifo", S_IFIFO);
            Map<Long, Integer> kinds = Map.of(S_IFREG, PosixNative.REGULAR, S_IFDIR, PosixNative.DIRECTORY,
                S_IFLNK, PosixNative.SYMLINK, S_IFIFO, PosixNative.OTHER);
            for (Map.Entry<String, Long> entry : types.entrySet()) {
                long[] ours = api.statAt(root, b(entry.getKey()));
                sameFacts(ours, jdkFacts(temp.resolve(entry.getKey())), "statAt " + entry.getKey());
                check((ours[MODE] & S_IFMT) == entry.getValue(), entry.getKey() + " type in st_mode");
                check(api.kind(root, b(entry.getKey())) == kinds.get(entry.getValue()), entry.getKey() + " kind");
            }
            check(!sameInode(api.statAt(root, b("link")), api.statAt(root, b("file"))), "symlink not followed");
            sameFacts(api.stat(root), jdkFacts(temp), "stat of the held root");

            // Held descriptors: stat agrees with identity and with the named facts while the name still holds it.
            int held = api.openFile(root, b("file"), false);
            int dir = api.openDirectory(root, b("dir"));
            try {
                long[] first = api.stat(held);
                sameFacts(first, api.statAt(root, b("file")), "stat of a held file");
                check(first[DEV] == api.identity(held)[0] && first[INO] == api.identity(held)[1], "stat == identity");
                sameFacts(api.stat(dir), api.statAt(root, b("dir")), "stat of a held directory");
                check(first[NLINK] == 1, "one name");

                // A stat-only observation opens nothing: a classic record lock of this process survives it.
                Path lockPath = temp.resolve("file");
                String contender = "import errno,fcntl,sys\nf=open(sys.argv[1],'r+b')\n"
                    + "try: fcntl.lockf(f, fcntl.LOCK_EX|fcntl.LOCK_NB)\n"
                    + "except OSError as e: sys.exit(4 if e.errno in (errno.EAGAIN, errno.EACCES) else 2)\nsys.exit(3)\n";
                try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    FileLock lock = channel.tryLock();
                    check(lock != null, "lock taken");
                    for (int i = 0; i < 10; ++i) { api.statAt(root, b("file")); api.stat(held); api.statAt(root, b("fifo")); }
                    check(lock.isValid(), "lock valid after stat calls");
                    check(tool("python3", "-c", contender, lockPath.toString()) == 4, "contender refused while held");
                    lock.release();
                    check(tool("python3", "-c", contender, lockPath.toString()) == 3, "contender succeeds after release");
                }

                // Special bits are in the full mode, not permission bits alone. The sticky bit, because the Nix build
                // sandbox refuses setuid and setgid bits (EPERM from chmod).
                Files.write(temp.resolve("special"), b("special"));
                chmod("1755", temp.resolve("special"));
                chmod("1777", temp.resolve("dir"));
                long[] special = api.statAt(root, b("special"));
                sameFacts(special, jdkFacts(temp.resolve("special")), "statAt special");
                check((special[MODE] & 07777) == 01755, "sticky file mode in full");
                long[] sticky = api.stat(dir);
                sameFacts(sticky, jdkFacts(temp.resolve("dir")), "stat of a sticky directory");
                check((sticky[MODE] & S_ISVTX) != 0, "sticky bit present");
                chmod("0700", temp.resolve("dir"));
                chmod("0600", temp.resolve("special"));

                // A second name, a replacement renamed onto the first name, the last old name unlinked.
                Files.createLink(temp.resolve("second"), temp.resolve("file"));
                long[] linked = api.stat(held);
                check(sameInode(linked, first) && linked[NLINK] == 2, "held inode gains a name");
                sameFacts(api.statAt(root, b("second")), linked, "second name, same facts");
                sameFacts(api.statAt(root, b("second")), jdkFacts(temp.resolve("second")), "JDK second");
                Files.write(temp.resolve("replacement"), b("replacement"));
                long[] replacement = api.statAt(root, b("replacement"));
                Files.move(temp.resolve("replacement"), temp.resolve("file"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
                long[] named = api.statAt(root, b("file"));
                check(sameInode(named, replacement) && !sameInode(named, first), "the name now holds the replacement");
                sameFacts(named, jdkFacts(temp.resolve("file")), "JDK replaced name");
                long[] renamed = api.stat(held);
                check(sameInode(renamed, first) && renamed[NLINK] == 1, "held inode keeps one name");
                sameFacts(renamed, jdkFacts(temp.resolve("second")), "held == remaining name");
                Files.delete(temp.resolve("second"));
                long[] orphan = api.stat(held);
                check(sameInode(orphan, first) && orphan[NLINK] == 0, "held inode has no name");
                check(orphan[MODE] == first[MODE] && orphan[UID] == first[UID], "held mode and owner unchanged");
                check(Arrays.equals(api.read(held, 0, 16), b("content")), "held bytes");
                fails(ENOENT, "statAt", () -> api.statAt(root, b("second")));

                // Refusals: validation before any syscall, then the kernel's.
                for (byte[] bad : new byte[][]{b(""), b("."), b(".."), b("x/y"), b("/x"), {'x', 0}, null})
                    fails(EINVAL, "statAt", () -> api.statAt(root, bad));
                fails(ENOENT, "statAt", () -> api.statAt(root, b("missing")));
                fails(ENOTDIR, "statAt", () -> api.statAt(held, b("x")));
                fails(EBADF, "stat", () -> api.stat(Integer.MAX_VALUE));
                fails(EBADF, "statAt", () -> api.statAt(Integer.MAX_VALUE, b("file")));

                // Failure edges interleaved with success: no descriptor appears, the held ones stay usable.
                long fds = fdCount();
                for (int i = 0; i < 200; ++i) {
                    fails(ENOENT, "statAt", () -> api.statAt(root, b("missing")));
                    fails(EINVAL, "statAt", () -> api.statAt(root, b("x/y")));
                    fails(EBADF, "stat", () -> api.stat(Integer.MAX_VALUE));
                    check(sameInode(api.statAt(root, b("dir")), api.stat(dir)), "success between failures");
                }
                check(fdCount() == fds, "no descriptor leaked by repeated stat failures");
                check(sameInode(api.stat(held), first), "held descriptor still usable");
            } finally { api.close(held); api.close(dir); }
            sameFacts(api.statAt(root, b("control")), control, "untouched control");
            check(controlTimes.equals(Files.readAttributes(temp.resolve("control"), "unix:lastModifiedTime,ctime",
                LinkOption.NOFOLLOW_LINKS)), "control times unchanged");
        });
    }

    // ---------------------------------------------------------------------------------------------------- entries
    /** A whole scan in batches of maxBytes, each batch nonempty until the single empty answer of end. */
    private List<byte[]> scan(int fd, int maxBytes, int maxBatches) throws Exception {
        List<byte[]> names = new ArrayList<>();
        for (batches = 0; ; ++batches) {
            check(batches <= maxBatches, "scan ends within " + maxBatches + " batches");
            byte[][] batch = api.readEntries(fd, maxBytes);
            if (batch.length == 0) return names;
            for (byte[] name : batch) {
                check(name != null && name.length > 0, "a returned name is a nonempty array");
                names.add(name);
            }
        }
    }
    private static Map<String, Integer> multiset(List<byte[]> names) {
        Map<String, Integer> counts = new HashMap<>();
        for (byte[] name : names) counts.merge(hex(name), 1, Integer::sum);
        return counts;
    }
    private static List<String> jdkNames(Path directory) throws Exception {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path path : stream) names.add(path.getFileName().toString());
        }
        return names;
    }
    private static Map<String, Integer> jdkMultiset(Path directory) throws Exception {
        Map<String, Integer> counts = new HashMap<>();
        for (String name : jdkNames(directory)) counts.merge(hex(b(name)), 1, Integer::sum);
        return counts;
    }
    private static boolean utf8(byte[] name) {
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(name));
            return true;
        } catch (CharacterCodingException malformed) { return false; }
    }
    private static Map<String, Integer> withoutRaw(Map<String, Integer> counts, byte[] raw) {
        Map<String, Integer> copy = new HashMap<>(counts);
        copy.remove(hex(raw));
        return copy;
    }

    private void entries() throws Exception {
        group("entries", (temp, root) -> {
            System.out.println("INFO entries.filesystem=" + Files.getFileStore(temp).type());
            int total = 3000;
            Path big = temp.resolve("big");
            Files.createDirectory(big);
            for (int i = 0; i < total; ++i) Files.createFile(big.resolve(String.format("entry-%05d-%s", i, "x".repeat(i % 40))));
            byte[] raw = {'r', 'a', 'w', '-', (byte) 0xff, (byte) 0xfe, (byte) 0x80};
            int bigFd = api.openDirectory(root, b("big"));
            try { api.close(api.createFile(bigFd, raw)); } finally { api.close(bigFd); }
            Files.write(temp.resolve("plain"), b("plain"));

            // The complete unordered scan in small batches, with multiplicity, against the old raw listing and the JDK.
            int fd = api.openDirectory(root, b("big"));
            Map<String, Integer> expected;
            try {
                expected = multiset(Arrays.asList(api.entries(fd, total + 10)));
                List<byte[]> names = scan(fd, 512, total + 1);
                check(batches > 1, "several batches of a small budget: " + batches);
                check(names.size() == total + 1, "every name once: " + names.size());
                check(multiset(names).equals(expected), "scan == old raw entries, with multiplicity");
                check(multiset(names).getOrDefault(hex(raw), 0) == 1, "the raw non-UTF-8 name, as bytes, once");
                check(!utf8(raw), "the raw name is not UTF-8");
                // The JDK decodes the raw name lossily (U+FFFD): compare it by count, every other name exactly.
                Map<String, Integer> jdk = new HashMap<>();
                int lossy = 0;
                for (String n : jdkNames(big)) {
                    if (n.indexOf('\uFFFD') >= 0) ++lossy; else jdk.merge(hex(b(n)), 1, Integer::sum);
                }
                check(lossy == 1, "the JDK iterator also sees one undecodable name");
                check(jdk.equals(withoutRaw(multiset(names), raw)), "scan == JDK iterator, with multiplicity");
                for (int i = 0; i < 3; ++i) check(api.readEntries(fd, 512).length == 0, "repeated end stays empty");
                check(api.readEntries(fd, 1).length == 0, "end even with a budget below any record");
            } finally { api.close(fd); }

            // Two scans on two descriptions, interleaved, each complete; the old entries is independent of both.
            int a = api.openDirectory(root, b("big")), c = api.openDirectory(root, b("big"));
            try {
                List<byte[]> left = new ArrayList<>(), right = new ArrayList<>();
                boolean leftDone = false, rightDone = false;
                for (int round = 0; !(leftDone && rightDone); ++round) {
                    check(round <= total + 2, "interleaved scans end");
                    if (!leftDone) { byte[][] x = api.readEntries(a, 700); leftDone = x.length == 0; left.addAll(Arrays.asList(x)); }
                    if (!rightDone) { byte[][] x = api.readEntries(c, 300); rightDone = x.length == 0; right.addAll(Arrays.asList(x)); }
                    if (round == 5) {
                        check(multiset(Arrays.asList(api.entries(a, total + 10))).equals(expected), "old entries mid-scan");
                        fails(EOVERFLOW, "entries", () -> api.entries(c, 5));
                    }
                }
                check(multiset(left).equals(expected) && multiset(right).equals(expected), "both interleaved scans complete");
            } finally { api.close(a); api.close(c); }

            // A budget too small for the next record is EINVAL, not end; the position stays; a larger budget continues.
            int small = api.openDirectory(root, b("big"));
            try {
                fails(EINVAL, "readEntries", () -> api.readEntries(small, 1));
                fails(EINVAL, "readEntries", () -> api.readEntries(small, 23));
                check(multiset(scan(small, 4096, total + 1)).equals(expected), "complete after too-small refusals");
            } finally { api.close(small); }

            // Dot-only batches continue. linux_dirent64 records are 8-aligned: "." and ".." take 24 bytes each,
            // "abcd" 24, "abcdefgh" 32. "." and ".." lead the listing on this file system (printed above).
            Files.createDirectory(temp.resolve("four"));
            Files.createFile(temp.resolve("four/abcd"));
            int four = api.openDirectory(root, b("four"));
            try {
                byte[][] first = api.readEntries(four, 24); // one record per syscall: two dot-only batches first
                check(first.length == 1 && Arrays.equals(first[0], b("abcd")), "dot-only batches continue to the name");
                check(api.readEntries(four, 24).length == 0, "then end");
            } finally { api.close(four); }
            Files.createDirectory(temp.resolve("eight"));
            Files.createFile(temp.resolve("eight/abcdefgh"));
            int eight = api.openDirectory(root, b("eight"));
            try {
                byte[][] first = api.readEntries(eight, 48); // exactly "." and "..", then the name in the next syscall
                check(first.length == 1 && Arrays.equals(first[0], b("abcdefgh")), "dot-only first batch continues");
                check(api.readEntries(eight, 48).length == 0, "then end");
            } finally { api.close(eight); }
            int eightAgain = api.openDirectory(root, b("eight"));
            try {
                fails(EINVAL, "readEntries", () -> api.readEntries(eightAgain, 24)); // dots consumed, name does not fit
                byte[][] next = api.readEntries(eightAgain, 32);
                check(next.length == 1 && Arrays.equals(next[0], b("abcdefgh")), "post-EINVAL position is the name");
                check(api.readEntries(eightAgain, 32).length == 0, "then end");
            } finally { api.close(eightAgain); }
            Files.createDirectory(temp.resolve("empty"));
            int empty = api.openDirectory(root, b("empty"));
            try {
                check(api.readEntries(empty, 4096).length == 0, "an empty directory is end at once");
                check(api.readEntries(empty, 4096).length == 0, "and stays end");
            } finally { api.close(empty); }

            // Budget, descriptor and type refusals.
            int plain = api.openFile(root, b("plain"), false);
            try {
                for (int bad : new int[]{0, -1, Integer.MIN_VALUE})
                    fails(EINVAL, "readEntries", () -> api.readEntries(root, bad));
                fails(ENOTDIR, "readEntries", () -> api.readEntries(plain, 4096));
                fails(EBADF, "readEntries", () -> api.readEntries(Integer.MAX_VALUE, 4096));
                fails(EBADF, "readEntries", () -> api.readEntries(-1, 0)); // the descriptor is validated first
            } finally { api.close(plain); }

            // Unlink during a scan: no snapshot, but no invented, malformed or repeated name and an end.
            Path mut = temp.resolve("mut");
            Files.createDirectory(mut);
            List<String> created = new ArrayList<>();
            for (int i = 0; i < 600; ++i) { String n = "m-" + i; Files.createFile(mut.resolve(n)); created.add(n); }
            Map<String, Integer> original = jdkMultiset(mut);
            int m = api.openDirectory(root, b("mut"));
            int abandoned = api.openDirectory(root, b("mut"));
            try {
                List<byte[]> seen = new ArrayList<>(Arrays.asList(api.readEntries(m, 512)));
                check(!seen.isEmpty(), "first batch before the unlinks");
                check(api.readEntries(abandoned, 512).length > 0, "the abandoned scan has begun");
                for (int i = 0; i < created.size(); i += 2) Files.delete(mut.resolve(created.get(i)));
                seen.addAll(scan(m, 512, 601));
                for (Map.Entry<String, Integer> e : multiset(seen).entrySet()) {
                    check(original.containsKey(e.getKey()), "no invented name");
                    check(e.getValue() == 1, "no repeated name");
                }
            } finally { api.close(m); api.close(abandoned); }
            int fresh = api.openDirectory(root, b("mut"));
            try {
                check(multiset(scan(fresh, 512, 601)).equals(jdkMultiset(mut)), "a fresh open starts at the beginning");
            } finally { api.close(fresh); }

            // Failure edges interleaved with success, a sentinel descriptor held throughout.
            int sentinel = api.openDirectory(root, b("four"));
            long[] sentinelFacts = api.stat(sentinel);
            int plainAgain = api.openFile(root, b("plain"), false);
            try {
                long fds = fdCount();
                for (int i = 0; i < 200; ++i) {
                    fails(ENOTDIR, "readEntries", () -> api.readEntries(plainAgain, 4096));
                    fails(EINVAL, "readEntries", () -> api.readEntries(root, 0));
                    fails(EBADF, "readEntries", () -> api.readEntries(-1, 4096));
                    int once = api.openDirectory(root, b("eight"));
                    try {
                        fails(EINVAL, "readEntries", () -> api.readEntries(once, 24));
                        check(api.readEntries(once, 4096).length == 1, "success between failures");
                    } finally { api.close(once); }
                }
                check(fdCount() == fds, "no descriptor leaked by repeated listing failures");
                sameFacts(api.stat(sentinel), sentinelFacts, "sentinel descriptor usable");
            } finally { api.close(plainAgain); api.close(sentinel); }
        });
    }

    // ----------------------------------------------------------------------------------------------------- search
    private void search() throws Exception {
        group("search", (temp, root) -> {
            long uid = effectiveUid();
            check(uid != 0, "the search group needs an unprivileged user (search-only ancestors are void for root)");
            Path outer = temp.resolve("outer");
            Path inner = outer.resolve("inner");
            Files.createDirectories(inner.resolve("a/b/c/d"));
            Files.write(inner.resolve("payload"), b("payload"));
            Files.createDirectory(outer.resolve("locked"));
            Files.write(outer.resolve("plain"), b("plain"));
            Files.createSymbolicLink(outer.resolve("link"), Path.of("inner"));
            Files.setPosixFilePermissions(outer.resolve("locked"), PosixFilePermissions.fromString("-wx------"));
            Files.setPosixFilePermissions(outer, PosixFilePermissions.fromString("-wx------"));
            String base = temp.toString();
            try {
                int fd = api.openRootSearch(b(base + "/outer/inner"));
                try {
                    int flags = fdFlags(fd);
                    check((flags & O_PATH) == 0 && (flags & O_ACCMODE) == O_RDONLY, "final descriptor readable, not O_PATH");
                    check((flags & O_DIRECTORY) != 0 && (flags & O_NOFOLLOW) != 0 && (flags & O_CLOEXEC) != 0, "final flags");
                    sameFacts(api.stat(fd), jdkFacts(inner), "final directory is the leaf");
                    Map<String, Integer> listed = multiset(scan(fd, 4096, 4));
                    check(listed.equals(Map.of(hex(b("payload")), 1, hex(b("a")), 1)), "leaf listed");
                    int payload = api.openFile(fd, b("payload"), false);
                    try { check(Arrays.equals(api.read(payload, 0, 16), b("payload")), "leaf file read"); }
                    finally { api.close(payload); }
                } finally { api.close(fd); }
                fails(EACCES, "openRoot", () -> api.openRoot(b(base + "/outer/inner")));
                int deep = api.openRootSearch(b(base + "/outer/inner/a/b/c/d"));
                try { sameFacts(api.stat(deep), jdkFacts(inner.resolve("a/b/c/d")), "deep leaf"); }
                finally { api.close(deep); }

                int slash = api.openRootSearch(b("/"));
                try {
                    int flags = fdFlags(slash);
                    check((flags & O_PATH) == 0 && (flags & O_ACCMODE) == O_RDONLY, "/ readable, not O_PATH");
                    sameFacts(api.stat(slash), jdkFacts(Path.of("/")), "/ is the root directory");
                    check(multiset(scan(slash, 65536, 1 << 16)).containsKey(hex(b(temp.getName(0).toString()))),
                        "/ lists its children");
                } finally { api.close(slash); }

                // Refusals, each with the errno of the open that failed.
                Map<String, Integer> refusals = new java.util.LinkedHashMap<>();
                refusals.put(base + "/outer", EACCES);               // unreadable final directory
                refusals.put(base + "/outer/locked", EACCES);
                refusals.put(base + "/outer/link", ENOTDIR);         // symlinked final component
                refusals.put(base + "/outer/link/a", ENOTDIR);       // symlinked intermediate
                refusals.put(base + "/outer/plain", ENOTDIR);
                refusals.put(base + "/outer/plain/x", ENOTDIR);
                refusals.put(base + "/outer/missing", ENOENT);
                refusals.put(base + "/outer/missing/inner", ENOENT);
                for (String bad : new String[]{"relative", "", "/.", "/..", "//", "//x", base + "/", base + "/./outer",
                    base + "/../x", base + "//outer", base + "/outer/inner/"}) refusals.put(bad, EINVAL);
                for (Map.Entry<String, Integer> r : refusals.entrySet())
                    fails(r.getValue(), "openRootSearch", () -> api.openRootSearch(b(r.getKey())));
                fails(EINVAL, "openRootSearch", () -> api.openRootSearch(new byte[]{'/', 0}));
                fails(EINVAL, "openRootSearch", () -> api.openRootSearch(new byte[]{'/', 'x', 0, 'y'}));
                fails(EINVAL, "openRootSearch", () -> api.openRootSearch(null));

                // Repeated refusals after several ancestors are open, interleaved with success; a sentinel stays usable.
                int sentinel = api.openRoot(b(base));
                long[] sentinelFacts = api.stat(sentinel);
                try {
                    long fds = fdCount();
                    for (int i = 0; i < 100; ++i) {
                        for (Map.Entry<String, Integer> r : refusals.entrySet())
                            fails(r.getValue(), "openRootSearch", () -> api.openRootSearch(b(r.getKey())));
                        fails(EACCES, "openRoot", () -> api.openRoot(b(base + "/outer/inner")));
                        api.close(api.openRootSearch(b(base + "/outer/inner/a/b/c/d")));
                    }
                    check(fdCount() == fds, "no ancestor descriptor leaked");
                    sameFacts(api.stat(sentinel), sentinelFacts, "sentinel descriptor usable");
                    check(api.kind(sentinel, b("outer")) == PosixNative.DIRECTORY, "sentinel resolves names");
                } finally { api.close(sentinel); }
            } finally {
                Files.setPosixFilePermissions(outer, PosixFilePermissions.fromString("rwx------"));
                Files.setPosixFilePermissions(outer.resolve("locked"), PosixFilePermissions.fromString("rwx------"));
            }
        });
    }

    // ------------------------------------------------------------------------------------------------------- link
    private void link() throws Exception {
        group("link", (temp, root) -> {
            System.out.println("INFO link.uid=" + effectiveUid() + " fs.protected_hardlinks=" + protectedHardlinks());
            Files.write(temp.resolve("source"), b("source-bytes"));
            long[] source = jdkFacts(temp.resolve("source"));
            api.linkNew(root, b("source"), b("destination"));
            long[] s = api.statAt(root, b("source")), d = api.statAt(root, b("destination"));
            check(sameInode(s, d) && sameInode(s, source), "two names, one inode");
            check(s[NLINK] == source[NLINK] + 1 && d[NLINK] == s[NLINK], "link count increased");
            sameFacts(d, jdkFacts(temp.resolve("destination")), "JDK destination");
            api.unlink(root, b("source"), false);
            check(Arrays.equals(Files.readAllBytes(temp.resolve("destination")), b("source-bytes")), "bytes outlive the source");
            check(api.statAt(root, b("destination"))[NLINK] == source[NLINK], "count back after the unlink");

            // Existing destinations: a distinct file, a symlink to a sentinel, a dangling symlink, a directory.
            Files.write(temp.resolve("a"), b("A"));
            Files.write(temp.resolve("b"), b("B"));
            Files.write(temp.resolve("sentinel"), b("S"));
            Files.createSymbolicLink(temp.resolve("slink"), Path.of("sentinel"));
            Files.createSymbolicLink(temp.resolve("dlink"), Path.of("nowhere"));
            Files.createDirectory(temp.resolve("dir"));
            String[] names = {"a", "b", "sentinel", "slink", "dlink", "dir"};
            Map<String, long[]> before = new HashMap<>();
            for (String n : names) before.put(n, api.statAt(root, b(n)));
            for (String target : new String[]{"b", "slink", "dlink", "dir", "a"})
                fails(EEXIST, "linkNew", () -> api.linkNew(root, b("a"), b(target)));
            for (String n : names) sameFacts(api.statAt(root, b(n)), before.get(n), "unchanged " + n);
            check(Arrays.equals(Files.readAllBytes(temp.resolve("a")), b("A")), "a bytes");
            check(Arrays.equals(Files.readAllBytes(temp.resolve("b")), b("B")), "b bytes");
            check(Arrays.equals(Files.readAllBytes(temp.resolve("sentinel")), b("S")), "sentinel bytes");
            check(Files.readSymbolicLink(temp.resolve("slink")).equals(Path.of("sentinel")), "symlink target");
            check(!Files.exists(temp.resolve("nowhere"), LinkOption.NOFOLLOW_LINKS), "dangling target not created");

            // A symlink source is linked itself, never followed.
            api.linkNew(root, b("slink"), b("hard"));
            long[] hard = api.statAt(root, b("hard"));
            check((hard[MODE] & S_IFMT) == S_IFLNK && sameInode(hard, before.get("slink")), "link of the symlink itself");
            check(hard[NLINK] == 2, "the symlink has two names");
            sameFacts(api.statAt(root, b("sentinel")), before.get("sentinel"), "symlink target not linked");
            check(Files.readSymbolicLink(temp.resolve("hard")).equals(Path.of("sentinel")), "same target text");
            api.linkNew(root, b("dlink"), b("hard-dangling"));
            check(sameInode(api.statAt(root, b("hard-dangling")), before.get("dlink")), "dangling symlink linked itself");

            // Kernel and validation refusals.
            fails(ENOENT, "linkNew", () -> api.linkNew(root, b("missing"), b("x")));
            fails(EPERM, "linkNew", () -> api.linkNew(root, b("dir"), b("x")));
            for (byte[] bad : new byte[][]{b(""), b("."), b(".."), b("x/y"), b("/x"), {'x', 0}, null}) {
                fails(EINVAL, "linkNew", () -> api.linkNew(root, bad, b("x")));
                fails(EINVAL, "linkNew", () -> api.linkNew(root, b("a"), bad));
            }
            fails(EBADF, "linkNew", () -> api.linkNew(Integer.MAX_VALUE, b("a"), b("x")));
            int file = api.openFile(root, b("a"), false);
            try { fails(ENOTDIR, "linkNew", () -> api.linkNew(file, b("a"), b("x"))); } finally { api.close(file); }
            fails(ENOENT, "statAt", () -> api.statAt(root, b("x")));

            // Failure edges interleaved with success, a sentinel descriptor held throughout.
            int sentinel = api.openDirectory(root, b("dir"));
            long[] sentinelFacts = api.stat(sentinel);
            long fds = fdCount();
            try {
                for (int i = 0; i < 200; ++i) {
                    fails(EEXIST, "linkNew", () -> api.linkNew(root, b("a"), b("b")));
                    fails(EINVAL, "linkNew", () -> api.linkNew(root, b("a"), b("..")));
                    fails(ENOENT, "linkNew", () -> api.linkNew(root, b("missing"), b("x")));
                    api.linkNew(root, b("a"), b("again"));
                    api.unlink(root, b("again"), false);
                }
                check(fdCount() == fds, "no descriptor leaked by repeated link failures");
                sameFacts(api.stat(sentinel), sentinelFacts, "sentinel descriptor usable");
                sameFacts(api.statAt(root, b("a")), before.get("a"), "a after the repetitions");
            } finally { api.close(sentinel); }
        });
    }

    // -------------------------------------------------------------------------------------------------- protected
    /** On a prepared machine: the own file links, the foreign file is refused by the kernel; nothing else changes. */
    private void protectedLink(String directory, String foreign) throws Exception {
        int before = assertions;
        long uid = effectiveUid();
        System.out.println("INFO protected.uid=" + uid + " fs.protected_hardlinks=" + protectedHardlinks());
        check(uid != 0, "an unprivileged user");
        long fds = fdCount();
        int dir = api.openRootSearch(b(directory));
        try {
            Path foreignPath = Path.of(directory, foreign);
            long[] foreignFacts = api.statAt(dir, b(foreign));
            check(foreignFacts[UID] != uid && (foreignFacts[MODE] & S_IFMT) == S_IFREG, "a regular file of another owner");
            check(!Files.isReadable(foreignPath) && !Files.isWritable(foreignPath), "neither readable nor writable by us");
            long[] dirFacts = api.stat(dir);
            System.out.println("INFO protected.directory.mode=" + Long.toOctalString(dirFacts[MODE] & 07777)
                + " foreign.uid=" + foreignFacts[UID] + " foreign.mode=" + Long.toOctalString(foreignFacts[MODE] & 07777));
            int own = api.createFile(dir, b("own"));
            try { api.write(own, 0, b("own-bytes")); } finally { api.close(own); }
            api.linkNew(dir, b("own"), b("own-link"));
            long[] o = api.statAt(dir, b("own")), l = api.statAt(dir, b("own-link"));
            check(sameInode(o, l) && o[NLINK] == 2 && o[UID] == uid, "the lawful link of the own file");
            fails(EPERM, "linkNew", () -> api.linkNew(dir, b(foreign), b("foreign-link")));
            fails(ENOENT, "statAt", () -> api.statAt(dir, b("foreign-link")));
            sameFacts(api.statAt(dir, b(foreign)), foreignFacts, "foreign file unchanged");
            sameFacts(api.stat(dir), dirFacts, "directory descriptor usable");
        } finally { api.close(dir); }
        check(fdCount() == fds, "descriptors before == after");
        System.out.println("PASS PosixExtensionsProbe group=protected assertions=" + (assertions - before));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || !(args[0].equals("--linked") || args[0].equals("--shared") && args.length >= 2))
            throw new IllegalArgumentException("explicit --shared <absolute library> or --linked required");
        PosixNative api = args[0].equals("--shared") ? PosixNative.shared(args[1]) : PosixNative.linked();
        PosixExtensionsProbe probe = new PosixExtensionsProbe(api);
        // Warm up what the JDK opens once and keeps (random source, process reaper) before descriptors are counted.
        Files.delete(Files.createTempDirectory("posix-jni-extensions-warmup-"));
        tool("true");
        fdCount();
        List<String> rest = Arrays.asList(args).subList(args[0].equals("--shared") ? 2 : 1, args.length);
        if (!rest.isEmpty() && rest.get(0).equals("protected")) {
            if (rest.size() != 3) throw new IllegalArgumentException("protected <directory> <foreign name>");
            probe.protectedLink(rest.get(1), rest.get(2));
            return;
        }
        List<String> selected = rest.isEmpty() ? GROUPS : rest;
        for (String group : selected) {
            switch (group) {
                case "linkage" -> probe.linkage();
                case "metadata" -> probe.metadata();
                case "entries" -> probe.entries();
                case "search" -> probe.search();
                case "link" -> probe.link();
                default -> throw new IllegalArgumentException("unknown group " + group);
            }
        }
        System.out.println("PASS PosixExtensionsProbe groups=" + selected.size() + " assertions=" + probe.assertions);
    }
}

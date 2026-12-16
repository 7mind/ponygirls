import chronicle.posix.PosixProvider$;
import chronicle.posix.PosixUnavailable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import manure.storage.PosixNative;

/**
 * The companion probe of Chronicle's POSIX provider (chronicle/server/src/main/scala/chronicle/posix/PosixProvider.scala),
 * compiled against Chronicle's assembly and run by nix/tests/chronicle-posix-link.nix as a static image built with the
 * server's own image wiring and on the JVM. It is not on the server's classpath and not in its image.
 *
 *   acquire-linked DIR           the provider gives out the bridge and no shared library is mapped (the image)
 *   acquire-shared DIR LIBRARY   the provider gives out the bridge, and LIBRARY is mapped only from then on (a JVM)
 *   refuse CASE                  the provider refuses with that case of PosixPrerequisite, on each of two uses
 *
 * Before it asks, the probe initializes the provider object and finds no bridge library mapped. With the bridge, it opens
 * DIR (an absolute directory of its own) as a root, compares the held descriptor's stat and a named child's statAt with
 * the JDK's attributes of the same paths, reads the root's entries and closes the root; the process holds as many
 * descriptors as before. Refusals are told by their case, never by a message. Any failed observation ends it nonzero.
 */
public final class ChroniclePosixProbe {
    private static final long S_IFMT = 0170000, S_IFDIR = 0040000, S_IFREG = 0100000;
    private static final int DEV = 0, INO = 1, MODE = 3, NLINK = 4;

    private ChroniclePosixProbe() {}

    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError("ChroniclePosixProbe: " + what);
    }

    private static boolean mapped(String library) throws Exception {
        return Files.readAllLines(Path.of("/proc/self/maps")).stream()
            .anyMatch(line -> line.contains("libmanure_posix") || (library != null && line.endsWith(" " + library)));
    }

    private static long descriptors() throws Exception {
        try (var entries = Files.list(Path.of("/proc/self/fd"))) { return entries.count(); }
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    /** The provider object, initialized and not asked: no bridge library may be mapped yet. */
    private static PosixProvider$ provider(String library) throws Exception {
        PosixProvider$ provider = PosixProvider$.MODULE$;
        check(!mapped(library), "a bridge library is mapped before the first use");
        return provider;
    }

    private static void acquire(Path dir, String library) throws Exception {
        check(dir.isAbsolute() && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), "not an absolute directory: " + dir);
        PosixProvider$ provider = provider(library);
        PosixNative bridge = provider.bridge();
        check(bridge == provider.bridge(), "a later use gave out another bridge");
        if (library == null) check(!mapped(null), "a shared library is mapped in the linked runtime");
        else check(mapped(library), "the named library is not mapped after the first use: " + library);

        Path named = dir.resolve("named");
        Files.writeString(named, "named");
        long before = descriptors();
        int root = bridge.openRootSearch(bytes(dir.toString()));
        String[] names;
        long[] held, child;
        try {
            held = bridge.stat(root);
            child = bridge.statAt(root, bytes("named"));
            var entries = new java.util.ArrayList<String>();
            for (byte[][] batch = bridge.readEntries(root, 4096); batch.length > 0; batch = bridge.readEntries(root, 4096))
                for (byte[] name : batch) entries.add(new String(name, StandardCharsets.UTF_8));
            names = entries.toArray(String[]::new);
        } finally {
            bridge.close(root);
        }
        check(descriptors() == before, "the root's descriptor was not closed");
        Map<String, Object> rootFacts = Files.readAttributes(dir, "unix:dev,ino,mode", LinkOption.NOFOLLOW_LINKS);
        Map<String, Object> namedFacts = Files.readAttributes(named, "unix:dev,ino,mode,nlink", LinkOption.NOFOLLOW_LINKS);
        check(held[DEV] == (Long) rootFacts.get("dev") && held[INO] == (Long) rootFacts.get("ino"),
            "the held root is not the directory named: " + Arrays.toString(held) + " " + rootFacts);
        check((held[MODE] & S_IFMT) == S_IFDIR && held[MODE] == (Integer) rootFacts.get("mode"), "the root's mode: " + held[MODE]);
        check(child[DEV] == (Long) namedFacts.get("dev") && child[INO] == (Long) namedFacts.get("ino")
            && child[MODE] == (Integer) namedFacts.get("mode") && child[NLINK] == (Integer) namedFacts.get("nlink")
            && (child[MODE] & S_IFMT) == S_IFREG, "the child's facts: " + Arrays.toString(child) + " " + namedFacts);
        check(Arrays.equals(names, new String[]{"named"}), "the root's entries: " + Arrays.toString(names));
        System.out.println("PASS ChroniclePosixProbe acquired runtime=" + (library == null ? "linked" : "shared")
            + " root=" + Long.toUnsignedString(held[DEV]) + ":" + Long.toUnsignedString(held[INO])
            + " named=" + Long.toUnsignedString(child[DEV]) + ":" + Long.toUnsignedString(child[INO])
            + " entries=" + names.length + " descriptors=" + before);
    }

    private static void refuse(String expected) throws Exception {
        PosixProvider$ provider = provider(null);
        for (int use = 1; use <= 2; use++) {
            try {
                provider.bridge();
                throw new AssertionError("ChroniclePosixProbe: use " + use + " gave out a bridge; expected " + expected);
            } catch (PosixUnavailable refusal) {
                check(refusal.prerequisite().name().equals(expected),
                    "use " + use + " refused with " + refusal.prerequisite().name() + ", not " + expected);
                if (use == 2) System.out.println("PASS ChroniclePosixProbe refused prerequisite=" + refusal.prerequisite().name()
                    + " cause=" + (refusal.getCause() == null ? "none" : refusal.getCause().getClass().getName()));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("acquire-linked")) acquire(Path.of(args[1]), null);
        else if (args.length == 3 && args[0].equals("acquire-shared")) acquire(Path.of(args[1]), args[2]);
        else if (args.length == 2 && args[0].equals("refuse")) refuse(args[1]);
        else throw new IllegalArgumentException("usage: ChroniclePosixProbe acquire-linked DIR | acquire-shared DIR LIBRARY | refuse CASE");
    }
}

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** The probe of the JDK's secure directory streams in Chronicle's static musl image, built with the options, the
  * dlsym object and the corrected JDK class of the real image (nix/pkg/chronicle/native-streams.nix) and run by the
  * check nix/tests/chronicle-native-streams.nix in a fresh directory it names: the operations Chronicle's file root and
  * its transfer command make through a SecureDirectoryStream, and a refused child directory that leaves no descriptor
  * behind. Every expectation that does not hold is printed and the probe exits with status 1. */
public final class NativeStreamsProbe {
    private static final LinkOption[] NOFOLLOW = { LinkOption.NOFOLLOW_LINKS };
    /** How often a regular file in place of a child directory is refused while the open descriptors are counted. */
    private static final int REFUSALS = 1000;
    private static final List<String> failed = new ArrayList<>();

    private static void check(boolean holds, String what) {
        System.out.println((holds ? "ok: " : "FAILED: ") + what);
        if (!holds) failed.add(what);
    }

    /** The descriptors this process holds, counted in /proc/self/fd. */
    private static long descriptors() throws IOException {
        try (Stream<Path> open = Files.list(Path.of("/proc/self/fd"))) {
            return open.count();
        }
    }

    /** The type of the refusal to open the named child of the parent as a directory without following a link; null
      * when it was opened. */
    private static Class<?> refusal(SecureDirectoryStream<Path> parent, String child) {
        try {
            parent.newDirectoryStream(Path.of(child), NOFOLLOW).close();
            return null;
        } catch (IOException e) {
            return e.getClass();
        }
    }

    public static void main(String[] args) throws IOException {
        Path top = Files.createDirectory(Path.of(args[0]));
        Files.createDirectory(top.resolve("held"));
        Files.createDirectory(top.resolve("child"));
        Files.writeString(top.resolve("child").resolve("inside"), "chronicle");
        Files.createDirectory(top.resolve("emptied"));
        Files.writeString(top.resolve("regular"), "chronicle");
        Files.createSymbolicLink(top.resolve("link"), top.resolve("child"));

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(top)) {
            check(stream instanceof SecureDirectoryStream, "Files.newDirectoryStream returns a SecureDirectoryStream");
            if (!(stream instanceof SecureDirectoryStream<Path> secure)) {
                System.exit(1);
                return;
            }
            Set<PosixFilePermission> mode = PosixFilePermissions.fromString("rw-r-----");
            try (SeekableByteChannel created = secure.newByteChannel(Path.of("created"),
                    Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(mode))) {
                created.write(ByteBuffer.wrap(new byte[] { 1, 2, 3 }));
            }
            PosixFileAttributes named = secure.getFileAttributeView(Path.of("created"), PosixFileAttributeView.class, NOFOLLOW)
                .readAttributes();
            PosixFileAttributes byPath = Files.readAttributes(top.resolve("created"), PosixFileAttributes.class, NOFOLLOW);
            check(named.permissions().equals(mode), "a file created through the stream has the mode it was created with");
            check(named.isRegularFile() && named.fileKey().equals(byPath.fileKey()) && named.size() == byPath.size()
                    && named.lastModifiedTime().equals(byPath.lastModifiedTime()) && named.owner().equals(byPath.owner())
                    && named.group().equals(byPath.group()),
                "the attributes read through the stream are those of the file");
            PosixFileAttributes link = secure.getFileAttributeView(Path.of("link"), PosixFileAttributeView.class, NOFOLLOW)
                .readAttributes();
            check(link.isSymbolicLink(), "the attributes of a named symbolic link are the link's, not its target's");

            try (SecureDirectoryStream<Path> held = secure.newDirectoryStream(Path.of("held"), NOFOLLOW)) {
                secure.move(Path.of("created"), held, Path.of("moved"));
                check(Files.notExists(top.resolve("created"), NOFOLLOW)
                        && held.getFileAttributeView(Path.of("moved"), PosixFileAttributeView.class, NOFOLLOW)
                            .readAttributes().fileKey().equals(byPath.fileKey()),
                    "an entry moves between two held directories");
                held.deleteFile(Path.of("moved"));
                check(Files.notExists(top.resolve("held").resolve("moved"), NOFOLLOW), "a file is deleted");
            }
            secure.deleteDirectory(Path.of("emptied"));
            check(Files.notExists(top.resolve("emptied"), NOFOLLOW), "a directory is deleted");

            try (SecureDirectoryStream<Path> child = secure.newDirectoryStream(Path.of("child"), NOFOLLOW)) {
                List<String> entries = new ArrayList<>();
                child.forEach(p -> entries.add(p.getFileName().toString()));
                check(entries.equals(List.of("inside")), "a child directory opened without following lists its entry");
            }
            check(refusal(secure, "link") == FileSystemException.class,
                "a symbolic link in place of a child directory is refused");
            try (SecureDirectoryStream<Path> followed = secure.newDirectoryStream(Path.of("link"))) {
                check(followed.iterator().hasNext(), "the same link is opened when it may be followed");
            }

            check(refusal(secure, "regular") == NotDirectoryException.class,
                "a regular file in place of a child directory is refused");
            long before = descriptors();
            int refused = 0;
            for (int i = 0; i < REFUSALS; i++)
                if (refusal(secure, "regular") == NotDirectoryException.class) refused++;
            long after = descriptors();
            check(refused == REFUSALS, "every one of " + REFUSALS + " regular files in place of a child directory is refused");
            check(after == before, "the open descriptors do not grow over the refusals (" + before + " before, " + after + " after)");
        }
        if (!failed.isEmpty()) System.exit(1);
    }
}

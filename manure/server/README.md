# Manure confined filesystem primitives

**Not a server or durable artifact store. Do not activate storage with this module.**
This slice implements Linux descriptor primitives needed by `manure/CONTRACT.md`
§§6.2–6.3/6.6. It implements neither PostgreSQL metadata nor the complete
publish/ordering/recovery state machine. Successful fsync is not a power-loss test.

## Explicit native boundary

Inject `PosixNative` into `ConfinedDirectory.open(existingRoot, bridge)`. Select
`PosixNative.shared(absoluteLibraryPath)` on the JVM or `PosixNative.linked()` for
the statically linked native executable **at the entrypoint**. There is no ambient
library lookup, public-JDK provider gate, shared/static fallback, pathname-prefix
fallback, reflection or global descriptor/claim registry. A missing native runtime
prerequisite is a failure, not a request to use a weaker backend.

| Primitive | Boundary |
|---|---|
| Root and child traversal | Native fd-relative no-follow opens; every root component must be an existing directory, with no symlink aliases. |
| Physical identity | Native `fstat` dev/ino. Every new directory operation reopens the configured root no-follow, compares identity, then operates through the original pinned fd. |
| Root ownership | Automatically acquired on open, before payload effects: Linux abstract AF_UNIX bind, `manure-` + SHA256(`unsigned-dev:unsigned-ino`). Same physical inode after a rename contends, including with Python. **Scoped to the current Linux network namespace**, not cross-namespace exclusivity. No lockfile/unlink/PID fallback. |
| Directory creation | `mkdirat`, mode 0700. Parents must exist. |
| New regular files | Exclusive create, mode 0600, pinned handle with positional read/write, size and exact ftruncate (shrink/extend). |
| Existing regular files | Native O_PATH pin and type check **before any IO open**, then reopen the pinned fd through trusted procfs and verify final identity/type. Scala access is explicit `ExistingFileAccess.ReadOnly` or `ReadWrite` (no default). FIFO/device rejection must not open them for IO. |
| Durability primitives | Native file/directory fsync and entry rename. POSIX replacement semantics, not no-replace or publish commit. Callers still owe complete ordering and metadata transactions. |
| Cleanup | Native raw-byte enumeration, no-follow kind/open and unlink/rmdir; finite explicit inclusive entry/depth budgets, iterative owned-fd traversal and aggregate raw-name reservation against the entry budget. Symlinks are unlinked, never descended. Failures may leave partial cleanup. |
| Errors | Errno maps to stable `IOException` subtypes and fixed labels, never user paths, payload contents or native strerror. Close errors propagate. |

### Runtime/trust assumptions

Linux with the required syscalls, abstract sockets, and a trusted procfs fd-reopen
facility is required. Current Nix packaging and runtime evidence target x86_64-linux.
All cooperating writers for a data root must share the claim's network namespace.
Mount topology is trusted: no-follow does not forbid bind mounts or nested mounts. The existing-file bridge deliberately uses procfs only to
reopen an already pinned, verified regular inode; it is not an absolute payload-path
fallback. The mount/process namespace and procfs must not be controlled by an
attacker able to replace that facility. Native code verifies the procfs boundary;
absence or failed validation must fail closed. The adapter is not a sandbox against
a same-UID actor moving authorized inodes elsewhere, making hardlinks or mutating
entries concurrently. Structural races can fail, but cannot redirect an operation
through a symlink. Authority follows the opened inode, not a revocable lexical tree.

`RelativeName` accepts nonempty literal Unicode components, rejecting empty, dot,
dot-dot, slash/backslash, NUL and malformed surrogate sequences. There is no URL
decoding, Unicode normalization or reserved-name/manifest policy. Roots require a UTF-8 filesystem filename charset (`sun.jnu.encoding`), must use
the default filesystem and round-trip exactly through their Unicode representation;
a raw invalid-UTF8 UnixPath must not silently select a U+FFFD-named sibling.
Cleanup, unlike the string API, keeps `readdir` names as raw bytes throughout, so
invalid-UTF8 children can be removed without lossy conversion. Root dot components
are rejected before any normalization.

### The orphan pass

`cleanupChildren(directory, keep, maxEntries, maxDepth)` removes from one directory every entry whose name is not
kept, with its tree, and syncs the directory if it removed anything. It enumerates the directory once: more than
`maxEntries` entries is a failure before anything is removed, and each removed tree has the same bounds of its own.
The kept names are encoded once (strict UTF-8: a name with a NUL or a lone surrogate fails the pass before it
removes anything) into a set of raw names, and each entry's `readdir` bytes are looked up in it. Two names are equal
exactly when their bytes are (`Arrays.equals`; the hash is `Arrays.hashCode` of the same bytes and never decides
alone). No name is decoded, so an entry that is not valid UTF-8 equals no kept name and is removed. The scenarios
pin this: a kept name's prefixes, extensions and last-byte neighbours, invalid-UTF8 entries beside the kept names a
decoder would make of them, names with one hash code, a kept name given twice, kept names no entry has, and none.
The pass holds the directory's monitor from its validation to its sync, and every other operation on the root waits
for it. While the kept names' hash codes differ, as those of artifact ids do, that time is linear in the directory's
entries and in the kept names, plus the removals. Kept names that share one hash code share a bucket of the set and
are compared one by one: at worst the scan of every kept name for every entry that the pass made before.

### Handle lifetime

Root operations are serialized. File operations and close are serialized per file.
File handles remain usable after unlink, name replacement and parent/root rename;
no file operation resolves the payload name again. **Root close throws
`OpenFileHandles` while any child handle remains open**, retaining both the pinned
root fd and kernel claim. Close the files and retry root close. This refusal is not
a closed state. No new root can acquire ownership while writable children remain.

Once an actual close starts, the descriptor is consumed exactly once even if Linux
reports a close error: never retry a potentially reused fd. File ownership is released
only after that close attempt completes; root close attempts both its descriptors,
propagates errors (including suppressed errors), and cannot subsequently use them.
Repeated successful/consumed closes are idempotent. Open failures and intermediate
traversal close failures clean up owned descriptors without unsafe unlink-by-name.
This lifetime accounts for bridge-owned files only. Future metadata connections and
background workers must participate in the root-scoped lifecycle before publication
or recovery can safely release ownership.

## Identical JVM/native behavior contracts

`FilesystemBehavior` is a plain Scala **test-scope** scenario registry with no MUnit
calls. `ConfinedDirectorySuite` registers those scenarios with MUnit on the JVM;
`FilesystemCapabilityProbe` executes the exact same scenarios in a standalone JVM
or actual static native process. The probe exits **0** only after every scenario
passes; there is no old `REFUSED`/exit-2 gate. It exposes no server routes and uses
synthetic temporary storage (plus read-only `/dev/null` type rejection).

The 37 active, specified/regression-origin scenarios cover literal Unicode and
malformed-input policy, IO/EOF/ranges/size/truncate, fsync/mkdir/rename, safe existing read/write
and readonly handles, symlink roots/ancestors/parents/leaves, root replacement,
pinned file lifetime, no release on failed root close, raw invalid-UTF8 cleanup and
root rejection, exact/exceeded cleanup bounds and a 1500-level tree, the orphan pass's kept names and entry bound, close idempotence, sanitized errors,
actual FIFO/device rejection, cross-process contention and forced-death release,
and two-direction Python-stdlib claim interoperability through inode rename.
Special-file tests execute in killable children with 15-second deadlines; readiness
output and process waits are bounded. These are controlled real-OS
**Behavioral-Active × Blackbox/Effectual × Good-Communication** contracts, not fake
OS race simulations, exhaustive concurrent-race tests or complete storage recovery
tests. Pure name vectors are BA. No business-logic consumer exists to dual-test;
add a hand-written dummy and shared repository tests when that application seam exists.

The Scala suites run in the `manure-backend` check (`scripts/verify manure`) and in the
inner loop as `manure/scripts/test.sh jvm`. To run the scenarios directly, work inside
the pinned backend shell, with Python 3, coreutils `mkfifo`, trusted
procfs and `/dev/null` available. MUnit requires exactly one explicit environment
boundary: `MANURE_POSIX_LIBRARY=/absolute/path/libmanure_posix.so`. The standalone
probe requires loader arguments (never environment precedence):

```sh
# CP is the exported manureStorage/Test/fullClasspath, including Java + test classes.
MANURE_POSIX_LIBRARY=/absolute/libmanure_posix.so \
  java --enable-native-access=ALL-UNNAMED -cp "$CP" \
  org.junit.runner.JUnitCore manure.storage.ConfinedDirectorySuite
java --enable-native-access=ALL-UNNAMED -cp "$CP" \
  manure.storage.FilesystemCapabilityProbe --shared /absolute/libmanure_posix.so
/path/to/actual-static-manure-filesystem-probe --linked
```

Internal `--try-root`, `--hold-root` and `--reject-existing` suffixes are only
subprocess controls for parent-owned test fixtures. Shared JVM children use the
current Java home/classpath and explicit shared library; native children execute
the same actual executable with `--linked`. The Python leg uses only stdlib kernel
claims, not the existing application's metadata or recovery machinery.

## Regression history

The raw invalid-UTF8 root regression is fixed by the pre-open exact Path roundtrip
check, and the 1500-level cleanup regression (a StackOverflowError) by iterative fd
ownership, with no recursion or catch-and-ignore workaround. Child readiness scans
bounded output for its exact marker instead of failing on JVM warning output. JVM
runs do **not** establish static-native acceptance, power-cut consistency or live
deployment; the native leg is below.

The orphan pass compared every entry of the directory with one kept name after another: a time square in the
number of artifacts, spent inside the directory's monitor. It looks each entry up in a set of the kept names'
bytes instead ("The orphan pass" above). `CleanupMeasurement`, in the test sources, times the pass through
`ConfinedDirectory` and the bridge over a directory that it makes itself in the shape of `live/`. It is a
measurement, not a test: no suite and no probe runs it, and it asserts no time; its Scaladoc has the command.
It holds that directory by a descriptor and creates and removes nothing by a path; it refuses a parent in which
another user could replace an entry (one that group or others can write without the sticky bit) before it makes
anything. `CleanupMeasurementGuards`, beside it, shows those guards at work on disposable fixtures.
On ext4, on the JVM, with every entry kept, the best of three passes (2026-12-02, 1-minute load 49 to 64 on 128
processors): 10,000 entries 310 ms before and 13 ms after; 31,623 entries 2.97 s and 40 ms; 100,000 entries
33.0 s and 140 ms, of which the enumeration alone is about 50 ms; 650,001 entries, the service's bound, 0.6 to
1.4 s after (not measured before). With half of 10,000 entries removed: 508 ms and 238 ms, about 45 µs for each
removed tree of a directory and a file.

## Integrated native acceptance

The `manure-posix-acceptance` check builds the glibc shared JNI library and musl static
archive, compares regenerated JNI headers with the Java ABI, checks that the static-musl
probe has no interpreter and no dynamic dependency, and executes the `FilesystemBehavior`
contracts on that ELF; `ConfinedDirectorySuite` runs the same contracts on the JVM in
`manure-backend`. The `manure-direct-jni` check runs the direct JNI assertions against the
production shared library with `-Xcheck:jni` (strict and sanitizer runs:
[`native-tests/README.md`](native-tests/README.md)). Mandatory existing-device rejection
uses `/dev/null`; the owned-device `mknod` fixture is optional and reported as unavailable
when the host refuses it. Build-only hosted registration is isolated behind an exact
Graal CE 25.5.5.0.3 guard and invokes that Java home's tools. Both checks are members of
`scripts/verify manure`; individually:

```sh
nix build .#checks.x86_64-linux.manure-posix-acceptance
nix build .#checks.x86_64-linux.manure-direct-jni
```

This proves these primitives on the tested filesystem/runtime, not complete publish
durability, PostgreSQL coordination, deployment acceptance or support on every mount.

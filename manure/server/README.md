# Manure confined filesystem primitives

**Not a server or durable artifact store. Do not activate storage with this module.**
This slice implements Linux descriptor primitives needed by `manure/CONTRACT.md`
§§6.2–6.3/6.6. It implements neither PostgreSQL metadata nor the complete
publish/ordering/recovery state machine. Successful fsync is not a power-loss test.
The JNI bridge it calls (`PosixNative`, `NativeFailure`, `posix_native.c` with its generated
header, the build-only `PosixLinkFeature`) is the shared primitive module `shared/posix-jni`
(sbt `posixJni`); the confinement policy, root claims, leases and scenarios stay here.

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
The pass holds the directory's monitor from its validation to its sync, and every other directory operation on the
root waits for it, as does a body of an exclusive lease; a body of a shared lease is entered beside it and waits
only at a directory operation of its own ("The root lease and its two kinds"). While few kept names share a hash code, that time is linear in the directory's entries and in the kept
names, plus the removals. Artifact ids are random: two of them can share a hash code (there are 2^32 of those),
but only by chance. Kept names that share one hash code share a bucket of the set and are compared one by one: at
worst the scan of every kept name for every entry that the pass made before.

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

### The root lease and its two kinds

`ConfinedDirectory.lease()` reserves the root for a service's lifetime: the directory refuses to close while a
lease is open (`OpenRootLeases`), and `RootLease.run` validates the root (the directory is open and its configured
path still names the inode it was opened with) before it runs its body. The lease has a kind, given when it is made
(`lease(kind)`; `lease()` makes the exclusive one) and fixed for its life:

| | `RootLeaseKind.Exclusive` | `RootLeaseKind.Shared` |
|---|---|---|
| `run` | holds the lease's monitor and, inside it, the directory's, across the validation and the body: one body at a time, and none beside another thread's directory operation | validates by the same check without the directory's monitor and holds the lease shared: bodies beside each other, and beside a directory operation in progress |
| A second entry by the thread inside a body | the monitors' own re-entry | admitted, also while a `close` waits; the entrant is the thread object itself, whatever `equals` its class defines |
| `close` | waits for the body in progress (the lease's monitor) | holds the lease alone: it marks the lease as closing, then waits, and returns only after every body in progress has ended. A thread that is not counted in by the mark is refused at once (`ClosedChannelException`); one that was counted in before it is a body in progress. Asked from inside a body of the lease, or with the directory's monitor held (as inside a body of an exclusive lease of the same directory), it is refused (`IllegalStateException`) and changes nothing |
| File work | serialised by the body | each directory operation is still one `synchronized` call of the directory with its own validation; the callers keep apart the bodies whose file work must not interleave |

The exclusive kind is the lease as it was before it had kinds. The shared one is for a store whose unit of work
makes its statements inside the body, where the exclusive kind would run one unit at a time. The service's wiring
asks for the kind with the store it selects (`StorageWiring.lease`, `RootDirectories.resource`): PostgreSQL's asks
for the exclusive kind, no store that asks for the shared one is wired yet, and the in-memory legs of the backend's
contract suites run once more under it. Under either kind the validation is a check at an instant: a body that is inside when the root is replaced
is refused at its next entry and at its next directory operation, not interrupted. Ask for a shared lease's
`close` from outside every body and with no monitor held: it waits for the bodies in progress holding whatever its
caller holds, so it must not be asked with anything held that such a body needs. That is a rule for callers; the
lease refuses only what it can see (its own body, its directory's monitor). It covers every monitor of the
caller's, a `ConfinedFile`'s included (a closer that holds `file.synchronized` waits for ever for a body blocked in
`file.write` on it), and a body of another lease, which the caller then has to keep in one order with this one.
A close that was interrupted while it waited sets the interrupt again last, after it has given the count back and
left the lease. That is what the lease calls; the runtime's wait may call more. On a native image a monitor's wait
that was signalled and is then interrupted takes the monitor again and, holding it, calls `interrupt` of the waiting
thread's own class (Substrate VM's `JavaMonitorConditionObject.await`, read in `lib/svm/builder/svm.src.zip` of the
pinned GraalVM; HotSpot's wait calls nothing of the thread's). So a second rule for callers: **the thread that asks
for a shared `close` is not of a class whose `interrupt` or `isInterrupted` waits or throws.** The service keeps it
by closing a shared lease from a thread of class `java.lang.Thread` that it starts for the close
(`RootDirectories.close` in `manure/backend`). The Scaladoc of `SharedRootLease` states each invariant of the root
and what keeps it, the locks and their order, and both rules.

## Identical JVM/native behavior contracts

`FilesystemBehavior` is a plain Scala **test-scope** scenario registry with no MUnit
calls. `ConfinedDirectorySuite` registers those scenarios with MUnit on the JVM;
`FilesystemCapabilityProbe` executes the exact same scenarios in a standalone JVM
or actual static native process. The probe exits **0** only after every scenario
passes; there is no old `REFUSED`/exit-2 gate. It exposes no server routes and uses
synthetic temporary storage (plus read-only `/dev/null` type rejection).

The 52 active, specified/regression-origin scenarios cover literal Unicode and
malformed-input policy, IO/EOF/ranges/size/truncate, fsync/mkdir/rename, safe existing read/write
and readonly handles, symlink roots/ancestors/parents/leaves, root replacement,
pinned file lifetime, no release on failed root close, raw invalid-UTF8 cleanup and
root rejection, exact/exceeded cleanup bounds and a 1500-level tree, the orphan pass's kept names and entry bound, close idempotence, sanitized errors,
actual FIFO/device rejection, cross-process contention and forced-death release,
two-direction Python-stdlib claim interoperability through inode rename,
and the root lease's two kinds.
The lease scenarios run threads of their own and assert nothing by letting time pass: a thread hands over through a
latch, and "it waits" is the thread's state, read (blocked at a monitor, or waiting without a bound). The 9 seconds a
hand-over is waited for only end a scenario whose lease is wrong with a failure, where it would hang otherwise: each
scenario runs on a daemon thread that its case waits 27 seconds for, so a lease that blocks anything fails that case
and the cases after it run. For both kinds: the claim retained without an open file, a body's second entry and one
more while a `close` waits for the body, a root replaced under a body that is inside. For the shared kind: a second
body beside the first, a body entered and ended while the directory's monitor is held (what every directory operation
holds), `close` after every body in progress, two threads that are equal to each other told apart, a `close` asked
with the directory's monitor held refused, and an interrupted `close` whose thread overrides `interrupt` (an override
that needs the directory's monitor, and one that throws). For the exclusive kind: a second body, a body beside a held directory
operation, and another thread's directory operation beside a body, each observed to wait.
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
bytes instead ("The orphan pass" above). The pass was measured before and after, through `ConfinedDirectory` and
the bridge on the JVM, over a directory in the shape of `live/` on ext4, with a program that is not kept in the
tree. The best of three passes, and at 650,001 entries the range of two passes, on 2026-12-02 at a 1-minute load
of 49 to 64 on 128 processors:

| Entries of the directory | Before | After |
|---|---|---|
| 10,000, all kept | 310 ms | 13 ms |
| 31,623, all kept | 2.97 s | 40 ms |
| 100,000, all kept | 33.0 s | 140 ms |
| 650,001, all kept (the service's bound) | not measured | 0.6 to 1.4 s |
| 10,000, half of them removed | 508 ms | 238 ms |

Of the 140 ms at 100,000 entries the enumeration alone is about 50 ms; each removed tree of a directory and a
file costs about 45 µs.

## Integrated native acceptance

The `manure-posix-acceptance` check builds the glibc shared JNI library and musl static
archive, compares regenerated JNI headers with the Java ABI, checks that the static-musl
probe has no interpreter and no dynamic dependency, and executes the `FilesystemBehavior`
contracts on that ELF; `ConfinedDirectorySuite` runs the same contracts on the JVM in
`manure-backend`. The `manure-direct-jni` check runs the direct JNI assertions against the
production shared library with `-Xcheck:jni` (strict and sanitizer runs:
[`native-tests/README.md`](native-tests/README.md)). Mandatory existing-device rejection
uses `/dev/null`; the owned-device `mknod` fixture is optional and reported as unavailable
when the host refuses it. Build-only hosted registration (`scripts/posix-jni-image.sh`) is
isolated behind an exact Graal CE 25.5.5.0.3 guard and invokes that Java home's tools. Both checks are members of
`scripts/verify manure`; individually:

```sh
nix build .#checks.x86_64-linux.manure-posix-acceptance
nix build .#checks.x86_64-linux.manure-direct-jni
```

This proves these primitives on the tested filesystem/runtime, not complete publish
durability, PostgreSQL coordination, deployment acceptance or support on every mount.

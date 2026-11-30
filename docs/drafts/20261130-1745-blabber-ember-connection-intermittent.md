# Blabber: the intermittent failure of EmberSuite's disconnect case: mechanism, verdict, options

Diagnosis only: no product code and no test was changed. Case: `blabber.http.EmberSuite`, "a client that disconnects
from a long poll leaves no waiter behind, without the pull's time passing"
(`blabber/server/src/test/scala/blabber/http/EmberSuite.scala:78`), which failed once in the Nix check `blabber-jvm` on
commit `a63c10a2` (2026-11-30 17:12 UTC) with `java.lang.AssertionError: never reached: the connection is forgotten` at
line 91 after 30.219 s.

## 0. Result in short

- **Mechanism.** The case compares the listener's connection count with a baseline, `others`, that contains the idle
  pooled connection of the fixture's JDK `HttpClient`. The case's last use of the fixture object that holds that client
  is the construction of its last wait; while the wait polls, the client is unreachable. A garbage collection in that
  interval makes the JDK client shut down and close its pooled connection (with this JDK 25 the server saw the
  connection's end 0.6 ms to a few milliseconds after the collection). The server forgets that connection, correctly.
  When this and the removal of the raw connection fall between two polls of the wait (2 ms apart), the polls see 2
  and then 0 connections, never 1, and the map stays empty: `count == others` is false for the whole 30 s.
- **Reproduced** with the unmodified `EmberSuite` in the check's suite order, without artificial pressure: 2 failures
  in 880 fresh JVMs (0 in 240, 2 in 640), both with a young collection that began 3.8 ms and 4.7 ms after the raw
  socket's end of input was seen, the client connection's end of input 0.8 ms after the collection's end, and the two
  removals 0 ms and 1.0 ms apart. With young collections about every 71 ms: 30 of 400 (the case alone), and 37 of 400
  in a recording copy of the case against 0 of 400 when one added line keeps the client referenced. The two other
  cases that end with the same wait (lines 93 and 128) fail the same way: 51 of 200 and 13 of 200.
- **Verdict.** A defect of the test (the fixture does not own the lifetime of a connection the assertion counts, and
  the assertion does not name the connection it is about). No defect of `Connections` or of how the server finishes a
  connection was found: in 3,160 runs both connections were removed when their clients closed them. Nothing happens in
  production: the collection that matters is the test JVM's, acting on the test's own client. Today's changes do not
  touch the mechanism; they can only move where a collection falls.
- **The same assertion also errs the other way**: it was satisfied while the raw connection was still registered
  (unforced: once in 400 runs of the case's copy and in 55 of 200 runs of the case at line 93, both under collection
  pressure; and forced), and with the raw connection never forgotten it is satisfied after 29.86 s by the client's own
  keep-alive expiry (forced, section 4.3). As written, the last step of the case cannot report the regression it names.
- **Recommendation** (section 7): no connection in the listener's map that the case does not own (setup in process,
  as `LiveSuite` does, then `count == 0`), or else an assertion on the raw connection's own entry; and the fixture
  owning its client. All are within the timing rule of `AGENTS.md`.

## 1. Scope, method, status of the facts

- **Tree.** Commit `a63c10a2`, branch `agent/ember-intermittent`, plus throwaway instrumentation that is not committed
  (appendix A). `EmberSuite.scala` itself was never edited; rows marked "unmodified" below run it as it is, against
  the `Connections` that carries the trace (events only: no waiting and no reference to the client).
- **Host.** 128 logical processors, 1,574 GiB of memory, shared with other work; my own batches put the load average at
  20 to 68. JDK: GraalVM CE 25.0.5.0.3 (`nix develop .#backend`), the version the check's log names. JVM options: none
  but the ones listed per row (the check sets only `-Duser.home`); so G1, initial heap 2,064 MiB. Libraries as built:
  http4s-ember-server 0.23.38, fs2 3.14.0, cats-effect 3.7.1, munit 1.3.6.
- **Runner.** One sbt run of `blabberServer/testOnly blabber.http.EmberSuite` on the uninstrumented tree (passed). Every
  batch below ran a `main` of the throwaway probe file: suites run by JUnit's `JUnitCore` in the order given, one fresh
  JVM per run, on the classpath sbt exports (`export blabberServer/Test/fullClasspath`). This is not sbt's forked
  runner (`sbt.ForkMain`); see section 8.
- **Observed** (by me, in the runs of section 3): everything in sections 3 and 4 that carries a count, a time or a
  trace line. **Read** (source, not executed step by step): the JDK's `java.net.http` implementation in this JDK's
  `lib/src.zip`; `Connections.scala`, `Http.scala`, `ChatSuite.scala`, `HttpFixture.scala`, `EmberSuite.scala`,
  `LiveSuite.scala` lines 28 to 95. **Recalled, not read** (no sources on this host): the internals of Ember's
  connection loop and of fs2's `parJoin`; nothing below depends on them beyond what the traces show.
- **Inferred**: that the recorded failure of the check had this mechanism (section 5). The check's JVM left no
  collection log.
- **Terms.** *Client*: the `java.net.http.HttpClient` in `EmberSuite.Listening`. *Client connection*: its pooled
  connection, through which the case's `attach` went. *Raw connection*: the `java.net.Socket` of the long poll. *Last
  wait*: `eventually("the connection is forgotten")(server.routes.connections.count.map(_ == others))`. *Gone*: the
  moment the watch has read the raw socket's end of input and the pull's handler is told (trace event `closed: gone`).

## 2. The failure as recorded

`/tmp/storage-ports-members-5-FAILED-a63c10a2.log`, line 1032: the case failed after 30.219 s; `EmberSuite` was the
third suite of the forked JVM (after `WebRootSuite`, 3.0 s, and `PostgresDeclaredIdsSuite`, 0.6 s), the case its third.
The five other cases took 8.1 s together (8.6 s in my quiet sbt run): the check's JVM was about as fast as mine.

One number matters later: a passing case lasts at least 1.0 s more than its work, because Ember waits its shutdown
timeout (`withShutdownTimeout(1.second)`) for the client connection, which is still open (sbt run, JUnit XML: 2.44,
1.75, 1.16, 1.32, 1.23, 1.89 s for the six cases; in 240 quiet runs the client connection was released 1,004 to
1,039 ms after the raw one). The recorded failure has 30 s for the wait and 0.22 s for everything else, which leaves
no room for that second: no connection can have been open when the case ended.

## 3. Reproduction: runs and counts

All on this host, 2026-11-30 17:45 to 18:27 UTC. "Pressure": `-Xmn32m` and a thread of the runner that allocates
256 MiB/s, which gives a young collection about every 71 ms (pauses of 4.0 ms at the median, 9.8 ms at the 90th
percentile); nothing forces where a collection falls. "Failed" is always the case's own
`never reached: the connection is forgotten`; there was no other failure.

| Id | What ran in each fresh JVM | Pressure | JVMs at once | Runs | Failed |
|---|---|---|---|---|---|
| sbt | sbt `testOnly blabber.http.EmberSuite`, no instrumentation | none | 1 | 1 | 0 |
| q1 | `WebRootSuite`, then `EmberSuite` cases 1 to 3, unmodified | none | 10 | 240 | 0 |
| ci1 | `WebRootSuite`, `PostgresDeclaredIdsSuite` (owned fixture), `EmberSuite` cases 1 to 3, unmodified: the check's order | none | 10 | 240 | 0 |
| ci2 | the same | none | 16 | 640 | **2** |
| g1 | the case alone, unmodified | yes | 16 | 400 | **30** |
| g2 | `EmberSuite` cases 1 to 3, unmodified | yes | 16 | 200 | 0 |
| p1 | recording copy of the case, alone, bound of the last wait 5 s | yes | 12 | 400 | **37** |
| p2 | the same copy, with one line that keeps the `Listening` referenced until the last wait has ended | yes | 12 | 400 | 0 |
| hot1 | recording copy, 60 times in one JVM | none | 4 | 240 iterations | 0 |
| g4 | the case at line 93 alone, unmodified | yes | 12 | 200 | **51** |
| g6 | the case at line 128 alone, unmodified | yes | 12 | 200 | **13** |
| F1 to F4 | forced interleavings (section 4.3), bound 30 s | forced | 1 | 1 each | as designed |

p1 and p2 ran back to back from one script and differ in that one line.

What the passing runs showed:

- **Quiet, check's order (ci1, ci2; 880 runs).** The raw connection left the map 4.5 to 6.5 ms after "gone" (10th to
  90th percentile; maximum 72 ms). A young collection began inside that interval in 18 runs; in 5 of them it collected
  the client, and the two removals ended 0, 0.34, 0.86, 1.02 and 2.05 ms apart: two failures (0 and 1.02 ms) and three
  passes. In 51 runs a collection began between 16 ms before and 7 ms after "gone": in this order of suites one
  particular young collection of the JVM tends to fall near the case (the one the log numbers 18 in 33 of the 51;
  16, 17, 19 or 20 in 17; 25 once).
- **Quiet, without the PostgreSQL suite (q1).** One collection within 3 s of "gone" in 240 runs; nothing to see and
  nothing failed. Which suites ran before decides where a collection falls.
- **Warm JVM (hot1).** The last wait lasted 0.4 ms at the median (maximum 6.7 ms); its first poll still saw both
  connections in 74 of 240 iterations; the raw connection left the map 0.08 ms before the wait began at the median,
  at most 5.1 ms after. Cold (p1, p2: the case is the first thing the JVM does), the first poll saw both connections
  in 800 of 800 runs and the raw connection left 4.5 to 14.5 ms after the wait began (10th to 90th percentile). The
  interval in which a collection can hit is long when the code that finishes a connection has run rarely or never,
  as in the check, where the case is the third of a JVM a few seconds old.
- **Under pressure, cases 1 to 3 (g2).** 28 runs with a collection inside the interval, 3 with the two removals
  within 2.5 ms, no failure: after two cases the finishing path is warm and the interval is 6.5 ms at the median,
  against 20 ms in g1.
- **The two other cases (g4, g6).** Same message, same signature in all 64 failures: a young collection begun between
  the raw socket's end of input and the raw connection's removal, the client connection's end of input 1.7 to 2.9 ms
  after the collection's end, the two removals at most 1.6 ms apart (median 42 microseconds). The case at line 93
  keeps its raw connection longest, 39 ms at the median after "gone" (in the run I read, the 380 bytes read ahead went
  to Ember first and the release began 28 ms later), and fails most often.

## 4. The mechanism, fact by fact

### 4.1 The chain

1. **`others` is 1, and it is the client connection.** In 1,040 recorded runs of the copy `others` was 1 and the only
   key in the map was the connection the `attach` had come through. In the 2,120 runs of the unmodified suite the
   listener of the case under study (in g4 and g6: of their own case) registered exactly two connections, the
   client's and then the raw one; no key was ever replaced and no release removed another connection's entry.
2. **During the last wait the client is unreachable.** The last expression that mentions `server` is the argument of
   the last wait; the wait itself holds the connections and `others` only. In p1 a poll of the last wait saw the client
   collected (a `WeakReference` to it cleared) in 75 of 400 runs. In p2, where one line after the wait still mentions
   `server`, in 0 of 400, although a collection ran during the wait in 126 of them.
3. **A collection of the unreachable client closes its pooled connection.** Source (this JDK,
   `java.net.http/jdk/internal/net/http/`): `HttpClientFacade` registers a `Cleaner` action on itself
   (`HttpClientFacade.java:60,70`) that wakes the client's selector thread (`HttpClientImpl.facadeCleanup`, line 492);
   that thread ends when the facade is no longer referenced and nothing is pending (`finished`, line 827; checked at
   1298 and 1342), and on its way out closes every pooled connection (`shutdown`, 1198; `stop`, 514;
   `ConnectionPool.stop`, 342). Observed in F1: three forced collections while the fixture was referenced left the
   client and both connections in place; the first collection after the last reference cleared it, the server read
   the client connection's end of input 2.5 ms after the probe saw it cleared, and the client's selector thread was
   gone. Observed in the batches: the server read that end of input 0.6 to 1.0 ms after the end of the collection
   (ci1, 11 runs), 1.2 ms at the median in g2, 2.5 ms in g1.
4. **The server forgets the client connection**, 0.7 to 2.3 ms after reading its end (ci1), about 3 ms in g1 and g2.
   That is `Connections` doing what it is for.
5. **The raw connection is still on its way out.** The 499 is logged before the answer goes back to Ember
   (`Http.app`); the trace then shows Ember's next read, which finds the end of input, and the release: 4.5 to 6.5 ms
   after "gone" in the check's order. The case's last wait can begin inside that time: its first poll saw both
   connections in 800 of 800 cold runs of the copy and in 74 of 240 warm iterations.
6. **Both removals between two polls: the count goes from 2 to 0.** In all 37 failures of p1 the counts the polls saw
   were 2, then 0, with the client collected. In the 32 failures of the unmodified case (g1: 30, ci2: 2) a young
   collection began after "gone" and before the raw connection's removal (32 of 32), the client connection's end of
   input followed its end by 0.8 to 5.4 ms, and the two removals were 0 to 1.35 ms apart (median 70 microseconds in
   g1). The collection itself lines the two up: the raw connection is on its way out when it begins, and its end
   starts the client's shutdown; in the two failures of ci2 both removals followed the end of the pause by 1.0 to
   2.8 ms, in g1 by 2.8 to 10.6 ms.
7. **The map is then empty and `others` is 1**: the wait cannot be satisfied and reports after its bound. The failing
   runs lasted 30 s plus the time of a run that ends with no connection open (g1: 30 s + 4,194 ms at the median,
   against 4,207 ms for passing runs without an open connection and 5,229 and 5,566 ms for the two with one). The
   check's 30.219 s has the same shape.

The two unforced failures in the check's order, times in microseconds after "gone" (trace of `Connections`, lines of
the collection log on the same clock):

    ci2, run 330                                       ci2, run 524
       0  raw: closed: gone                               0  raw: closed: gone
    3423  raw: read: ended eof                         3822  GC(19) Pause Young (G1 Evacuation Pause)
    4710  GC(18) Pause Young (G1 Evacuation Pause)    10742  GC(19) ... 70M->23M(128M) 6.921ms
   11798  GC(18) ... 85M->21M(128M) 7.083ms           11227  raw: read: ended eof
   12653  client: read: direct -> None                11533  client: read: direct -> None
   12770  raw: removed size=1                          13556  raw: removed size=1
   13792  client: removed size=0                       13556  client: removed size=0
   FAILED never reached: the connection is forgotten  FAILED never reached: the connection is forgotten

A failure with the polls recorded (p1, run 67; microseconds after the last wait began):

      -12218  raw: closed: gone
        -857  raw: read: ended eof
        2809  poll 1  count=2  client collected: no
       17473  poll 2  count=2  client collected: yes        (a young collection lies between the two polls)
       19899  client: read: direct -> None
       22347  raw: removed size=1
       23179  client: removed size=0
       24201  poll 5  count=0                               (polls 3 and 4 saw 2; polls 5 to 2,247 saw 0)

### 4.2 The opposite error, unforced

p1, run 310 passed with the raw connection still registered: after a collection both releases began in the same
microsecond, the client connection left first, and poll 4 found one connection, the raw one
(`poll 4 count=1 peers=127.0.0.1:42024`, the raw socket's port). `count == others` held and the case ended; the raw
connection left 0.7 ms later.

In g4, 55 of the 200 runs passed although the client connection left the map first (the map's size at each removal is
recorded with it). The count was 1 only while the raw connection was the one registered, so that is what satisfied
the wait in those runs. The same order did not occur in a passing run of g1, g2, g6, q1, ci1 or ci2.

### 4.3 Forced interleavings

Each is a case of the throwaway probe that checks its own expectation; all four held (bound 30 s).

- **F1, reachability decides.** The case up to the waiting pull; three `System.gc()` while the fixture is referenced:
  client not collected, two connections, selector thread alive. Then nothing references the fixture: collected at the
  first `System.gc()`, the client connection leaves the map, selector thread gone. Raw socket closed and forgotten, and
  the last wait polls 14,396 times over 30.01 s and sees 0 every time: `never reached: the connection is forgotten`.
- **F2, the failing interleaving in the case as written.** A barrier holds the raw connection's release; inside the
  first poll of the last wait the client is collected, its connection leaves the map (33.5 ms), the barrier is lifted
  and the raw connection leaves (35.8 ms). 14,372 polls over 30.00 s: `never reached: the connection is forgotten`.
- **F3, the false pass.** The barrier stays; the client is collected from another fiber while the wait polls. The
  polls see 2, 2, then 1: the case passes at 59 ms with the raw connection registered.
- **F4, a regression goes unreported.** The barrier stays for good (the raw connection is never forgotten) and the
  client stays referenced, so no collection interferes. After 29.84 s the server reads the client connection's end of
  input: the JDK client's keep-alive, 30 s by default, counted from the connection's return to the pool and truncated
  to the second
  (`HttpClientImpl.java:112`, `ConnectionPool.java:416`). Poll 14,291 sees one connection, the raw one, and the case
  passes after 29.86 s. The keep-alive ends before the wait's bound: the bound is 30 s as well and starts later.

## 5. The three hypotheses

| Hypothesis | Predicts | Seen |
|---|---|---|
| (a) the raw connection is never forgotten | count 2 until the client's keep-alive ends, then 1: a pass after 29 to 30 s (F4), and 1 s more at shutdown | never in 3,160 runs: the raw connection always left the map, at most 72 ms after "gone". The record's 30.219 s contradicts it |
| (b) the client connection goes away as well | count 0 for good, no connection open at the end: 30 s plus the case's work | every one of the 133 failures (69 of the case, 64 of the two others); F1, F2 |
| (c) `others` read while something else is connected | a third registration in the case's listener | never in 3,160 runs |

For the recorded failure (b) is an inference: its case, its message (which in that case only the wait at line 91
gives) and the shape of its duration are those of the reproduced failures, the reproduction in the check's order
needed nothing but repetition, and neither other hypothesis occurred.
The trigger inside (b) was a collection in every reproduced failure. The client's keep-alive is the only other way I
found for the client connection to close, and it comes after 29 to 30 s, too late to make a failure.

Rate: 2 in 880 in the check's order here (0.23%; with so few events, between about 0.03% and 0.8%). It depends on
what ran before in the JVM and on the host, so it is not the rate of the check.

## 6. Verdict

- **A defect of the test**, in two parts. (1) Lifetime: the assertion counts a connection whose end the case does not
  control; it ends when a collector notices that the case has stopped mentioning the fixture. (2) Meaning: "the
  connection is forgotten" is checked as "the count is what it was", which a different connection's departure can
  make true (4.2, F3, F4) or make impossible (4.1). The cases at lines 93 and 128 end with the same wait and showed
  the same failure (g4, g6).
- **No defect of the product found.** `Connections` removed each connection after its client closed it, in every run;
  the client connection's removal is the correct answer to the client closing it. In production there is no effect:
  the server's collector does not close connections, and a real client that closes its idle connection is forgotten,
  as it should be.
- **Today's changes.** `EmberSuite.scala` was last changed on 2026-11-28 and `Connections.scala` on 2026-11-27; the
  baseline `others` and the JDK client date from 2026-11-27 (`682f0b92`, `290e3b8c`, `787e9dce`). Blabber's sources
  are the same in `a63c10a2` and in `3e372eb3` (`git diff` over `blabber/` is empty), whose check passed according to
  the task's record. The changes to `HttpFixture.scala` and to the shared
  in-memory account storage do not touch the client, the count or the wait. They can change how much is allocated
  before the case and so where a collection falls (not measured): the probability, not the mechanism.

## 7. Options for a correction

Timing rule of `AGENTS.md`: "It is forbidden to lengthen a test timeout, shorten a production deadline, add retries,
filter cases or relax an assertion in order to obtain a pass."

| | Change | Removes the false failure | Removes the false pass and F4 | Product code | Timing rule |
|---|---|---|---|---|---|
| O1 | The fixture owns its client: built as a resource inside `listening`, acquired after the server, closed on release (`HttpClient` is `AutoCloseable` since JDK 21) | yes: a referenced client is not collected (p2) | no (F4 ran with the client referenced) | none | allowed: nothing of the rule is touched |
| O2 | The assertion names its connection: wait until the raw socket's local address, which is its key in the map, has left it. Needs a read-only accessor on `Connections` beside `count`, `readAhead` and `watching` | yes | yes | one accessor | allowed: the assertion gets stricter, the bound stays |
| O3 | No baseline: the three cases do their setup in process (`server.routes.attach`, `server.routes.post`), so the raw connection is the listener's only one; the last wait becomes `count == 0` | yes | yes | none | allowed: an absolute, stricter assertion |
| O4 | Keep `server` mentioned after the last wait (what p2 did) | yes (0 of 400) | no | none | allowed, but the lifetime stays implicit: the next edit of the case can lose it |
| O5 | Retry the case, a longer bound, `count <= others`, a collection forced before the wait, the case left out | | | | forbidden (retry, timeout, relaxed assertion, filter), or a workaround that leaves both errors |

**Recommendation: O3, and O1 beside it.** O3 removes the cause of both errors without product code and has a precedent
in the same directory: `LiveSuite.scala` lines 66 to 94 set up through `server.routes`, use raw sockets, and end with
`connections == 0`. The first two cases of `EmberSuite` keep the JDK client, which is their subject, and have no count
to compare. O1 makes the client's end a decision of the fixture; released before the server, it should also remove
the 1.0 s that each case now spends in Ember's shutdown timeout (not tried). If a pooled client connection beside the
raw one is meant to be part of these cases, take O2 with O1 instead of O3.

A one-off check of whichever is chosen, not a test to keep: the arrangements of F4 and F2 with the outcomes turned
round. With the raw connection's release held, the last wait must fail; with the client collected during the wait,
it must pass.

## 8. Not verified

- The recorded run itself: no collection log exists for it; its mechanism is inferred (section 5).
- No correction was made or tried, except that p2's one line is O4.
- No batch ran without the trace in `Connections`. The trace adds allocations and microseconds; the recorded failure
  of the check happened without it.
- sbt's forked runner: one quiet run. Where collections fall in a `sbt.ForkMain` JVM running the whole
  `blabberServer/testFull` was not measured; the 0.23% belongs to my runner and this host.
- Collections other than G1 young pauses and `System.gc()`: whether a concurrent cycle's remark closes the client the
  same way was not looked at separately.
- Other JDK versions: the facade's `Cleaner` was read in this JDK only.
- Ember's and fs2's sources: not available here; what the server does between the 499 and the removal is described
  from the trace, not from the code.
- Unrelated and untested: `Connections` keys its map by the peer address alone. Two connections with the same peer
  address to two local addresses of one wildcard listener would share a key. It did not occur (no key was replaced
  and no release removed another connection's entry in the 9,808 registrations traced) and has nothing to do with
  this failure.

## Appendix A: the instrumentation (not committed)

- `Connections.scala`: an event with `System.nanoTime()` and the thread's name at each of: registration (with the
  map's size and whether the key existed), every read through `Watched` with its branch and outcome, the watch's read
  and its result, `closed` asked and gone, release begun, entry removed (size, and whether the entry was its own),
  release ended; a hook before the removal, a no-op unless a forced case sets it; a `peers` accessor. Events are
  written to the file named by `-Dblabber.trace` at JVM exit.
- `EmberProbeSuite.scala` (test sources): the case copied line for line, its last wait with the structure of
  `ChatSuite.eventually` (2 ms between polls, the bound from `-Dprobe.boundMillis`), recording at each poll the peers
  in the map and whether a `WeakReference` to the client is cleared; the fixture copy has that weak reference as its
  one addition; `-Dprobe.keep` adds `Reference.reachabilityFence(server)` after the case; the forced cases F1 to F4;
  and the `main`: `Class` or `Class@part of a case name|...` per argument, optional allocation thread
  (`-Dprobe.garbageMBps`).
- Collection log: `-Xlog:gc,gc+start:file=...:timenanos,uptime` (`timenanos` is the clock of `System.nanoTime()`).
- The client connection is the one in the map when `others` is read, the first registered; the raw connection is the
  one whose peer port is the raw socket's local port.
- The instrumentation, the scripts and the outputs are in `/tmp/ember-intermittent-a63c10a2/` on the host of the runs
  (the patch of `Connections.scala`, `Trace.scala`, `EmberProbeSuite.scala`, the runner and analysis scripts, the files
  of the runs quoted here, and `all-runs.tar.gz` with every run): scratch, not part of the repository, and it may not
  outlive the session.

## Appendix B: commands

    nix develop .#backend --command bash scripts/backend-sbt.sh 'blabberServer/testOnly blabber.http.EmberSuite'
    nix develop .#backend --command bash scripts/backend-sbt.sh 'blabberServer/Test/compile' 'export blabberServer/Test/fullClasspath'
    # CP: that classpath with ${OUT} = target/out, ${CSR_CACHE} = ~/.cache/coursier/v1, ${SBT_BOOT} = ~/.sbt/boot
    # one run (q1; ci1 and ci2 add blabber.http.PostgresDeclaredIdsSuite after WebRootSuite and run inside
    # `with-service-postgres` of .#service-test-fixture-tools, with BLABBER_TEST_JDBC, BLABBER_TEST_DB_USER and
    # BLABBER_TEST_DB_PASSWORD_FILE taken from the fixture's provider.json as blabber/scripts/test-postgres.sh does):
    java -cp "$CP" -Dblabber.trace=N.trace -Xlog:gc,gc+start:file=N.gc.log:timenanos,uptime blabber.http.EmberProbeSuite \
      blabber.http.WebRootSuite \
      'blabber.http.EmberSuite@a long poll over a socket returns|a request larger than the bound|a client that disconnects from a long poll'
    # g1: ... -Xmn32m -Dprobe.garbageMBps=256 ... 'blabber.http.EmberSuite@a client that disconnects from a long poll'
    # p1: ... -Xmn32m -Dprobe.garbageMBps=256 -Dprobe.mode=loop -Dprobe.n=1 -Dprobe.boundMillis=5000 ... blabber.http.EmberProbeSuite
    # p2: p1 with -Dprobe.keep=1;  hot1: -Dprobe.mode=loop -Dprobe.n=60 -Dprobe.boundMillis=5000
    # forced: -Dprobe.mode=forced -Dprobe.boundMillis=30000 -Dprobe.verbose=1 ... blabber.http.EmberProbeSuite

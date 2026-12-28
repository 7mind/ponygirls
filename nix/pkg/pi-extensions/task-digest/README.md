# Task digests

`digestOf(request, executor)` returns `{ text, source: "tail" | "digester", digester?, note? }` for an ended task. **A digest never replaces exit evidence.** Only the observed status and complete log decide what happened. Display this text to an agent; do not parse it or feed it back into task state.

With `digester: null` the text is the last `tailLines` lines within the final `tailBytes` bytes of the log, without terminal controls. A split leading line is dropped; an oversized final line gets an omission marker even with a trailing empty line. Both bounds are required positive integers, also used on fallback. A caller may provide `sanitize` to apply its terminal rendering policy before control stripping. Failure to read the log gives an empty tail with a diagnostic.

## Writing a digester

Put an executable file named for the output format under `.pi/digests/` in the project. For example, save this as `.pi/digests/warnings` and run `chmod +x .pi/digests/warnings`:

```sh
#!/bin/sh
# Show the first ten warnings.
set -eu
warnings=$(grep -m 10 'warning:' "$BG_LOG")
printf '%s\n' "$warnings"
```

- **Input:** environment: `BG_LOG` (path of the complete log), `BG_EXIT` (exit code, empty when a signal ended the task or the code is unknown), `BG_SIGNAL` (signal name or empty), `BG_TIMED_OUT` (`1` or empty), `BG_CWD`, `BG_LABEL`, `BG_STARTED_AT` and `BG_ENDED_AT` (milliseconds since the epoch). Working directory: `BG_CWD`. No stdin.
- **Output:** stdout, UTF-8. Successful output over 12 KiB is cut with a marker within that limit. Time limit: 10 seconds.
- **Failure:** not found, not runnable, non-zero exit, signal, overrun or no visible output: the tail is returned instead. A separate one-line `note` (up to 512 bytes) names the requested digester and reason and may include the first two lines of stderr.
- **Listing:** the first comment line after the shebang is the description shown to agents. Use `#` or `//` within the first 4 KiB. `list(directories)` returns `{ name, source, description }` entries without executing the files.

## Lookup and trust

Names match `[a-z0-9][a-z0-9_-]*`. Search `project` (the project's `.pi/digests/`), `user` (the user's digests directory), then `shipped` (`task-digest/shipped/`). The caller supplies these roots; project and user can be `null`. The first entry shadows all farther entries even if broken or not runnable. Named symlinks may not escape their directory. A slash means an explicit absolute path or a path relative to the task cwd. The caller must approve its real path with `allowPath`.

Import `digestOf` and the types from `../../task-digest/index.ts`. Supply absolute roots, cwd, log path and Node executable. The executor receives the caller's environment overlaid with the eight keys above. Shipped files run through the supplied Node; other programs run directly. `new HostExecutor(signal)` uses no shell and kills the digester process group on timeout or abort. `new MemoryExecutor(response, signal)` records invocations and simulates results for tests.

**Digesters are programs, not trusted data.** Only supply roots, environment and an executor appropriate for the agent. File resolution is not containment and cannot prevent concurrent replacement. The module sets no policy on the files a digester reads: only the executor and its filesystem view enforce that boundary. In particular, logs can refer to files outside the working directory. Do not use the host executor to bypass a task's sandbox.

## Shipped digesters

- `junit` reads existing XML paths named in the log (quote paths containing spaces) and XML files modified since task start under `BG_CWD`. The walk skips `.git`, `node_modules` and symlinks. It shows totals for tests, failures, errors, skipped and time, then failed/errored cases with suite, name, up to six message lines and an omitted count. Aggregate suite totals are not added to their own children. No usable report means fallback.
- `bazel` shows the last invocation's outcome, process summary, executed count, non-passing targets with times and log paths, up to three build error blocks and failed cases from `test.xml` beside `test.log`. Earlier invocations contribute only their outcomes (up to eight, then an omitted count). A test-output frame ends even when its 80-character rule is attached to output or missing before a Bazel failure, testing, found or elapsed-time line. Error blocks retain the first two Java stack frames and count the rest. Sampling, cut blocks and omitted earlier invocations are marked separately; errors before the first invocation ID are discarded as preamble. No recognized outcome means fallback.

The shared Node reader supports a JUnit subset, **not general XML**. It accepts UTF-8, nested suites, direct test cases, attributes, XML references and CDATA, not DTDs or external entities. Unreadable reports are named without discarding other results.

Both scripts sample the first and last 4 MiB of larger logs, mark sampling, stop scanning after about five seconds and bound their own output to 12 KiB. Limits include 20,000 discovery entries, 256 reports, 8 MiB per XML file, 32 MiB total XML and 20 case details. Bazel also bounds retained target rows to 256. Limited results can omit failures: consult the original log.

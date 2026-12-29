# Unattended job monitoring

A monitor that prints nothing alarming is not evidence that the job is fine;
it may be blind. Design each monitor so that blindness is itself an alert.

## A watcher first

Start one read-only process per wait. Prefer the system's blocking command
if it distinguishes success, failure and loss of observation. Next use a
project-maintained watcher, then `wait-until`, and only then write a loop
using the checklist below. Set a deadline and a continuous outage limit.

The governing session starts a background task with a completion notice.
Workers start their own `bg_task` and join with `wait`. Never pipe the
watcher through a command that replaces its exit status. Match task IDs;
notices can arrive late.

For `wait-until` and watchers following this contract, read the exit code
and the last stdout line (JSON). Under a background task the record is the
last line of the task's log; with `> watch.json 2> watch.log` it is in
`watch.json` alone. **No record, no verdict.** Blind is not failed.

Exit | Outcome | Next step
---:|---|---
0 | met | Verify artifacts separately
1 | signal | Check supervision
2 | usage error | Fix arguments
10 | failed | Inspect before retrying
20 | stuck | Investigate progress
30 | deadline | Check the last observation
40 | unavailable | Restore observation

Rehearse the real `wait-until` command with `--deadline-seconds 1
--unavailable-seconds 1`. This gives one poll: 0 or 10 already terminal,
30 observed but not yet, 40 blind. Check `last_poll` and `blind_reason`;
a probe taking longer than the rehearsal deadline times out. Fix blindness
before arming. Keep secrets out of probe stdout: observations can be logged.

Watch the end of a build log for terminal markers. A marker from an earlier
run would count, so the log must be this run's alone. Identical observations
spanning ten minutes mean stuck; a change or blind poll resets the stall timer.

```sh
wait-until --deadline-seconds 21600 --unavailable-seconds 300 \
  --success-regex '^BUILD SUCCESS\r?$' --failure-regex '^BUILD FAILURE\r?$' \
  --stall-seconds 600 -- tail -n 50 build.log
```

Filter a single JSON status object. State mode requires probe exit 0;
missing or unknown states here are blind.

```sh
wait-until --deadline-seconds 3600 --unavailable-seconds 120 \
  --success-regex '^"ready"$' --failure-regex '^"failed"$' --state-regex '^"pending"$' \
  -- jq -e '.state | strings' status.json
```

For a marker in a reliably accessible directory, use exit mode: 0 met,
1 not yet, anything else blind. `test` can mistake inaccessible for absent.

```sh
wait-until --deadline-seconds 900 --unavailable-seconds 90 --exit-code -- test -e published
```

[one case] After 5.4 idle hours the coordinator paid again for its full
context (8.43 USD for 525,000 tokens); prefer small contexts or warm
sessions for long waits.

**Checklist without a watcher:**

## 1. Before arming

- **Credentials.** List every credential each poll uses (CLI sessions,
  kubeconfig exec plugins, OAuth logins, tokens). Compare each expiry with the
  job's projected end plus a margin. Prefer a long-lived token for the job's
  own control or data plane over a short interactive session. **Pass:** no
  credential expires before the job's projected end.
- **Interactive prompts.** A CLI whose session expired may print a login URL
  and wait for its timeout. Run polls non-interactively with a short timeout and
  classify a login prompt as "unavailable".
- **Parser test.** Capture one real response of every command the monitor
  parses and run the parser on it. **Pass:** every field the monitor uses
  (state, done count, failed count) is non-empty and well-typed.
- **Terminal states.** Define success and failure exits from an authoritative
  source (the orchestrator's run state, the job's failed count), not only from
  progress counters.
- **Poll budget.** List calls as a function of fleet size, set a whole-poll
  deadline, and time one attended poll at production size, not canary size.
  Batch lists and rotate a bounded log sample: on one fleet, per-pod event reads
  took 116 s at 14 pods; one events list plus 16 sampled logs, 44 s at 224 pods.

## 2. While running

- **Fail closed by claim.** Classify each read as primary (required for a named
  verdict) or supplementary; never reclassify a primary read to meet a deadline.
  A failed primary read or empty required field makes the verdict unavailable:
  exit (or wake the operator) after a small number of consecutive occurrences,
  never a quiet line. A failed supplementary read is reported and does not blank
  the primary verdict (a disabled quota supplement made every poll UNKNOWN).
- **First poll.** Validate all required primary fields on the first poll and
  exit non-zero if any is empty. Report supplementary coverage separately; a
  disabled or failed diagnostic is not evidence of a clean result.
- **Heartbeat.** Log a timestamp and the last good values on every poll, so a
  reader can tell "nothing happened" from "nothing was observed".
- **Restart inside a probe timeout.** A probe that waits out a restarted backend
  (48 s inside a 180 s timeout) counts no failure. Detect restarts from poller
  identities, attempt counters or process start times changing between readings.
- **Thresholds relative to the historical peak** hid 2 quarantined shards for
  18 h. Alert on any increase of failed or quarantined counts.
- **Partial aggregates.** A total with some sources missing is unavailable, not
  a number: a false stop on "projected free -0.6 TB" with 2 sources unavailable.
- **The monitor's own death** alerts nobody. Use an external heartbeat or
  dead-man check, or note the residual risk and check by hand at every look.
- **Drill** each alert on your own rehearsal objects; prefer a threshold override
  (a free-space margin above the current free space) to a real resource change.
  Revert, then confirm the monitor re-baselines with no alert. Tried once.

## 3. Background commands and their status

- Write the full output to a log file and keep the command's own status:
  `cmd >>"$LOG" 2>&1; rc=$?; …; exit $rc`. A pipeline such as
  `cmd | grep … | tail` prints nothing until the end and returns `tail`'s
  status (use `set -o pipefail` if a pipe is unavoidable).
- Read the log, not a completion notice. Notices can arrive late and for
  earlier attempts; match the task id before acting.

## 4. Recovering from a gap

- Orchestrator logs may be windowed (only the first and last entries
  returned). Reconstruct milestones from timestamps the data plane keeps
  (per-shard markers, output part modification times).
- Calibrate: compare one reconstructed milestone with a value the monitor did
  record, and state the bias of the timestamp (e.g. markers written at a later
  fold step).
- Re-check correctness signals for the gap (maximum failed count ever
  reported, error lines), then replace the monitor before relying on it again.

## Boundaries

- A monitor observes; it does not decide. Changes to the job during the run
  remain operator decisions.
- Read-only side watchers (e.g. a shared quota's free space) follow the same
  rules: authoritative source, heartbeat, explicit stop condition.

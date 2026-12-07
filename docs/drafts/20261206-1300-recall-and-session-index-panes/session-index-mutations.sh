#!/usr/bin/env bash
# Shows that tests of the panes of the session index fail without what they guard: each change below is made in a
# copy of the extension, laid out as its flake check lays it out, and the test that guards it is run there.
#
# usage: session-index-mutations.sh        (from anywhere in the checkout; needs $XDG_RUNTIME_DIR)
#
# Prints, for each change, the test file, how many of its tests failed, and the first that did. Exits 0 where
# every change made at least one test fail.
set -euo pipefail
here=$(dirname "$(realpath "$0")")
scratch=$(mktemp -d "$XDG_RUNTIME_DIR/sx-mutations.XXXXXX")
trap 'rm -rf "$scratch"' EXIT
survived=0
mutation() { # mutation NAME FILE PYTHON_EXPRESSION_OVER_s TEST_FILE
  "$here/session-index-layout.sh" "$scratch/layout" > /dev/null 2>&1
  python3 - "$scratch/layout/ponygirls-session-index/$2" "$3" <<'PY'
import sys
path, change = sys.argv[1], sys.argv[2]
s = open(path, encoding="utf-8").read()
changed = eval(change)
if changed == s: sys.exit(f"the change of {path} changed nothing")
open(path, "w", encoding="utf-8").write(changed)
PY
  local log="$scratch/log"
  (cd "$scratch/layout/ponygirls-session-index" && NO_COLOR=1 timeout 600 node --test --test-reporter=spec "$4" > "$log" 2>&1) || true
  local failed; failed=$(sed -n 's/^ℹ fail \([0-9]*\)$/\1/p' "$log")
  echo "$1: $4: ${failed:-no count} failed; first: $(grep -m1 '^✖' "$log" | cut -c1-110)"
  [ "${failed:-0}" -gt 0 ] || survived=$((survived + 1))
}
mutation 'the index is read also while the switch is off' src/pane-command.ts \
  's.replace("if (!base.enabled) return { ...base, index: { kind: \x27off\x27 } };", "")' tests/panes.test.mjs
mutation 'a pane opens the catalogue as a worker does, which makes it' src/pane-reading.ts \
  's.replace("const catalogue = readCatalogue(asked.root);", "const catalogue = openCatalogue(asked.root);").replace("import { readCatalogue,", "import { openCatalogue, readCatalogue,")' tests/panes.test.mjs
mutation 'a save is not followed by reconcile' src/pane-settings.ts \
  's.replace("          ports.reconcile(ctx);\n", "")' tests/pane-settings.test.mjs
mutation 'a save is not followed by reconcile, in a real session' src/pane-settings.ts \
  's.replace("          ports.reconcile(ctx);\n", "")' tests/pane-session.test.mjs
mutation 'first build while fewer than half of the files were settled' src/panes.ts \
  's.replace("reading.files === reading.neverRead;", "reading.neverRead * 2 > reading.files;")' tests/panes.test.mjs
mutation 'a link at the path of the setting is written through' src/settings.ts \
  's.replace("if (status !== undefined && status.isSymbolicLink()) throw new Error(`${INDEXED_FILE} is a symbolic link, which", "if (false) throw new Error(`${INDEXED_FILE} is a symbolic link, which")' tests/pane-settings.test.mjs
mutation 'a failure of an earlier holder still stands' src/panes.ts \
  's.replace("(reading.lease === null || reading.failure.at >= reading.lease.acquired)", "true")' tests/panes.test.mjs
mutation 'a reading is not ended at its bound' src/asking.ts \
  's.replace("const forget = clock(bound, () => settle({ kind: \x27timed-out\x27, bound }));", "const forget = clock(bound, () => {});")' tests/panes.test.mjs
mutation 'a pane gives its reading twice the bound' src/pane-command.ts \
  's.replace("bound: PANE_READ_BOUND_MILLISECONDS, clock: WALL_CLOCK, signal });", "bound: PANE_READ_BOUND_MILLISECONDS * 2, clock: WALL_CLOCK, signal });")' tests/panes.test.mjs
mutation 'the reason why no value has a figure is said with each value' src/panes.ts \
  's.replace("measure.kind === \x27counted\x27 ? ` · ${formatBytes(measure.bytes[setting])} of text` : \x27\x27}` }));", "measure.kind === \x27counted\x27 ? ` · ${formatBytes(measure.bytes[setting])} of text` : ` · ${unmeasured(measure)}`}` }));")' tests/pane-settings.test.mjs
mutation 'the value list waits for a file read in full' src/panes.ts \
  's.replace("index.reading.withText === 0) return", "filesRead(index.reading) === 0) return")' tests/panes.test.mjs
mutation 'the size on disk leaves the directories of the two indices out' src/pane-reading.ts \
  's.replace("if (entry.isDirectory()) { bytes += bytesUnder(path); continue; }", "if (entry.isDirectory()) continue;")' tests/panes.test.mjs
mutation 'a file without a table is asked of the engine' src/catalogue.ts \
  's.replace("=== undefined || holdsNoTable(path)) return null;", "=== undefined) return null;")' tests/panes.test.mjs
mutation 'a faulty setting still promises the tool' src/panes.ts \
  's.replace(": faulty !== null ? { text: `session_recall is not offered", ": false ? { text: `session_recall is not offered")' tests/panes.test.mjs
mutation 'counts of another value are shown with the row' src/pane-settings.ts \
  's.replace("const ofSetting = (): boolean => place.read.kind !== \x27faulty\x27 &&", "const ofSetting = (): boolean => true ||")' tests/pane-settings.test.mjs
mutation 'the text outside the terminal leaves the reason of a faulty file out' src/pane-settings.ts \
  's.replace("    if (fault !== \x27\x27) lines.push(fault);\n", "")' tests/pane-settings.test.mjs
mutation 'a session reads the setting also when its switch goes off' index.ts \
  's.replace("indexed = wanted ? indexedSetting(agentDirectory) : setting;", "indexed = indexedSetting(agentDirectory);")' tests/pane-session.test.mjs
mutation 'the reading of the search by meaning counts through the engine again' src/meaning-state.ts \
  's.replace("chunks: status.chunks, ...after(),", "chunks: status.chunks - reader.unembedded({ kind: \x27all\x27 }) + reader.unembedded({ kind: \x27all\x27 }), ...after(),")' tests/pane-meaning.test.mjs
mutation "the reader's status is asked although no file of a graph is on disk" src/meaning-state.ts \
  's.replace("return existsSync(directory) && readdirSync(directory).length > 0;", "return true;")' tests/pane-meaning.test.mjs
mutation "the worker's record is read once, before the passages are counted" src/meaning-state.ts \
  's.replace("const recorded = catalogue.embedding();\n        return {", "const recorded = before;\n        return {")' tests/pane-meaning.test.mjs
mutation 'a record that says complete at the end of the reading is taken for complete throughout' src/meaning-state.ts \
  's.replace("completeThroughout: before.complete && recorded.complete && before.changes === recorded.changes", "completeThroughout: recorded.complete")' tests/pane-meaning.test.mjs
mutation 'the fact says embedded what the record does not: the passages now less the count of then' src/panes.ts \
  's.replace("const counted = `${formatCount(recorded.unembedded)} ${complete ? \x27could not be\x27 : \x27not\x27} embedded", "const counted = `${formatCount(chunks - recorded.unembedded)} ${complete ? \x27could not be\x27 : \x27now\x27} embedded")' tests/pane-meaning.test.mjs
mutation 'a positive count of a complete record is said without its age' src/panes.ts \
  's.replace("embedded ${roughAgo(recorded.countedAt, at)}`;", "embedded${complete ? \x27\x27 : ` ${roughAgo(recorded.countedAt, at)}`}`;")' tests/pane-meaning.test.mjs
mutation 'the settings pane asks for the search by meaning too' src/pane-command.ts \
  's.replace("const first = await gather(ctx, mine.abort.signal, false);", "const first = await gather(ctx, mine.abort.signal, true);")' tests/pane-meaning.test.mjs
mutation 'a reading reads the search by meaning whether it is asked or not' src/pane-reading.ts \
  's.replace("if (!asked.meaning) return {", "if (false) return {")' tests/pane-meaning.test.mjs
mutation 'an age of the fact keeps two units from an hour on' src/panes.ts \
  's.replace("return elapsed >= HOUR_MILLISECONDS ? `${Math.floor(elapsed / HOUR_MILLISECONDS)}h ago` : ago(instant, now);", "return ago(instant, now);")' tests/pane-meaning.test.mjs
mutation 'a reading of the search by meaning that throws is no fact' src/panes.ts \
  's.replace("if (meaning.kind === \x27failed\x27) return {", "if (meaning.kind === \x27failed\x27) return null; if (false) return {")' tests/pane-meaning.test.mjs
mutation 'a failure of embedding is no Error fact' src/panes.ts \
  's.replace("if (index.kind === \x27read\x27 && embedding !== null) {", "if (false) {")' tests/pane-meaning.test.mjs
[ "$survived" -eq 0 ] || { echo "$survived changes left every test passing" >&2; exit 1; }

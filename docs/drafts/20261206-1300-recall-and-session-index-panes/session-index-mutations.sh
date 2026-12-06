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
mutation 'first build while fewer than half of the files were read to their end' src/panes.ts \
  's.replace("reading.files === reading.neverRead;", "reading.neverRead * 2 > reading.files;")' tests/panes.test.mjs
mutation 'a link at the path of the setting is written through' src/settings.ts \
  's.replace("if (status !== undefined && status.isSymbolicLink()) throw new Error(`${INDEXED_FILE} is a symbolic link, which", "if (false) throw new Error(`${INDEXED_FILE} is a symbolic link, which")' tests/pane-settings.test.mjs
mutation 'a failure of an earlier holder still stands' src/panes.ts \
  's.replace("(reading.lease === null || reading.failure.at >= reading.lease.acquired)", "true")' tests/panes.test.mjs
mutation 'a reading is not ended at its bound' src/asking.ts \
  's.replace("const timer = setTimeout(() => settle({ kind: \x27timed-out\x27, bound }), bound);", "const timer = setTimeout(() => {}, bound);")' tests/panes.test.mjs
[ "$survived" -eq 0 ] || { echo "$survived changes left every test passing" >&2; exit 1; }

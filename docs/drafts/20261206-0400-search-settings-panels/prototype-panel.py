#!/usr/bin/env python3
"""Prototype of the one change to the shared settings pane that the mockup proposes: a row may be closed in a scope.

usage: prototype-panel.py PI_UI_SRC OUT_DIR

Copies the sources of @ponygirls/pi-ui (nix/pkg/pi-extensions/ponygirls-pi-ui/src) to OUT_DIR and edits the copy of
scoped-settings.ts there. Nothing of the repository is changed. A row whose `closed` is a non-empty text cannot be
set in the selected scope: its HERE cell is a dim dot, the pane offers no key that changes it, and the text stands
where the pane says where the selected scope is stored. Each edit must match the source exactly once; the script
fails when the source has moved on.
"""
import shutil
import sys
from pathlib import Path

EDITS = [
    # The HERE cell: a closed row has no value of its own in this scope.
    ("""    const localCell = (row: ScopedSettingsState['rows'][number]): string =>
      (row.localSet ? plainText(row.localText) : INHERIT) +""",
     """    const closedReason = (row: ScopedSettingsState['rows'][number] | undefined): string =>
      row === undefined ? '' : plainText((row as { closed?: string }).closed ?? '');
    const localCell = (row: ScopedSettingsState['rows'][number]): string =>
      (closedReason(row) !== '' ? CLOSED : row.localSet ? plainText(row.localText) : INHERIT) +"""),
    ("""      const local = row.localSet
        ? theme.fg('text', plainText(row.localText))""",
     """      const local = closedReason(row) !== ''
        ? theme.fg('dim', CLOSED)
        : row.localSet
        ? theme.fg('text', plainText(row.localText))"""),
    # The storage line: the reason replaces it while the closed row is selected.
    ("""      details.push({
        text: fieldTarget !== undefined
          ? `Saved to ${plainText(fieldTarget)}`""",
     """      details.push({
        text: closedReason(selectedRow) !== ''
          ? closedReason(selectedRow)
          : fieldTarget !== undefined
          ? `Saved to ${plainText(fieldTarget)}`"""),
    # The key hints: only keys that apply to the selection.
    ("""    if (selectedRow !== undefined) {
      hintList.push({
        hint: selectedRow.kind === 'value'""",
     """    if (selectedRow !== undefined && closedReason(selectedRow) === '') {
      hintList.push({
        hint: selectedRow.kind === 'value'"""),
    ("""        color: 'dim',
      });

      if (selectedScope.reason !== '') {""",
     """        color: closedReason(selectedRow) !== '' ? 'muted' : 'dim',
      });

      if (selectedScope.reason !== '') {"""),
    ("""const INHERIT = 'inherit';""",
     """const INHERIT = 'inherit';
/** The HERE cell of a row that cannot be set in the selected scope. */
const CLOSED = '·';"""),
]


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    source, out = Path(sys.argv[1]), Path(sys.argv[2])
    shutil.copytree(source, out)
    panel = out / "scoped-settings.ts"
    text = panel.read_text(encoding="utf-8")
    for old, new in EDITS:
        if text.count(old) != 1:
            sys.exit(f"prototype-panel: an edit matches {text.count(old)} times, not once:\n{old}")
        text = text.replace(old, new)
    panel.chmod(0o600)
    panel.write_text(text, encoding="utf-8")


if __name__ == "__main__":
    main()

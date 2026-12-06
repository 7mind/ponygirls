# The panes `/session-index` and `/session-index settings`: as built (unit X4, 2026-12-06)

The design is section 4 of `../20261206-1300-recall-and-session-index-panes.md`, confirmed by the owner with the
figures of the value list counted on the host. The code is `nix/pkg/pi-extensions/ponygirls-session-index/`
(`src/panes.ts`, `src/pane-settings.ts`, `src/pane-command.ts`, `src/pane-reading.ts`); its README, section
"The panes", says what each fact reads.

## Evidence

The real panes, driven as a user in a fixture account with a real worker over invented session files, at 100
and 60 columns: the Manure artifact `c006d1123cb74bbe291cd9edce5f433d` (public, no expiry; tags `evidence` and
`series=session-index-pane`; `manure info c006d1123cb74bbe291cd9edce5f433d` prints its address). It was made at
commit `fb02a539a`, after the review and the coordinator's rulings, with steps 05 to 07 driven again at
`555779e01` (the reason why no value has a figure, said once). It supersedes
`d2c7185e11916397d9e0a0e1056d636b`, `38e8f301cf7831c750a212a822750b6f` (at `dac055063`) and
`46e64bbd59a10782553ae32cf8fc21c2` (at `46ba480e7`), which have the words of before. The scripts:

- `session-index-evidence.sh HELPERS OUT` (with `session-index-evidence-fixture.mjs` and `crop.py`): 24 steps a
  width, each as a picture and as text, an RPC run and two print runs;
- `session-index-evidence-page.py OUT SITE TRIAL.txt`: the page.

The author read the text of every capture and could not look at the pictures.

## The trial on the host's own session files

`session-index-layout.sh DIR`, then `session-index-trial.mjs build` and `measure` (numbers only; the index stood
in a private directory under `$XDG_RUNTIME_DIR` and was removed). The real worker built the index of 13,403
session files under the default setting in about 28 minutes at its lowest priority (load 35 to 90). The trial
was run twice, before and after the first round of review; the figures are of the second run.

| | counted by the worker | census (`session-census-results.md`) |
|---|---|---|
| `none`: the conversation of every session | 0.50 GB | about 0.5 GB |
| `main sessions`: with the activity of main sessions | 2.14 GB | about 2.1 GB |
| `every session`: with all activity | 10.02 GB | about 10 GB |

Opening a pane, 20 rounds at load 35 to 55: the session's own process was busy for 1.5 ms (median; 5.1 ms at
the longest); the pane had its facts after 461 ms (797 ms at the longest), of which the reading's own process is
nearly all. The same reading inside one process, which the panes do not do, took 227 ms (350 ms at the longest).
The status facts as numbers: 13,403 of 13,403 session files read in full, 13,382 with text in the figures,
nothing waiting, the worker `waiting` with its lease renewed 0.7 s before the reading, no failure recorded,
2.47 GB on disk.

## Where the words differ from the note, and why

The catalogue that units X2 and X3 built holds less than the mockup assumed; the coordinator confirmed each.

1. **`first build`** stands exactly while no pass has begun or no file was settled yet, then `indexing`. The
   catalogue records the setting when a pass begins and nothing when one ends, so "before any pass has ended"
   cannot be read. The Worker fact has no count of its own: `Indexed` carries the numbers.
2. **`Error`** reads `failed 4m ago: <reason>`, not `indexing stopped …`: the catalogue keeps its last failure
   only, never clears it, and records one for a single file too, after which the worker goes on. It is shown
   while nobody holds the lease or it is not older than the present holder's taking of the lease. A second
   `Error` is a worker of this session that ended by itself, with whether another is started. After a failed
   pass the worker gives the lease up and tries again by itself: no `stopped after a failure · tries again
   when a session starts`.
3. **A change of the setting** has no `changed from …`: the catalogue does not hold the earlier value. `Indexes`
   says where the worker's last pass began under another value; `Waiting` and the settings row's note give
   what `progress` has: files and bytes to read, files whose activity is to add (with the bytes to read again)
   or to remove. No `3.1 GB of 7.7 GB left`.
4. **Freshness** is `lease renewed 2s ago` in every state; `looked at the session files 2s ago` is not recorded.
   A lease not renewed for 30 s reads as expired.
5. **`this session's worker holds the lease (pid N)`** and `another session's worker …`, not `this process` and
   `another Pi process`: the holder is a worker, a child of a session's process. Rows are `session files`, not
   `sessions`: two files can carry one session id.
6. **The value list** has no time to build and no size on disk: nothing on the host measures either for a
   value that is not the current one. Its figures are the worker's counts; with the switch off for the session
   it reads `not read: the session index is off in this session`, since off reads nothing; a reason why no
   value has a figure is said once for the three. Where files wait
   its title reads `counted in 3,180 session files; 9,875 of 13,055 have more to read`, not `counted in 3,180
   of 13,055 session files`: a file is in the figures from its first text on, also while more of it waits.
7. **`Indexed`** reads `N of M session files in full · … of text counted for this setting`: the count is of the
   files with nothing left to read, and the figure is what the setting indexes of the text seen in any file,
   which is what the index holds only while no activity waits to be added or removed.
8. **Sizes** are in the shared binary units (`GiB`, `MiB`), as the other panes show them.
9. **A reading that is late** shows `not read in time` in place of the facts: both panes read the catalogue in
   a process of their own, under a bound of 2 s.
10. **The description of `Activity indexed`** does not say what answers say meanwhile: the tool answers under
    the value that its session last read, which need not be the one the pane shows. It says what is left
    (`The activity of N session files is still to be removed.`), and only where the value the row shows, a
    staged choice included, is the value the index was read for.
11. **A faulty file of the setting.** The descriptions of both rows say: `While the file of Activity indexed is
    faulty, a session whose switch is on keeps its tool and its worker as they are until the file is repaired
    or a value is saved; switching off is carried out at once.` `State` of a session that has no tool then
    reads `session_recall is not offered: while session-index-activity.json is faulty this session keeps its
    tool and its worker as they are`.

# waymark

The route sheets of the Harrowfell Ramblers: one file per route, the figures computed from the GPS recording, a
Markdown sheet per route for the members' board.

Python 3.14, standard library only (`.python-version`). Nothing to install: run the commands from the repository
root.

## Layout

- `routes/<slug>.toml`: a route (`title`, `grade` on the T1 to T6 scale, `track`, optional `huts`, `summary`, and
  `exposure` for anything graded T4 or harder); `routes/retired/` holds routes that are no longer published
- `tracks/<slug>.gpx`: the recording a route's figures come from
- `huts/<slug>.toml`: a hut; `huts/seasons.toml`: opening dates, written by the hut registry's `hutreg`
- `site.toml`: the club's name and the contact address in the footer of every sheet
- `lib/waymark/`: the code; `vendor/gpxtiny/`: the GPX reader we vendor
- `t/`: the tests
- `inbox/` (not in Git): recordings from the club's GPS device that are not yet the track of a route
- `out/` (not in Git): the built sheets

## Commands

    bin/waymark list                      # slug, grade, title
    bin/waymark check                     # what is wrong with the route files
    bin/waymark sheet larch-ridge-loop    # one sheet on standard output
    bin/waymark build                     # every sheet and the index, into out/
    bin/test                              # the tests: offline, under a second
    bin/fresh-build                       # tests, check and build from a pristine tree, before sheets go to the board

## Conventions

- Commit subjects start with the area: `routes: …`, `sheet: …`, `huts: …`, `check: …`, `docs: …`.
- A change to the code comes with a test in `t/`.
- `bin/test` and `bin/waymark check` pass before a commit.

## Publishing

The built sheets go to the members' board with `boardctl` (the board's own command, not part of this repository).
Its key is in `site.local.toml`, which Git ignores.

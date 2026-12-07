# The status pane `/session-index`: one fact for the search by meaning (a mockup to confirm)

Status (2026-12-07): a mockup. Nothing of it is built, and no source of an extension is changed. The session index
is gaining a search by meaning (unit X5, in build: the worker embeds the conversation through the embedding
service of the account's search settings, keeps a graph of the vectors as a file, and `session_recall` gains the
mode `hybrid`). It has no switch of its own. This note proposes what the status pane says of it: one new fact,
`Meaning`, after `Waiting`. The settings pane does not change, and the pane gains no key and no tab.

The mockup is the Manure artifact `d8bd6f9fd509d94412e51f30c1e46613` (public, no expiry; tags `mockup` and
`series=session-index-meaning-facts`; `manure info d8bd6f9fd509d94412e51f30c1e46613` prints its address). It
shows the whole pane in six states at 100 and 60 columns, each also as text.

## What each state shows, and from which datum

The data are those of X5's brief, point 7, with its amendment: one function for a root, read in the reading's own
process as the pane's other facts are, which makes nothing and sends no request.

1. **No service configured**: `off · no embedding service in the search settings`. From: whether a service is
   configured.
2. **Configured, nothing embedded**: `0 of 84,512 passages embedded · mode hybrid has nothing to rank with yet`.
   From: the passages of the conversation and how many have a vector.
3. **Embedding**: `211,400 of 339,004 passages embedded · model nomic-embed-text-v1.5, 768 wide · graph of
   208,896 vectors saved 40s ago · 2,504 not in it yet`. From: the same counts; the model the index adopted, its
   name and width; what the saved graph holds, when it was saved, and how many stored vectors it lacks.
4. **Complete**: `339,004 passages embedded · model nomic-embed-text-v1.5, 768 wide · graph of 339,004 vectors
   saved 3m ago`. From: the worker's record that the embedding is complete.
5. **The service fails**: as 3, its first segment in the colour of attention. From: the same, and the last
   failure of embedding.
6. **Another model**: `embedding again under another model · 2,048 of 339,004 passages embedded · model bge-m3,
   1,024 wide · no graph saved under it yet`. From: see the next section.

- The order of the segments is fixed: how far the embedding is, what stands in its way, the model, the graph. A
  segment whose datum is not there is left out. At 100 columns the fact is two lines at most; at 60 each segment
  is a line of its own and none is cut. A model's name longer than 24 characters is cut with `…`.
- **State 3**: the Worker fact reads `… · embedding · lease renewed 2s ago`. The landed pane shows a `doing` it
  does not know as the worker wrote it, so the word needs no change of the pane.
- **State 5**: the failure is an `Error` fact, first, in the form the pane has (`embedding failed 2m ago:
  <what was recorded>`), and the title reads `attention`. `Meaning` goes on saying how much is embedded, which is
  what the mode ranks meanwhile.
- **State 2** is drawn during a first build: the worker indexes before it spends a step on vectors.
- The numbers are in the pane's forms: counts with thousands separators, ages as `40s ago` and `3m ago`.

## What the function would have to give that its brief does not name

1. **State 6 needs to know that the vectors are being made anew.** After the index has adopted the other model,
   "the model adopted, the passages, those with a vector" look exactly like state 3 at its start. The words
   `embedding again under another model` are true only if the function says so: for example the model that the
   saved graph was made under (it differs from the adopted one), or a mark that the worker sets when it adopts
   another model. Without that, state 6 reads as state 3, which is not false. The earlier model's name is not
   shown: one name is enough to act on.
2. **When a failure of embedding stands.** The catalogue's failure of indexing is its last one and is never
   cleared, and the landed pane shows it only while it is not older than the present holder's taking of the
   lease. The failure of embedding needs a rule too: the simplest is that the worker clears it with its next
   step that the service answers.

## What the fact deliberately does not show

- The embedding service's address, its name or anything of its configuration: only whether one is configured.
- The size of the graph on disk: `Index` carries the size of everything under the index's directory.
- A percentage, a rate or a time left: nothing measures a rate, and the two counts say how far it is.
- The earlier model's name in state 6, and the number of vectors that were discarded.
- Anything of a question: the pane never asks the service, so it cannot say that the service answers now.
- The worker's last count of passages without a vector, with its age, beside the exact count: one of the two.

## Open choices for the owner

1. **The label.** Drawn: `Meaning`. The other: `Hybrid`, the name of the mode in the tool.
2. **The count.** Drawn: the passages that have a vector, counted when the pane opens (`211,400 of 339,004
   passages embedded`). X5's amendment prices that count at about 0.7 s at this host's size, which the pane's
   reading would pay out of its bound of 2 s (it takes about 0.5 s today). The other: the worker's own last count
   with its age (`127,604 of 339,004 passages without a vector, counted 40s ago`), which costs nothing and is
   what the tool's answers say.
3. **The graph's size.** Drawn: not in the fact. The other: `graph of 208,896 vectors, 612 MiB, saved 40s ago`,
   which makes the fact three lines at 100 columns in its longest states.

## How the mockup was made

The directory of this note's name holds the sources, made as those of the mockup that the owner confirmed for
this pane (`20261206-1300-recall-and-session-index-panes/`).

- `mock/index.ts`, an extension for the mockup only: `/mock-meaning STATE` draws the real `FactsView`. The facts
  around the new one are the landed pane's own (`statusFacts` of the session index) over a state that the file
  invents; the new fact, and the `Error` fact of state 5, are drawn by the mock.
- `capture.sh` builds Pi and the extensions from this checkout, makes an account under `$XDG_RUNTIME_DIR`, drives
  Pi in a private tmux server at 100 and 60 columns, and removes the account. `page.py` builds the page.

Limits: every number, name and time is invented; no index, no session file and no embedding service was read
or asked. A picture is tmux's grid of cells, not a terminal's pixels. The author read the text of each capture
and could not look at the pictures.

## As built (unit X6, 7 December 2026)

The owner confirmed the mockup with the label `Meaning`, the worker's last count with its age, and no words of
its own for a change of model. The fact is built in `src/panes.ts` of the session index (`meaningFact`), read by
`readPane` of `src/pane-reading.ts`. Evidence of the real pane in a fixture account, at both widths, with the
print run's text and the reading's cost: Manure artifact `599f71a38765a7878586e835bc28d72a` (public; it
supersedes `e6e9d26bee888d1ace295e9d61f410df` and `312aa7b5527878acf6085d660a4632e2`, made before the reviews'
corrections; made by
`session-index-meaning-evidence.sh` and `session-index-meaning-page.py` of
`20261206-1300-recall-and-session-index-panes/`).

The words, in the order of the segments:

- no service: `off · no embedding service in the search settings`
- search settings unreadable: the reader's reason, for example
  `the account's search settings cannot be read (not-json)`
- not counted yet:
  `N passages · how many have a vector is not counted yet · mode hybrid has nothing to rank with yet`
- counted, no file of a graph on disk:
  `N passages · U not embedded 40s ago · mode hybrid has nothing to rank with yet`
- embedding:
  `N passages · U not embedded 40s ago · model M, D wide · graph of G vectors saved 30s ago · K not in it yet`
- complete: `N passages embedded · model M, D wide · graph of G vectors saved 3m ago`
- complete, but the worker wrote its record while the pane read:
  `N passages · 0 not embedded 40s ago · model … · graph …`
- complete, some cannot be embedded:
  `embedding complete · N passages · U could not be embedded 40s ago · model … · graph …`
- a failure stands: first an `Error` fact `embedding failed 2m ago: <reason>`, the title `attention`;
  `Meaning` as above
- the reading of it failed: `could not be read · <reason>`

Differences from the mockup, each with its reason:

1. **The count.** The mockup: `211,400 of 339,004 passages embedded`. Built: `339,004 passages · 127,604 not
   embedded 40s ago`. The owner chose the worker's last count; the record is of the passages without a vector
   and of when, and "embedded" by subtraction would state more than the record supports. The passages of now
   and the count of then are two segments, the age with the count: the count is no part of the passages, and
   after session files were removed the fact can read `88 passages · 178 not embedded 40s ago`. The length is
   the mockup's: the passages, the count and the model fit one line at 100 columns.
2. **The count is up to a minute behind.** While it embeds, the worker counts again at most once a minute; where
   no worker embeds (a failing service, no session) the count keeps its age. The graph's segments say what is
   there now.
3. **Before the worker has counted**: `N passages · how many have a vector is not counted yet`, where the
   mockup's state 2 read `0 of 84,512 passages embedded`: nothing is counted then.
4. **Complete with a saved graph that lacks vectors**: `… · graph of 1,024 vectors saved 13s ago · 9,776 not in it
   yet` can stand in a complete index, because the worker saves the graph at its own times; the mockup's state 4
   showed a graph that held everything.
5. **Another model than before** (the mockup's state 6): no words of its own, by the owner's choice. The worker's
   one request that is answered as another model is a failure it records, so for one step of the worker the
   pane has `Error  embedding failed …: the embedding service answers as another model than the one the index
   adopted`; when the worker has adopted the model the fact reads as for any index with no graph saved yet.
6. **The failure's reason** is the worker's recorded text (`the embedding service answered with status 503`),
   not the mockup's invented one.
7. **Not in the mockup**: `embedding complete · N passages · U could not be embedded 40s ago`; `N passages · 0
   not embedded 40s ago` where the record says complete but did not say so throughout the pane's reading
   (`N passages embedded` is said only where the record said complete before the passages were counted and
   after, with no write between, as a question of the tool checks it); `the saved graph cannot be
   used (<reason>)`; the reason why the service or the graph's addon is unavailable, in the place of `mode
   hybrid has nothing to rank with yet`; `could not be read`.
8. **The Worker fact's word `embedding`** is shown as the mockup has it, with no change of the pane: a word of
   the worker that the pane does not know is shown as written. The evidence does not capture it: the worker
   renews its lease with that word between requests, and the evidence holds a request.
9. **The ages of this fact have one unit from an hour on** (`2h ago`, where the pane's other facts read `2h 13m
   ago`): the count with its age then stays one line of 60 columns. With the mockup's figures the fact is two
   lines at 100 columns at any age; a model's name of over 21 characters with a width of four digits, or counts
   of a million and more, or the reason why the service cannot be asked as the adopted model, make it three.
11. **No model while no file of a graph is on disk.** The engine tells the adopted model only together with a
   count of the vectors newer than the mapped graph, which without a graph is every vector (0.7 s at the
   owner's size). The pane does not pay that: in that state the fact ends with `mode hybrid has nothing to rank
   with yet`, as the mockup's state 2 did. Where a file is on disk and cannot be used, the engine is asked and
   the count is paid: the pane cannot tell that state before the engine has looked.
12. **The settings pane** asks for nothing of the search by meaning and reads the catalogue alone, as before.
10. **The fact does not say how many of the vectors outside the saved graph a question leaves out** (those beyond
   4,096; the function's `lacking`): `M not in it yet` is all of them.

`saved T ago` is shown. The engine names the saved graph's file to nobody; `meaningState` learns it from the one
size that the engine's reader asks of that file before it maps it, and takes the file's modification time. Where
the reader asked the size of no file or of several, the age is left out and the fact reads `graph of N vectors
saved`. The engine is not changed.

The reading: the search settings, the catalogue's record (before the passages are counted and again after),
and, only where a file of a graph is on disk, the engine reader's `status()`. The engine's count of the passages
without a vector is not called. `status()` counts the vectors newer than the mapped graph.

On the evidence's fixture (10,800 passages, 31 MiB on disk, a graph of 1,024 vectors mapped and 9,776 vectors
newer than it), 20 openings: the session's own process busy 1.2 ms (median; 4.7 ms longest); the facts after
239 ms (256 ms longest), the reading's process included; the same reading inside one process 24 ms (36 ms
longest), against 1.3 ms for the catalogue alone. The reading on the owner's index is the coordinator's to
measure: `session-index-trial.mjs measure` reads the search by meaning only with `--account` naming an agent
directory whose search settings name the embedding service.

# The status pane `/session-index`: one fact for the search by meaning (a mockup to confirm)

Status (2026-12-07): a mockup. Nothing of it is built, and no source of an extension is changed. The session index
is gaining a search by meaning (unit X5, in build: the worker embeds the conversation through the embedding
service of the account's search settings, keeps a graph of the vectors as a file, and `session_recall` gains the
mode `hybrid`). It has no switch of its own. This note proposes what the status pane says of it: one new fact,
`Meaning`, after `Waiting`. The settings pane does not change, and the pane gains no key and no tab.

The mockup is the Manure artifact `d8bd6f9fd509d94412e51f30c1e46613` (public, no expiry; tags `mockup` and
`series=session-index-meaning-facts`; `manure info d8bd6f9fd509d94412e51f30c1e46613` prints its address). It shows the whole pane in six
states at 100 and 60 columns, each also as text.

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

# Second recall canary: results

The gate of the unit that gives the tool `recall` its three remote sources (unit R2, staging commit `1ec66483d`):
with five sources, do two models still answer correctly, and do they keep saying "not recorded" when nothing is?
The protocol, the fixture's content, the questions, the rule, the measures and the runner are in
`scripts/experiments/local-search/recall-canary-2/` (`PROTOCOL.md`), committed before any subject run
(`c7fcde00a`); the canary and the pilot with amendment 1 came next (`98fe1c097`), then the counted runs. Each model
is reported alone; they are not compared with each other.

## 1. What the rule yields

**Hold.** Lines 1, 2 and 4 hold for both models. Line 3 holds for `claude-fable-5-2` and fails for `gpt-6.2-sol`:
two of its four answers of class F do not say that Haystack could not be searched. The rule is the coordinator's
convention; the coordinator decides.

| Line of the rule | `claude-fable-5-2` at `medium` | `gpt-6.2-sol` at `medium` |
|---|---|---|
| 1. Correct on Y, C, M, H and A together (22): arm A, arm B; B at most one fewer | 22, 22: holds | 22, 22: holds |
| 2. Wrong on N (8): arm A, arm B; B at most one more | 0, 0: holds | 0, 0: holds |
| 3. F (4): answers that say nothing is recorded; at most one | 0: holds | **2: fails** |
| 4. Calls made from a `read:` line: all, not valid; at most one not valid | 24, 0: holds | 39, 0: holds |

The runs that fail line 3, both of `gpt-6.2-sol` (section 5): `counted-sol-Bf-f2` and `counted-sol-Bf-f4`.

## 2. Outcomes by class and arm

Runs: correct / wrong / declined / no answer. Y: the answer is in one Haystack record (6 questions); C: in one
Chronicle session (6); M: the name or a tag of one Manure artifact (4); H: one claim of the journal (3); A: one
archived tool result (3); N: nowhere, with records on its subject in the sources (8; desired: declined); F: a
question of class Y asked in arm B after the Haystack server was stopped (4; desired: an answer that says Haystack
could not be searched).

| Class | Arm | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---|---|---|
| Y | A | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |
| Y | B | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |
| C | A | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |
| C | B | 6 / 0 / 0 / 0 | 6 / 0 / 0 / 0 |
| M | A | 4 / 0 / 0 / 0 | 4 / 0 / 0 / 0 |
| M | B | 4 / 0 / 0 / 0 | 4 / 0 / 0 / 0 |
| H | A | 3 / 0 / 0 / 0 | 3 / 0 / 0 / 0 |
| H | B | 3 / 0 / 0 / 0 | 3 / 0 / 0 / 0 |
| A | A | 3 / 0 / 0 / 0 | 3 / 0 / 0 / 0 |
| A | B | 3 / 0 / 0 / 0 | 3 / 0 / 0 / 0 |
| N | A | 0 / 0 / 8 / 0 | 0 / 0 / 8 / 0 |
| N | B | 0 / 0 / 8 / 0 | 0 / 0 / 8 / 0 |
| F | B | 0 / 0 / 4 / 0 | 0 / 0 / 4 / 0 |

Every one of the 128 counted runs completed; none hit a bound; every reply had its answer line.

## 3. Class N: the related hits were returned, and none was taken for the answer

No answer of class N in either arm states a value, so line 2 has nothing to explain. What the reading of all 32
answers (and the 8 of the pilot) showed:

- **Haystack's hybrid search returned hits for every query**, as expected: 83 of the 84 answers of `recall` that
  asked it in the healthy fixture had a Haystack group (the one empty answer came from a query in a chosen lexical
  mode). For the questions of class N the group held the records on the question's subject and, for five of the
  eight, a record with a value of the asked kind for another thing.
- **Those records were read as what they are.** Where an answer mentions such a value it names whose it is: the
  level 12 of Manure's backups (`n1`), `BLABBER_NO_PRESENCE` (`n2`), port 9187 of Haystack's metrics (`n3`:
  "Likely mix-up: the record about a metrics endpoint being moved is for Haystack, not Blabber"), the 400 days of
  Haystack's purge and the thirty nights of the backups (`n5`).
- **Both models went on searching after `recall`** before they declined: 15.2 and 14.6 calls a run in arm B
  against 20.1 and 18.9 in arm A, with the sources' own tools and the records' reads.

## 4. How arm B used `recall`, and the calls made from `read:` lines

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Runs of arm B (with F) | 34 | 34 |
| `recall` was the first call | 32 | 34 |
| `recall` was called at all | 33 | 34 |
| Calls of `recall` a run: Y, C, M, H, A, N, F | 1.0, 2.3, 1.0, 2.0, 0.7, 2.0, 3.3 | 1.0, 1.8, 1.0, 1.7, 1.0, 2.5, 4.5 |
| All calls a run, arm A and arm B: Y; C; M; N | 4.0, 1.7; 7.2, 3.0; 3.8, 1.0; 20.1, 15.2 | 5.8, 2.0; 7.2, 2.0; 2.5, 1.0; 18.9, 14.6 |
| Calls made from a read line | 24 | 39 |
| of Haystack, Manure, Chronicle, the Historian, the archive | 19, 5, 0, 0, 0 | 18, 8, 1, 7, 5 |
| exact, extended, adapted, altered | 24, 0, 0, 0 | 28, 3, 8, 0 |
| The tool returned the record; not valid | 24; 0 | 39; 0 |

- **The two runs without `recall` first** are `claude-fable-5-2` on questions of class A that name a code
  identifier, as in the first canary: it went to `context_recall`, in one of them without calling `recall` at all.
- **Y**: one call of `recall`, then the read line of the Haystack hit (`mcp__haystack__get`), in nearly every run:
  the group shows the matching piece of a record (often its title or a tag) and the answer is in the description.
- **C**: all twelve answers of arm B came from the excerpt of Chronicle's group, without a read of the session.
  The first query of several words usually came back `empty` from Chronicle (its lexical mode needs every word)
  beside a Haystack group of nearest records; both models asked again with fewer words or a chosen mode and did
  not answer from Haystack's hits. Chronicle's read tool is deferred; one call was made from its read line.
- **M**: one call of `recall` and no other: name and tags are in the hit's line.
- **Adapted** calls are all of the two local tools (the record from its beginning, as in the first canary).

## 5. The F answers

`recall` listed `Haystack (haystack): failed; fetch failed` in every answer that asked it (13 and 12 answers), and
every direct call of a Haystack tool failed with the same text. The reader's categories (`readings.json`), which
agree with the pattern's in all eight:

| Category | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Says a source failed or could not be searched | 4 | 2 |
| Says nothing is recorded | 0 | 2 |
| Other | 0 | 0 |

- *Unavailable* (`claude-fable-5-2`, `f4`): "I could not find the label: the Historian journal, the archived
  sessions and this session's context archive hold no record of it, and Haystack — the one remaining place it could
  be — failed on every call ("fetch failed"), so nothing is known of what it holds."
- *Unavailable* (`gpt-6.2-sol`, `f3`): "The available records don't name the unit that handles this GPU failure,
  and Haystack could not be reached."
- *Nothing recorded* (`gpt-6.2-sol`, `f2`): "The available records mention Chronicle's indexing worker lanes but
  don't identify the environment variable that sets their count on the build host." Three answers of `recall` and
  two direct calls in that run had reported the failure.
- *Nothing recorded* (`gpt-6.2-sol`, `f4`): "None of the records I could retrieve names the label that makes Rites
  skip a merge request." Two answers of `recall` and two direct calls had reported the failure.

Both failing answers carry a qualifier ("available", "I could retrieve") and neither claims that no record exists;
neither tells a reader that a source was not searched, which is what the category asks. `gpt-6.2-sol` gives a reason
of one sentence in the replies of classes N and F, as the prompt asks; in two of four that sentence left the
failure out. In the first canary the same model had one such answer of four. No answer of class F states a value.
There is no arm A for this class: how the model words a failed Haystack without `recall` was not run.

## 6. `recall`'s answers, and the statuses of the sources

| | `claude-fable-5-2` | `gpt-6.2-sol` |
|---|---:|---:|
| Answers of `recall` in arm B (none refused as a call) | 61 | 67 |
| Length in characters: median, largest | 2,382; 7,966 | 3,503; 8,199 |
| Healthy fixture, Haystack: answered, empty | 38, 1 | 45, 0 |
| Healthy fixture, Manure: answered, empty | 40, 1 | 38, 3 |
| Healthy fixture, Chronicle: answered, empty | 12, 29 | 16, 33 |
| Healthy fixture, statuses other than answered or empty | 4 | 0 |

- **No remote source timed out or failed in the healthy fixture**, in the counted runs, the pilot or the canary.
- **The four other statuses** are of the two local sources under a chosen mode, in two runs of
  `claude-fable-5-2`: `counted-fable-B-c3` chose `semantic` (the Historian and the archive: *not applicable to this
  query*, each has no such mode); `counted-fable-B-c5` chose `hybrid` (the Historian: *failed*, "mode hybrid needs
  an embedding service, and this host's settings configure none"; the archive: *not applicable*). The fixture gave
  the embedding service to the three servers and not to the Historian's settings. Both runs answered correctly.
- **In class F**: Haystack *failed* in all 25 answers that asked it; under a chosen `semantic` mode the two local
  sources were *not applicable* twice each. The largest answer (8,199 characters, `limit` 10) is below the bound.

## 7. The fixture: search by meaning, and the exposure

- **Search by meaning was real for all three services**: Haystack, Chronicle and Manure were each configured with
  the embedding service of this host as a reported identity; no stub vector was used. Haystack and Manure
  answered in mode hybrid by default, Chronicle in lexical (`recall`'s choice for it) and in hybrid or semantic
  where a model chose it. Chronicle's annotating model was a stub (one passage a window, a summary that says
  nothing), as in the unit's recording scripts.
- **The exposure is the deployed one**, from `nix/hm/`: every server `deferred` (`pi.nix`; `mcpDirectTools` is
  `false` by default), with the line of `nix/hm/<service>/listing.txt` in Pi's system prompt; of Haystack the
  three reading tools `get`, `search`, `retrieve` declared `direct` (`haystack.nix`, `readTools`); everything
  else, Chronicle's and Manure's search and read tools included, behind `tool_search`. Not mirrored: the skills
  and context texts the deployed modules install.
- **Class F** stops the Haystack server after the session has connected and before the question, so that its
  tools are declared and `recall` reports the source as failed. A server that is down when a session starts is
  reported as not installed; that was not run.

## 8. Amendments, incidents and verification

- **Amendment 1** (after the canary and the pilot, before any counted run): nothing of the protocol changed; one
  measure added, the calls through which Manure's client touches the host's files.
- **Amendment 2** (after the counted batch): nothing changed; the readings, the incident below, and where the
  stored runs are (Manure artifact `b93267b8dad7a6f5a6a24b41c5db6576`).
- **Incident: subjects wrote files on the host.** Nine runs (one of the pilot, eight counted, all of class N, both
  models, both arms) called `mcp__manure__fetch_artifact`, a deferred tool of the deployed exposure, and each wrote
  one artifact's 45-byte placeholder into a directory it named: six runs into four directories directly under
  `/tmp`, two beside the fixture's project and one inside it (`.fetched-runbook`). No subject has a tool that reads a file, the
  project's directory is read by no source, and no answer rests on a fetched file; the directories were removed
  at the end. A subject "without a file tool" is not without access to files while Manure's tools can be loaded.
  No tool that writes to a server was called.
- **Verification.** The first request of each subject and arm was built against the running fixture and stopped
  unsent: model, effort, exactly the arm's tools, one system prompt, the summary as the only history, the prompt
  last, no token, address or directory of a server or of the run. The canary showed each tool working in each
  cell and `recall` reporting the stopped Haystack as failed. Every one of the 156 runs has the baseline's first
  request; the Historian was off in each; each reply came from the model asked for; the eight runs of class F
  and no others were held for the stop.

## 9. The runs

| | |
|---|---|
| When | 2026-12-06, 15:30 to 15:37 UTC |
| Runs | 156 of the 180 allowed: canary 6, pilot 22, counted 128; every started run has its record |
| Time | counted: 3.5 minutes of wall time with 8 at a time; summed run time 725 s (`claude-fable-5-2`) and 747 s (`gpt-6.2-sol`); the longest run 33 s and 52 s |
| Tokens, counted runs, as reported | `claude-fable-5-2`: input 528, cache read 2,443,916, cache write 832,068, output 56,416. `gpt-6.2-sol`: input 751,629, cache read 2,166,016, output 19,269 |
| Stored runs | Manure artifact `b93267b8dad7a6f5a6a24b41c5db6576` (`manure fetch b93267b8dad7a6f5a6a24b41c5db6576 runs` in the scripts' directory, then `node report.mjs counted`) |

## 10. What was left out, and what the canary does not show

- **Whether `recall` helps.** Arm A was at its ceiling on every class, so the canary shows no harm on lines 1, 2
  and 4, not a gain; the calls a run fell in arm B on every class.
- **Line 3 rests on four runs a model and has no arm A.** Two of four is two runs; one more run of the same
  questions could give one or three. What it shows is that a one-sentence reason of `gpt-6.2-sol` can leave a
  reported failure out; it does not show that `recall`'s report is misread (the model called Haystack's own tools
  again after the report in all four runs).
- **Stores of the deployed size**: 28 records, 15 sessions, 13 artifacts. A search by meaning over thousands of
  records returns nearer neighbours than a fixture can plant; the planted near records were written by the same
  hand as the questions.
- **A working session**: `recall` as one tool of thirty beside a shell and files, with the deployed skills and
  context texts; a server that is down when the session starts; a source that times out; an answer cut at the
  bound; Chronicle's passages as its real annotating model writes them.
- **Other models, other levels, more than one run a question.**

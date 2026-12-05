# The benchmark of the services' own search: the dataset

Unit B1 of the campaign "embedding models", part A. Read on 2026-12-05 (UTC). This document holds counts only: no
query, no piece of a session, no record, no id. The data is private and lies in the benchmark's data directory; the
scripts are in `scripts/embedding-benchmark/`. Nothing was embedded, graded or scored.

Marks: **[R]** read or run for this document; **[D]** a definition this unit had to make where the method left the
case open (section 7 lists each with its alternatives).

## 1. Summary

| | Chronicle | Haystack |
|---|---:|---:|
| Corpus | 3,953 sessions with pieces, 1,858,117 pieces, 2.73 GB of text | 602 records, 4,300 chunks, 0.31 MB |
| Search calls found | 82 | 244 |
| Distinct queries | 78 | 244 |
| Tuning / held out | 54 / 24 | 170 / 74 |
| Queries whose call asked for semantic or hybrid | 13 (9 / 4) | 26 (19 / 7) |

The corpora are as large as planned. **The real queries are few**: 54 tuning queries for Chronicle, 9 of them asked
in a mode that uses the embedding. Section 7 says what that means for the rule the result is read by.

## 2. The method as it was applied

The method is the unit's brief; this section states what the scripts do, so that a number below has one meaning.

- **Queries.** A query is a `toolCall` block of an assistant's message in a Pi transcript whose tool is
  `mcp__chronicle__search_sessions` or `mcp__haystack__retrieve` and whose `query` is a non-empty string. A tool
  definition, a tool result and a quoted transcript are not calls. The time of a call is the `timestamp` of the
  transcript record that holds it **[D]**. Calls with the same service and exactly the same text (no trimming, no
  case folding) are one query; it keeps the earliest call's time, session, mode and other arguments, and the list of
  the modes of all its calls. Calls at or after 2026-12-05T01:00:00Z are not taken (the limit makes a rerun give the
  same set).
- **Split.** Per service, by the time of the call: the newest ⌈30 %⌉ are held out **[D]**; equal times are ordered
  by the query's id (a hash of service and text).
- **Chronicle's frame and sample.** The frame is the list of the account's indexing jobs (`chronicle progress`,
  every page); its distinct session ids, sorted, are sampled with Python's `random.Random(20261205).sample`, 4,000
  ids. Only the sampled sessions were read: `chronicle session` for the identity and the published view,
  `chronicle chunks` under that view for the pieces (text, summary, tags, positions).
- **Times and families.** From the transcript files of this host, joined by the producer's session id (the `id` of a
  transcript's first record, which is what Chronicle's collector sends as `producerSessionId`). A session's first and
  last timestamp are the smallest and the largest record time of its files. Its family is the root it belongs to: for
  a file under `subagents/<root>/sessions/<agent>/`, the directory `<root>`; for a main session, its own id (the
  harness names a root's directory by that id: true for 288 of the 293 root directories; the other 5 have no main
  session file on this host and are families of their own).
- **What a query may find.** A sampled session with pieces is a candidate of a query asked at T in a session of
  family F when its last timestamp is before T and its family is not F. A session without a transcript on this host
  has no time and is never a candidate.
- **Haystack.** Every record `haystack search archived:all` lists, read with `haystack get` at the listed revision;
  projected as `ProjectionPolicy.project` does with metadata included and no approved field: the title, the
  description and each tag are chunks of their own, cut at 8,192 UTF-8 bytes (the module's default; no chunk comes
  near it, so the bound of the deployment does not matter unless it is below 2,248).

How the identity was checked **[R]**: of the 4,000 sampled sessions, 3,994 are Pi sessions and every one of them
joined to a transcript file on this host. For the first 649 read, the session's `startedAt` equalled the transcript's
first timestamp in all 649, and the `subagentId` of each of the 623 sub-agent sessions among them equalled the
`<agent>` directory of a file that carries the id.

## 3. Transcripts

Read by `scan_transcripts.py` **[R]**: every line of every file parsed as JSON.

| | |
|---|---:|
| Transcript files found and read | 12,440 (490 main, 11,950 of sub-agents) |
| Bytes | 23,698,140,938 |
| Files that could not be parsed (a line that is not JSON, a line over 256 MiB, no session header, no time) | 0 |
| Files that are restored copies (`restored-*.jsonl`) | 1,138 |
| Distinct producer session ids | 11,284 (472 main, 10,812 sub-agent) |
| Ids carried by more than one file | 599 (596 of them with a restored copy) |
| Sub-agent root directories | 293 |

The files are those Chronicle's collector takes as Pi transcripts: `*.jsonl` at depth 1 or 2 under
`~/.pi/agent/sessions/`, and `~/.pi/agent/subagents/<root>/sessions/<agent>/*.jsonl`. Other files below those
directories (work trees of sub-agents) are not transcripts and were not opened.

## 4. Queries

| | Chronicle | Haystack |
|---|---:|---:|
| Calls | 82 | 244 |
| … in main sessions / in sub-agent sessions | 82 / 0 | 244 / 0 |
| Sessions that asked | 29 | 60 |
| Calls left out (no session id, no time, at or after the limit) | 0 | 0 |
| Distinct queries | 78 | 244 |
| Queries asked more than once | 4 | 0 |
| Queries asked in more than one mode | 1 | 0 |
| Length of a query in bytes: median / 90 % / longest | 25 / 77 / 136 | 111 / 159 / 216 |

Per mode (the mode the call named; Haystack's tool has a default when none is named: hybrid where the server offers
it, else lexical, and the call does not say which it got):

| Mode | Chronicle calls | Chronicle queries (earliest call) | Haystack calls = queries |
|---|---:|---:|---:|
| lexical | 68 | 65 | 36 |
| hybrid | 12 | 11 | 9 |
| semantic | 2 | 2 | 17 |
| not named | 0 | 0 | 182 |

Per month (UTC) of the call:

| Month | Chronicle calls | Chronicle queries | Haystack calls = queries |
|---|---:|---:|---:|
| 2026-11 | 45 | 44 | 158 |
| 2026-12 | 37 | 34 | 86 |

The split:

| | Chronicle | Haystack |
|---|---:|---:|
| Tuning | 54 (calls of 2026-11-05 to 2026-12-02) | 170 (2026-11-20 to 2026-12-01) |
| Held out | 24 (2026-12-02 to 2026-12-05) | 74 (2026-12-01 to 2026-12-04) |
| Tuning, call semantic or hybrid | 9 | 19 |
| Held out, call semantic or hybrid | 4 | 7 |

Arguments of the calls besides `query` and `mode` (kept with each query; the method does not apply them):

| Argument | Chronicle calls | Haystack calls |
|---|---:|---:|
| `project` | 17 | 214 |
| `after` | 18 | – |
| `before` | 4 | – |
| `include_archived` | – | 10 |
| `limit` | 82 | 244 |
| `responseFormat` | 28 | – |

## 5. Chronicle's corpus

The frame **[R]**:

| | |
|---|---:|
| Jobs the list reported before the read / after it | 59,688 / 59,729 |
| Jobs read (598 pages of 100) / distinct | 59,729 / 59,714 |
| Jobs by state: complete / failed / queued / running | 38,398 / 21,259 / 51 / 6 |
| Distinct sessions (the frame) | 12,430 |
| Sampled | 4,000 |

The list is ordered by job id and grew by 41 jobs during the read; 15 jobs were read twice, so at most 15 jobs
existed at the end that no page showed. A session all of whose jobs are among those is missing from the frame.

The sample **[R]**:

| | |
|---|---:|
| Sessions read | 4,000 of 4,000 |
| … with published pieces | 3,953 |
| … without an indexed revision (recorded, not replaced) | 10 |
| … whose published view holds no piece (recorded, not replaced) | 37 |
| Pi main sessions / Pi sub-agent sessions / Historian episodes | 164 / 3,830 / 6 |
| With a transcript on this host / without (the 6 Historian episodes; all 6 have pieces and no time) | 3,994 / 6 |
| Sessions with pieces that can be a candidate (have a time) | 3,947 |
| Sessions with pieces whose published view is older than the newest uploaded revision | 12 |
| Sessions with pieces that are restored copies of another session | 354 |
| Producer ids with more than one sampled session with pieces / sessions in those groups | 125 / 309 |

Pieces **[R]**:

| | Count | Sum | Min | Median | 90 % | 99 % | Max |
|---|---:|---:|---:|---:|---:|---:|---:|
| Pieces per session | 3,953 sessions | 1,858,117 | 1 | 264 | 886 | 3,454 | 65,289 |
| Text of a piece, UTF-8 bytes | 1,858,117 | 2,726,426,289 | 1 | 2,048 | 2,048 | 2,048 | 2,048 |
| Summary of a piece, UTF-8 bytes | 1,858,117 | 746,599,896 | 34 | 362 | 648 | 968 | 1,016 |

A piece's text is at most 2,048 bytes and at least half of the pieces are exactly that long. The text is what the
service returns: its `redacted` flag is set on 3,923 of the 4,000 sessions.

Candidate sessions of a query under the time rule (sampled sessions with pieces and a time, last timestamp before
the call, another family) **[R]**:

| Queries | Count | With at least 100 candidates | With none | Min | Median | Max |
|---|---:|---:|---:|---:|---:|---:|
| All | 78 | 78 | 0 | 389 | 2,430 | 3,917 |
| Tuning | 54 | 54 | 0 | 389 | 1,365 | 3,382 |
| Held out | 24 | 24 | 0 | 3,295 | 3,795 | 3,917 |
| Tuning, call semantic or hybrid | 9 | 9 | 0 | 389 | 1,171 | 1,692 |
| Held out, call semantic or hybrid | 4 | 4 | 0 | 3,295 | 3,795 | 3,806 |

The archive grew fast: an early tuning query has a tenth of the candidates a held-out query has. The two splits are
therefore not the same task, and a figure of the held-out part is not comparable in level with one of the tuning
part; differences between arms within a split are.

## 6. Haystack's corpus

| | |
|---|---:|
| Records listed and read **[R]** | 602 of 602 |
| … with status `archived` / any other status | 322 / 280 |
| Records by month of creation: 2026-10 / 2026-11 / 2026-12 | 98 / 350 / 154 |
| Chunks: title / description / tags | 602 / 602 / 3,096 |
| Chunks per record: min / median / max | 2 / 7 / 17 |
| Chunk length in UTF-8 bytes: min / median / 90 % / 99 % / max | 2 / 11 / 196 / 796 / 2,248 |
| Records without a `tags` member (the service reads that as no tag) | 12 |

The records are those of the moment of the read; their history was not read. Of the 602 records, a tuning query
finds between 270 and 467 that existed when it was asked (median 345); the others were written later.

## 7. Where the method was left open, and where the data does not fit it

Each item: what is the case, the alternatives, what the scripts do now. None was decided by looking at a score;
there is none.

1. **Chronicle has 78 real queries, 54 for tuning.** The rule reads a difference of 1.0 point of nDCG@10 with the
   interval's lower end at most 2.0 below. Whether 54 queries give an interval that narrow is not known before
   scoring; the slice "semantic or hybrid" has 9 tuning queries and cannot carry a figure of its own. Alternatives:
   (a) score as fixed and report the interval the rule gets; (b) add the synthetic queries the design names as its
   second slice (written by a local model from sampled pieces); (c) take further real queries: 65 of the 78 were
   asked in lexical mode and are real questions all the same, and all 78 are in the dataset whatever the mode;
   sub-agents asked none. Now: all 78 kept, with the mode recorded.
2. **Haystack's calls mostly name no mode** (182 of 244) and the tool then chooses; "semantic or hybrid" by the
   named mode is 26 queries. Alternatives: count a call without mode as hybrid (the tool's default where the server
   offers it), or keep the slice to named modes. Now: recorded as "not named".
3. **Filters of the calls are not applied.** 214 of 244 Haystack calls named a `project`, 10 asked for archived
   records too; 17 Chronicle calls named a `project`, 18 `after`, 4 `before`. The agent's search ranked within that
   project or window; the method ranks the whole corpus. Alternatives: as fixed (one corpus for every query), or
   confine each query's candidates as its call did. Now: the arguments are stored with each query; nothing applies
   them.
4. **Archived records.** 322 of 602 Haystack records are archived; `retrieve` leaves them out unless asked.
   Alternatives: candidates are all records (the method's "every record the account can read"), or only what the
   call would have searched. Now: all exported with their status.
5. **Haystack's records postdate many queries.** A record written after a query, possibly by the session that asked
   it and about its subject, is a candidate under "the records as they are now". Alternatives: as fixed, or admit a
   record only when its creation time is before the call (the content would still be today's). Now: creation and
   modification times are stored with each record.
6. **Restored copies.** Chronicle holds a restored transcript as a session of its own with the producer id of the
   original: 354 of the 3,953 sessions with pieces are such copies, and 125 producer ids have more than one sampled
   session. The top 10 of a query can hold the same conversation several times. Alternatives: rank sessions as the
   service does (as fixed), or rank producer ids (the best of their sessions). The times of an id with several files
   are merged (earliest first, latest last timestamp), which can only remove candidates.
7. **Rounding of the split [D]**: 30 % rounded up (24 of 78, 74 of 244); rounding down gives 23 and 73.
8. **Time of a call [D]**: the transcript record's `timestamp`; the message's own integer `timestamp` is used only
   when the record has none (no case in this data).
9. **The mode of a query asked several times [D]**: the earliest call's. One Chronicle query was asked in two modes;
   all modes are stored.
10. **The frame is the account's indexing jobs, not the archive's listing.** The listing (`chronicle archive`) needs
    a signed-in person; the configured credential is a token. A session that was uploaded and never got an indexing
    job is not in the frame. All 4,000 sampled sessions belong to the configured account; whether the list would
    show jobs of sessions that other accounts share with it was not checked. Times exist only for sessions whose
    transcript is on this host: here all but the 6 Historian episodes.
11. **The published view of 12 sessions is older than their newest revision**; their last timestamp comes from the
    transcript file, which is at least as new. That can only remove candidates.

## 8. What could not be read, and observations of the deployed services

All observed on 2026-12-05 with the configured clients; no text of a query is given here.

- `chronicle archive` (the archive's listing, with each session's last timestamp): refused, "No valid private
  session for this exact origin"; with `--auth bearer`, "This operation requires the independent human session;
  bearer authentication is not supported". Not read.
- **The deployed Chronicle refuses a search scoped to sessions although the client offers it.** `chronicle search`
  with `--producer-session ID` (9 requests: lexical and semantic for each of 4 transcripts, and one more), the same
  with `--session UUID` (1), and `chronicle facets` with each of the two (2) all ended "MCP rejected the typed tool
  call. Server -32602: Invalid tool name or arguments": 12 of 12. A search without the scope, sent just before, was
  answered. `chronicle versions` reports 1.9.0 as current, minimum and only supported version.
- **Search timings.** One unfiltered semantic search: 0.9 s. One unfiltered lexical search of one word: 10.8 s
  (9,923 matching sessions). Three searches confined by `--after` and `--before` to two seconds around a known
  session's start, one lexical with five common words joined by OR and two semantic with one word: all three ended
  "Command deadline exceeded" at the client's 30 s. No search was made with a raised deadline, an empty query or a
  window as a listing.
- `chronicle session` returns no last timestamp (`endedAt` was null where looked at); hence the times from the
  transcripts.
- `chronicle progress` answered 598 pages, about 0.8 s a page. The run that read 595 of them and then the 4,000
  sessions with their pieces made 25,261 requests in 51 minutes, 8 in parallel for the sessions. 37 sessions were
  first recorded as failures by a fault of the export script (it took a published view without pieces for an
  inconsistent page) and were read by the corrected script in a second run; no request to the service failed.
- Haystack: 609 requests, 90 s, no failure.

## 9. Reproducing

    python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'

    cd scripts/embedding-benchmark
    python3 scan_transcripts.py --data-dir DIR --main-root '~/.pi/agent/sessions' \
      --subagents-root '~/.pi/agent/subagents' --until 2026-12-05T01:00:00Z --workers 32 \
      --max-files 50000 --max-line-bytes 268435456 --deadline-seconds 3600
    python3 export_chronicle.py --data-dir DIR --workers 8 --max-requests 200000 \
      --max-pieces-per-session 100000 --max-response-bytes 67108864 --request-seconds 60 --deadline-seconds 7200
    python3 export_haystack.py --data-dir DIR --workers 4 --max-requests 5000 \
      --max-response-bytes 33554432 --request-seconds 60 --deadline-seconds 1800
    python3 dataset_counts.py --data-dir DIR

Each script resumes from what the directory holds; the sample is drawn once and kept. A later scan of the
transcripts with the same `--until` finds the same calls as long as no transcript file is removed; the sessions'
last timestamps move on for sessions that are still written to, which can only remove candidates of the queries
taken.

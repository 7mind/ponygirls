---
name: haystack
description: >-
  Mechanics and conventions of Haystack, the shared long-term memory. Load
  before the first write of a session, when a put fails or conflicts, when
  updating, archiving or linking a record, when a query needs more than
  `project:` and `type:`, or when asked to browse or tidy memory. Covers the
  document shape, the record types with their fields and keys, compare-and-swap
  updates, the query language, history and the CLI. Not needed for a single
  retrieve or search.
---
# Haystack mechanics

## Document
Seven required members: `title` and `description` (nonempty), `fields` (any
JSON; `{}` if none), `type`, `status`, `importance` (`low`, `medium`, `high`),
`human-attention` (`required` or `cleared`; the owner's inbox shows the
`required` records that are not archived). Two optional: `links` (pairs `["kind","project:item"]`; a URL is
not a link target) and `tags` (strings). No other members. Limits: title 512
and description 65,536 UTF-16 units, one string under `fields` 262,144 such
units, the document 1 MiB. The server adds author and time.

## Record types
| type | write when | item | fields (required first; md, code, text = typed nodes) | importance; status |
|---|---|---|---|---|
| decision | the owner states a choice that outlives the session | `decision-<subject>` | `statement` (text: their words, names replaced by roles), `stated_by`, `decided_at`; `decides_now` (md), `does_not_decide` (md), `alternatives` (md) | medium; `open` with attention `required` until the owner confirms, then `actual`; a decision in force is never archived |
| fact | you verified a non-obvious property of a system | `fact-<subject>-<aspect>` | `statement`, `verified` {state, at, how}; `details` (md), `scope`, `review_after` | low; `actual` |
| procedure | an operation needed discovery and will recur | `procedure-<verb>-<object>` | `steps` (md), `last_run` {at, outcome}; `commands` (code), `preconditions` (md), `checks` (md) | low; `actual`; update `last_run` at each use |
| pitfall | an obvious action failed for a hidden reason | `pitfall-<subject>-<symptom>` | `symptom`, `cause`, `instead`; `verified`, `example` (code or text) | medium; `actual` |
| handoff | you stop with work unfinished | `handoff-<ticket, else branch, else topic>` | `state` (md), `next` (list), `where` {repo, branch, commit; optional worktree, state_file}; `open_questions`, `do_not`, `running` | medium; `open`, then `closed` with `disposition` |
| note | worth keeping, none of the above | `note-<subject>` | `body` (md) | low; `actual` |

`verified.state` is `observed`, `reproduced`, `inferred` or `reported`. A
changed decision or fact on the same subject is a new revision of the same
record. A decision, fact, procedure or pitfall replaced by a different record
gets `status: superseded` and a link `["superseded-by","p:new"]`; the new one
links `["supersedes","p:old"]`.
`archived` hides a record from default search; write `fields.disposition`
{decision, decided_at, decided_by, reason} before archiving a record that had
a lifecycle.
Optional in every type: `sources` (evidence, a list of
`{kind: file|command|url|chronicle|manure|ticket, ref}`; a file with its
`repo` and `commit`, never a bare relative path; evidence that exists on one
machine only goes to Manure first), `refs` (related
tickets and merge requests, `{system, id, url}`), `review_after` (a number
`yyyymmdd`), `attention_reason` (why the owner must look: give it whenever
you set `human-attention: required`, except on the first write of an
upstream-accounting record or a skill draft, which its skill sets to
`required`).
Tags: lower-case topics, at most six, and the ticket ID exactly as its tracker
writes it; never the type.
A typed node sits directly under `fields` and has exactly these members:
`{"type":"md","content":"…"}`, `{"type":"code","language":"bash","content":"…"}`
or `{"type":"text","content":"…"}`; the dashboard renders it.
A pending question for the owner belongs in the decision inbox, and a rule for
every session in AGENTS.md, not here.
Example, under the key `example-service:decision-api-style`:
`{"title":"example-service keeps its REST API; no gRPC port this quarter","description":"The owner chose REST after the comparison of 2026-11-30. A gRPC port is not started without a new decision.","fields":{"statement":{"type":"text","content":"Keep REST for now. Revisit after the release."},"stated_by":"the owner, in chat","decided_at":"2026-12-01T16:20:00Z"},"type":"decision","status":"actual","importance":"medium","human-attention":"cleared","links":[],"tags":["api"]}`

## Keys and projects
`<project>:<type>-<slug>`. Slug: lower-case letters, digits and hyphens, at
most 60 characters, every other character (a `/` in a branch name) replaced by
a hyphen; stable and guessable, so that a second agent arrives at the same
key. Project: the last component of `git remote get-url origin` without
`.git`; without a remote, the name of the main checkout's directory; in both
cases lower case, with every character outside letters, digits, `-`, `.` and
`_` replaced by a hyphen. The activity project (`haystack whoami`) takes
upstream accounting and skill drafts, and knowledge that spans repositories.
A project needs no creation: the first record creates it.

## Write
Shell: put the document in a file; `haystack put KEY --file doc.json
--expected-revision 0` creates it (the request ID is generated). A create on
an existing key answers `conflict`: read that record; if it is about the same
subject, it is the one to update. Update:
`haystack get KEY --json` (the revision is `result.revision`, the document is
the JSON string at `result.document.json`), change the document, then
`haystack put KEY --file new.json --expected-revision <that revision>`; on
`conflict` read again and reapply your change. (`haystack edit` replaces the
head whatever it has become since you read it.) Retire: `haystack archive
KEY`. Inbox: `haystack attention KEY required|cleared`. After a timeout or a
lost connection: `haystack pending`, then `haystack replay`.
MCP: `put {key, document_json, expected_revision, request_id}`. `document_json`
is the document serialised as a string. `request_id` is a new UUIDv7 for each
new operation:
`python3 -c 'import os,time,uuid;v=(int(time.time()*1000)<<80)|int.from_bytes(os.urandom(10),"big");v=(v&~(0xf<<76))|(7<<76);v=(v&~(3<<62))|(2<<62);print(uuid.UUID(int=v))'`.
If the outcome is unknown (timeout, lost connection), send the identical call
again with the same `request_id`, or `get` the key; do not mint a second ID
for the same operation. After a refusal, correct the call and use a new ID.
Do not probe with `get` before a create: `expected_revision: 0` is the
existence test. `conflict`: the record exists or has moved; `get` it, reapply
your change to the current document, `put` with its revision.
`invalid-document`: most often `links` is not a list of pairs, or a required
member is missing. Keep edits a person made, and do not set attention that a
person cleared back to `required` without a new reason.

## Read
`retrieve` ranks by words, and by meaning where the server has an embedding
model, by default over title, description and tags (the operator can change
what is indexed).
`search` lists by exact conditions and also matches words inside `fields`.
`get` returns one whole record. Queries: `project:p type:handoff status:open`,
`tag:x`, `modified-at > "2026-12-01T00:00:00Z"`, `created-by:u`,
`exists["/review_after"]`, `field["/verified/state"] = "reproduced"`,
`linked-to:"p:i"` (what refers to a record), `archived:all`. With OR, use
parentheses: `project:p (type:fact OR type:pitfall)`. MCP `search` is ordered
by key and shows at most `limit` summaries and 8,000 characters, without
saying whether more exist: when a result is long or has `limit` lines, narrow
the query or use the CLI (`haystack search QUERY --all`, newest first).
`haystack values type` and `haystack values tags` suggest values in use (not a
complete list); `haystack history KEY` and `get` with a revision show earlier
versions.
A record says what was true when it was written: check a path, a flag or a
command it names before you rely on it, and correct or supersede a record you
found wrong.

## Subagents
A subagent does not inherit this text or, unless granted, the memory tools.
Put the records it needs into its task; what it learns comes back in its
result, and you decide what to save.

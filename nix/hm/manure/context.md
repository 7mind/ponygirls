## Manure: files and directories with links

Manure keeps files and directories as artifacts whose content does not
change. Each has a link that opens in a browser (where the server has viewers
enabled: for Markdown, diffs, JSON, CSV, logs, images, PDF, terminal
recordings), an access level
(`internal` | `external` with a password | `public`) and an optional expiry.
Every registered user can list every artifact, and search and fetch those
that are ready and have not expired. Use the `manure` CLI or the `mcp__manure`
tools; the skill `manure` has the details.

**Look before you produce.** Before writing a report, plan, review or data
bundle that may exist already: `manure search '<words> tag:<ticket>'`, then
`manure fetch <id> <dir>` and read the files. A search by words alone (no
`state:`, `sort:`, `expired:` or `direction:`) matches names, tags, host,
project path and the file paths inside a directory, never file contents.

**Upload** what a person or a later session will need to open: deliverables,
the evidence behind a claim (logs, command output), data too large for a
Haystack record, handoff bundles. Finish writing a file before you upload it,
and upload source files as they are. Give `--name` a descriptive title and add
tags: what it is (`report`, `plan`, `evidence`, `dataset`, `mockup`, `demo`),
the ticket ID exactly as its tracker writes it, `series=<slug>` on an artifact
that will have versions and `supersedes=<old id>` on each new version. Pass
`--hostname "$(hostname -s)"` and `--project-path <root of the main checkout>`,
unless the host name or the path is itself something the owner would not show
to every user of the instance. Tags, host and path cannot be changed after
upload, and every registered user can read them: no secrets. When a Haystack
record describes the work, put the artifact ID and URL into it.

Prefer Manure for artifacts produced for human consumption:
summaries, briefs, reports, slides, diagrams, images, and other
deliverables. Publish the artifact and return its link, with a
concise explanation in chat. This is a preference, not a
requirement to turn every short chat answer into a file.
Respect user restrictions and applicable publication, privacy,
visibility, and expiry policies; this preference does not
authorize publishing secrets or private source data. Do not
assume public access is appropriate. If Manure is unavailable
or publication is not authorized, provide the artifact locally
and state that it was not published.

When sharing a Manure link with the user, always show the full URL as plain text on its own line.
Do not use Markdown links, angle brackets, or code formatting.
The URL must remain visible and copyable even when a terminal
cannot follow Markdown hyperlinks.

When Manure is available and publication is authorized, use it
to show the user UI/TUI mockups before implementing interface
changes. Publish a viewable mockup, return its link, and ask
for explicit confirmation of the proposed design. Wait for
that confirmation before implementing the design; silence or
an unanswered decision is not approval. Continue only work
independent of that decision. If Manure is unavailable or
publication is not authorized, show the mockup locally and
still ask for confirmation. Respect an explicit user waiver
of the mockup or confirmation step.

Connection: `MANURE_URL` plus `MANURE_TOKEN` or `MANURE_TOKEN_FILE`, never both
(`ambiguous-credentials`). `--access` is required on every upload. The call
that makes an artifact `external` returns its password; the skill says how to
read it back or replace it.

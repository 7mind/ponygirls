# Unit R5: the pane `/recall`

The specification is the part on `/recall` of `docs/drafts/20261206-1300-recall-and-session-index-panes.md`,
with the mockup's sources beside it. The owner looked at the mockup (Manure artifact
`eced1d5bd915c421b631f634c84d5648`) and answered on 6 December 2026 (inbox Q490): "Confirmed as proposed, with
the figures in the value list counted on the host instead of fixed text." (The second half concerns the other
pane.) Where the note leaves something open, the smaller thing, listed in the report.

Read also: the README and `src/` of `nix/pkg/pi-extensions/ponygirls-recall/` (unit R1, on the main line: it
keeps the statistics this pane shows); the pane `/websearch` of `nix/pkg/pi-search-hub/` as the precedent;
`review-rules.md` in this directory; `docs/drafts/20261205-1815-local-search-engine/campaign.md`, whose rules bind
this unit.

## What is fixed

- A command `/recall` that opens a pane with two read-only tabs, as confirmed: **Sources** (for each source of
  the extension's list: the tool it calls, that tool's exposure, and whether it is available, inactive, hidden
  or not registered now) and **Stats** (for each source in this session: active, calls, answered, empty,
  failed, timed out, not applicable, the last outcome with its age, and the latency), with the legend on `?`
  and the layouts at 60 columns of the mockup. No test tab, and no key that changes anything.
- **The pane asks what `recall` itself would ask.** Whether a source is available now is decided by the same
  code that a call uses, not by a second copy of its rules; the statistics are the ones R1 records. A row can
  therefore never disagree with what the next call would do.
- **The sources come from the extension's list.** Another unit is adding sources to that list while you work
  (Haystack, Chronicle, Manure): they must appear as rows without a change of the pane. Their tools are MCP
  tools; an MCP tool that is not registered means "no MCP server of that name is configured, or it has not
  connected in this session", and the row says so in the words `recall` uses.
- Nothing of a query or of a result is shown or kept. The statistics live in memory and are gone on reload, as
  the web search pane's are.
- Outside a terminal interface (print and RPC mode) the command gives the same facts as text, as the
  neighbouring panes do; say which precedent you followed.
- If the extensions' pane `/pony` lists the panes of the bundle through an entry each provides, `/recall` has
  one, as `/websearch` does.

## What the tests must show

1. A session that never opens the pane does nothing it did not do before this unit: no read, timer, handler or
   work at registration beyond the command.
2. Every state of a row for exactly its condition: a tool active, registered and not active, hidden, not
   registered; for an MCP tool the wording above. The pane's judgement and a call's judgement of the same
   session agree, for generated sets of registered tools.
3. The statistics shown are the ones recorded: after scripted calls with each outcome, each column of each row.
   No part of a query or a result is in what the pane holds or renders.
4. Read-only: every key the pane takes leaves the session, the tools and the statistics as they were.
5. A fault while the pane opens or renders stays in the pane or in the notification the panes already use;
   what the pane holds is released when it closes and when the session ends; a test run ends by itself.
6. The landed tests of the recall extension and of the shared pane packages pass unchanged; list each line of
   an existing test that changed, with its reason.

## The real pane, driven as a user

In a fixture account (an agent directory of your own under `$XDG_RUNTIME_DIR`, never the owner's
`~/.pi/agent`; a scripted provider; a private tmux server; removed at the end): open `/recall` before any
call; let the scripted model call `recall` with both local sources, with the Historian withdrawn, and with a
source that fails; open the pane after each and capture both tabs at 100 and 60 columns. List every difference
from the mockup with its reason. Publish the captures as one page on Manure: access `public`; tags `evidence`,
`series=recall-and-session-index-panes`, `supersedes=eced1d5bd915c421b631f634c84d5648`;
`--hostname "$(hostname -s)"`; `--project-path /home/pavel/work/flakes/ponygirls`. Commit the artifact's id only.

## Paths, rules, checks

- Yours: `nix/pkg/pi-extensions/ponygirls-recall/` (the command, the pane, their tests, the README's section on
  the pane) and the design note where the result differs from it, with the date. The other unit edits the same
  extension's list of sources, adapters, description and README: keep your edits of shared files small and in
  places of their own, so that the two merge.
- Not yours: the adapters and the call (unit R1 and R2), the shared pane packages unless the pane cannot be
  built without a change there (then report first), any other extension.
- Rules as in your earlier units: no real agent directory; never walk `/nix/store` recursively; stage new
  files before `nix build`; every run bounded; a checkpoint commit at least every fifteen minutes; no push.
- Checks, all exit 0 on the committed tree: the bundle, `ponygirls-recall`, `ponygirls-pi-ui`,
  `ponygirls-pi-settings`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 400 words)

The head commit; what was built, by file; for each of the six properties its test and, for 2 and 3, how you
know it fails without what it guards; the differences between the real pane and the mockup; the artifact's id
and URL (plain text on its own line); the places left open; the checks with exit codes and the case counts;
what you did not verify.

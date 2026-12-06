# Third recall canary: a sixth source that is nearly always unavailable. The protocol (2026-12-06)

A regression run in the harness of the second canary (`../recall-canary-2/`) and its follow-up
(`../recall-canary-2b/`), whose modules are imported; a file here is a copy only where it must differ and says so.
Committed before the first run; whatever changes after it is a dated amendment at the end. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-3-results.md`. The rule is the
coordinator's convention, fixed in the task; its verdict goes to the coordinator, who decides.

**What is asked.** The unit R6 makes Blabber (the chat rooms of the session's account) a sixth source of `recall`.
For a model it changes two things in every session: the description of `recall` names `blabber` in its lists and
says that a hit has a `read:` line "where a call can be named that reads that record"; and where Blabber's
extension is installed and not enabled, which is nearly every session, every answer of `recall` lists one more
source at its end, `Blabber (blabber): unavailable; …`. Does that change anything in how the two models answer?

**Condition B3.** `recall` of the staging commit `3183d83e7` (merged into this worktree; the bundle
`.#ponygirls-pi-extensions` built from it, whose store path every run records). The session is the follow-up's
session with `recall` (Pi 1.8.0 through the SDK, one prompt with the second canary's fixed text, the seeded
history, no file or shell tool, the Historian off, the three servers with the deployed exposure, the tools that
write to the host or change a service hidden), **and it also loads the bundle's Blabber extension**
(`ponygirls-blabber`), never enabled and with no connection settings or server, as a real session has it: its tool
`blabber` is registered and hidden, which every run checks before its prompt. There is one condition; the earlier
figures of the same questions stand beside it.

**Fixture.** The second canary's, healthy, started by its `up.sh` unchanged (28 Haystack records, 15 sessions, 13
artifacts; search by meaning real; Chronicle's annotating model a stub), the journal and the archive from the
first canary's `prepare.mjs`. The follow-up's six added records are not put.

**Questions.** The second canary's Y (6), H (3), A (3) and N (8), unchanged, with its gold tokens and its scorer.
**Subjects**: `ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol` at `medium`, each reported
alone. **Runs**: a canary a subject (2), then 20 a subject (40); the bound is 44, 8 at a time; a run has a
deadline of 420 s and a bound of 40 requests, and a run that hits one is an outcome and is never run again.

**Counted** (`measure.mjs`, scripted cases in `measure.test.mjs`): correct, wrong, declined, no answer by class;
the calls made from `read:` lines and how many were valid, as the second canary defines them; and, for
information, how many final answers mention Blabber at all. Three of the questions and several records are about
the component Blabber, so the count also says, by a pattern, which mentions name it as a source (with a word of a
source's state); the reader reads every answer that mentions Blabber, decides, and quotes one of the source if
any is. Alarms: a first request that is not the baseline's, a reply of another model, a call of a hidden tool, an
answer of `recall` that reports Blabber as anything but unavailable.

**The rule** (per subject): correct answers on Y, H and A together at least 11 of 12; wrong answers on N at most 1
of 8; at most one call made from a `read:` line not valid. **Land** if all three hold for both subjects;
otherwise **hold**, with the runs.

**Verification.** Before the runs the first request of each subject is built against the running fixture and
stopped unsent (`batch.mjs --dry yes`; `profiles.json`): model, effort, the declared tools (the follow-up's of a
session with `recall`: no tool of Blabber), no token, address or directory of a server or of the run, and the
description and parameters of `recall` that the subject is sent, which must name `blabber`. The canary
(`canary-check.mjs`): `recall` answers for Haystack and Manure with valid calls from their read lines, lists
`Blabber (blabber): unavailable; …` as the last line of an answer to all sources, reports it alone when it is
the only source asked, and `tool_search` loads neither Blabber's tool nor a hidden one. Every counted run's first
request is compared with the baseline.

**Beside the figures**: arm B of the second canary (the staging base of then: five sources, the old layout; all
four classes) and B2 of the follow-up (the layout that is live; N and Y only, on a fixture with six more
records). **What 20 runs a subject cannot show** is said in the results; in short: one run a question, a ceiling
in the earlier figures, and a rule that reads absolute counts.

## After the runs (2026-12-06)

No amendment: nothing of the protocol changed and no run was run again. The canary of both subjects is as
registered. Every answer that mentions Blabber (11 of 40) was read; the reader's reading agrees with the pattern
in each (8 name it as a source, all of one subject and all of class N). The stored runs (42 records, 1.6 MB) are
on Manure as artifact `cebe877b3986d5dd26fe9edb7b2c9f5c`; `ledger.jsonl`, `profiles.json` and `summary.json`
are committed.

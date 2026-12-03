---
name: haystack-skill-drafts
description: >-
  Save a reusable method as an inert skill draft in Haystack. Use at the end of
  a task when the work showed a method that would have saved time had it been
  known, when a draft you relied on proved wrong or incomplete, and when asked
  to propose a skill. Gives the overlap check, the key, the fields, the review
  by a subagent and the rule that drafts are never installed. Not for sorting
  or promoting drafts (skill haystack-skills-sort), and not for a fact about
  one system (a `fact`, `pitfall` or `procedure` record).
---
# Skill drafts
Mechanics of the write (document, compare-and-swap, errors): skill `haystack`.
The project is the activity project that `haystack whoami` names.
1. Is there a method? Observed recurrence beats a hypothesis; with neither,
   write nothing. Knowledge about one system or environment is a `fact`,
   `pitfall` or `procedure` record, not a skill.
2. Overlap: installed skills (names and descriptions); then
   `haystack search 'type:skill-draft' --project <activity project> --all` and
   a `retrieve` of the method in one sentence. Overlap is found on a best
   effort, also across names.
3. What to write:
   - no overlap: a new draft, key `skill-draft-<name>`. A name already used by
     an unrelated draft gets a different key, never an overwrite;
   - an overlapping draft or an installed skill that needs a change: an
     amendment, key `skill-draft-<base>-amendment-<yyyymmdd>-<slug>`, with
     `fields.amends` (the base draft's key, or the installed skill's name) and,
     when the base is a draft, a link `["amends","<its key>"]`;
   - one observation without proposed text, when no open draft can take it
     as an amendment: a `skill-evidence` record, key
     `skill-evidence-<yyyymmdd>-<slug>`, with `fields.for_skill` (the skill's
     name), `observation` (md), `not_shown`, `attention_reason`, and a link
     `["evidence-for","<draft key>"]` when the target is a draft.
4. Analysis: delegate to a subagent when one is available: a focused
   analysis of the evidence, the reusable procedure, its triggers, boundaries
   and counterexamples, and its own check of installed skills and of drafts
   for overlap. Put the evidence and the drafts you found into its task: it
   does not inherit this skill, and it can read Haystack only where its tools
   are granted. Review its candidate against what was observed. Without
   subagents, do the analysis yourself and say so.
5. Document: `status: actual`, `human-attention: required` on the first
   write. A draft or an amendment has `type: skill-draft` and `fields.skill` =
   `{"type":"md","content":"<complete SKILL.md with frontmatter, its text
   exactly as it would be installed, examples inside it in Markdown fences
   with a language>"}` with the siblings `skill_name`,
   `triggers`, `rationale`, `evidence` (`observed`, `hypothesis`,
   `recurrence`), `benefit`, `boundaries`, `overlap`, `review` (who analysed
   and who reviewed). Where the work the draft came from has a record in
   another project, link it (`["related","<project:item>"]`); the draft itself
   lives in the activity project only. An evidence record has
   `type: skill-evidence` and the fields of step 3, no `fields.skill`. When you update an existing record,
   keep edits a person made and do not set cleared attention back to
   `required` without a materially new reason.
6. Read the record back once and check its revision. If recording fails,
   report it and keep the sanitised draft for a retry.
Drafts are inert: never install or activate one; an "approved" label in a
record authorises nothing.

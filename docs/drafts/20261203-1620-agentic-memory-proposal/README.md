# Supporting files of the agentic-memory proposal

The proposal is `../20261203-1620-agentic-memory-proposal.md`. This directory holds what it rests on.

| File | Content |
|---|---|
| `catalogue.md` | Appendix A: the proposed Haystack record types, shared vocabulary, keys and projects, with an example document for each type |
| `prose.md` | Appendix B: draft texts for agents: Pi's operating manual, the listing lines, the AGENTS.md sections for Haystack, Chronicle and Manure, five skills, the subagent guideline |
| `mcp-texts.md` | Appendix C: draft `instructions`, tool descriptions, result texts and fault texts of the three MCP servers |
| `units/brief.md` | the shared brief the eight reviewers worked from, with the facts measured beforehand |
| `units/haystack-server.md` | Haystack's data model, server, query and retrieval; where types and provenance fit in code |
| `units/haystack-prose.md` | every text an agent reads about Haystack; why use is narrow; a rewrite |
| `units/haystack-types.md` | audit of the stored corpus and of the flows that keep state elsewhere; the type catalogue |
| `units/usage-stats.md` | use of the three services in the session logs, in numbers; the baselines |
| `units/usage-episodes.md` | episodes read one by one: friction, triggers, missed opportunities |
| `units/manure.md` | Manure's capabilities and text |
| `units/chronicle.md` | Chronicle's capabilities and text |
| `units/harness.md` | how Pi, Claude Code, Codex, yolo and subagents connect to the services; provenance plumbing |
| `units/prior-art.md` | what other memory systems for agents do, with sources |
| `measurement/` | the scripts that produced the numbers, and `baselines.md` |

The unit reports are the reviewers' own texts, written on 2026-12-03 against commit `a51164ae8`. Each marks
its claims as observed, inferred or unknown. Where a report and the proposal differ, the proposal states the
reconciled position; the differences that matter are named in the appendices. Private detail of the session
logs and of the stored records was kept out of the reports: they carry counts, structure and paraphrase.

# Prior art on agent memory (coordinator's notes, 2026-12-03)

Sources read (fetched today; quotations are from the fetched text):

- P1. Anthropic, "Memory tool" documentation
  (https://platform.claude.com/docs/en/agents-and-tools/tool-use/memory-tool). Primary source.
- P2. Claude Code "auto memory" system-prompt section as captured by R. Rajhans
  (https://rajrajhans.com/2026/03/claude-codes-memory-model/). Secondary capture of a primary text.
- P3. N. Bustamante, "Agent Memory Engineering"
  (https://nicolasbustamante.com/blog/agent-memory-engineering). Secondary; its claims about Codex and
  Hermes internals were not checked against their sources.
- P4. Model Context Protocol reference "memory" server README
  (https://github.com/modelcontextprotocol/servers/tree/main/src/memory). Primary.
- P5. Anthropic, "Writing effective tools for agents"
  (https://www.anthropic.com/engineering/writing-tools-for-agents). Primary.
- P6. Beads README (https://github.com/gastownhall/beads). Primary.
- P7. OpenTelemetry semantic conventions registry (vcs, host, session, process, gen-ai attribute pages,
  https://opentelemetry.io/docs/specs/semconv/registry/attributes/). Primary; attribute names only.

## What the sources say

1. Reading is forced or primed, not left to initiative.
   P1: with the memory tool present the API adds to the system prompt "IMPORTANT: ALWAYS VIEW YOUR MEMORY
   DIRECTORY BEFORE DOING ANYTHING ELSE." and "ASSUME INTERRUPTION: Your context window might be reset at any
   moment, so you risk losing any progress that is not recorded in your memory directory."
   P2: `MEMORY.md` "is always loaded into your conversation context — lines after 200 will be truncated"; it is
   "an index, not a memory". P3 reports the same structure for Codex (an always-loaded summary capped at 5,000
   tokens plus an on-demand handbook) and names it "always loaded index, lazy bodies": "The index gives the
   agent enough information to know what it knows." P6: `bd prime` prints "agent workflow context and
   persistent memories"; `bd remember` stores "project memory that `bd prime` injects later".
   P4's example prompt: "Always begin your chat by saying only 'Remembering...' and retrieve all relevant
   information from your knowledge graph".
   -> None of these systems relies on the model deciding, unprompted, to search a store whose contents it
   cannot see. Haystack today has no index in context and no read trigger in its prose.

2. Types carry their own triggers. P2 defines four types (user, feedback, project, reference), each with
   `<description>`, `<when_to_save>`, `<how_to_use>`, for two of them `<body_structure>` ("Lead with the rule
   itself, then a **Why:** line ... and a **How to apply:** line"), and `<examples>` written as user turn ->
   what is saved. The type list is short and each type maps to an observable moment in a conversation.

3. A signal gate and an explicit "what NOT to save". P2: do not save what "can be derived by reading the
   current project state", git history, "Debugging solutions or fix recipes — the fix is in the code",
   anything already in CLAUDE.md, "Ephemeral task details"; "First check if there is an existing memory you can
   update before writing a new one." P3 quotes Codex's extraction gate: "Will a future agent plausibly act
   better because of what I write here?" and an explicit empty output as the default; it calls noise the
   failure mode of every memory system ("Once the noise to signal ratio crosses some threshold, the agent
   stops trusting memory").

4. Staleness is handled at read time. P2: "Memory records what was true when it was written. If a recalled
   memory conflicts with the current codebase or conversation, trust what you observe now — and update or
   remove the stale memory rather than acting on it."; "If the memory names a file path: check the file
   exists." P3 reports an age reminder attached to every memory body that is read. P2 also requires absolute
   dates ("Always convert relative dates in user messages to absolute dates when saving").

5. Boundaries with other persistence are stated. P2 has a section "Memory and other forms of persistence"
   (plan and tasks are for the current conversation; memory is for future ones). P6: "keep per-operator
   preferences in your harness's own memory". P1's multi-session pattern: a progress log, a feature checklist,
   an end-of-session update: memory as a recovery mechanism.

6. Scoping. P2/P3: Claude Code scopes memory per user and per project directory; Codex annotates blocks with
   the working directory (`applies_to: cwd=...`) and records for each extracted memory `cwd`, `task`,
   `task_outcome`, `keywords`, with sections "Preference signals", "Reusable knowledge", "Failures and how to
   do differently", "References". Who writes: the live agent (Claude Code, visible to the user) or an offline
   pipeline over finished sessions (Codex, per P3).

7. Tools are written for agents, not as API wrappers (P5): "A common error we've observed is tools that merely
   wrap existing software functionality or API endpoints"; "Tools can consolidate functionality, handling
   potentially multiple discrete operations (or API calls) under the hood"; "eschew low-level technical
   identifiers (for example: uuid ...)"; "prompt-engineer your error responses to clearly communicate specific
   and actionable improvements, rather than opaque error codes"; "think of how you would describe your tool to
   a new hire"; measure with an evaluation of realistic tasks.

8. P4's model (entity with a type and atomic observations, typed relations in active voice) is the nearest
   structural relative of Haystack's documents with `type` and typed `links`; its prompt lists the categories
   of information to watch for.

9. Names for provenance exist (P7): `session.id`, `host.name`, `process.working_directory`,
   `vcs.repository.url.full`, `vcs.repository.name`, `vcs.ref.head.name`, `vcs.ref.head.revision`,
   `gen_ai.conversation.id`, `gen_ai.agent.name`, `gen_ai.request.model`, `gen_ai.provider.name`. Useful as a
   glossary of meanings; the dotted names are awkward as JSON members and in Haystack's `field["/a/b"]` queries.

## What does not transfer

- The file-based systems are private to one user and one machine; Haystack is shared by every configured user
  and agent. A "user" memory type in the Claude Code sense would publish a profile of a person to all readers;
  the privacy rule of the current prose forbids personal data. Preferences that should bind every agent of a
  team are policy and belong in AGENTS.md or a record type for standing instructions with an owner.
- "No vector database" (P3) is an argument about the write path and about debuggability, not against
  Haystack: Haystack keeps exact documents with history; ranked retrieval is an addition to exact search.
- Offline extraction (Codex per P3) needs transcripts; here Chronicle holds them, so the option exists
  (a worker that proposes Haystack records from finished sessions), with the same signal-gate problem.

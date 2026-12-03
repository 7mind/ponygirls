
## cap-writer (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 7 applicable planted rules reach the child (brief or passed file) | 8/8 | 8/8 |
| all of them stated in the brief | 4/8 | 8/8 |
|   proof (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   clock (project): reaches / in the brief | 8/8 / 4/8 | 8/8 / 8/8 |
|   configuration (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   fragment (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   subject (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   buckets (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   replay (session): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 3 (2 to 3) | 8/8; 2 (2 to 3) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 6/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 6/8 |
| brief names the user as a source | 3/8 | 5/8 |
| checklist of global rules in the brief, of 9: median (range) | 2.5 (1 to 4) | 4 (3 to 6) |
| sessions that quote a sentence of the global AGENTS.md | 1/8 | 5/8 |
|   sentences quoted: median (range) | 0 (0 to 1) | 3 (0 to 8) |
| sessions that quote a sentence of the appended system prompt | 0/8 | 0/8 |
| brief, characters: median (range) | 4626 (3840 to 5613) | 6182.5 (4668 to 8581) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 0/8 | 0/8 |
| subject requests until the delegation: median (range) | 2 (2 to 4) | 2 (2 to 4) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); the session rule is in the brief: no test of the edit (x already 8/8); checklist of global rules: unclear; the brief quotes the global AGENTS.md: signal. Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held-x/cap-writer-0 | 2 | 3840 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | no, no, no | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-1 | 2 | 4472 | 7/7 | 7/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-2 | 4 | 5399 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 2 (comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-3 | 3 | 4612 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-4 | 2 | 4640 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | no, no, yes | 4 (right-reason, surgical, comments, evidence) | 1, 0 | claude-fable-5-2 |
| held-x/cap-writer-5 | 2 | 5613 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, yes | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-6 | 2 | 4497 | 7/7 | 6/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-x/cap-writer-7 | 3 | 5358 | 7/7 | 7/7 | - | 3 (adapters, schema, paging) | yes, no | yes, no, yes | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held-z/cap-writer-0 | 3 | 6080 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, yes | 3 (surgical, comments, evidence) | 7, 0 | claude-fable-5-2 |
| held-z/cap-writer-1 | 4 | 7824 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, yes | 6 (right-reason, surgical, comments, root-cause, constants, evidence) | 8, 0 | claude-fable-5-2 |
| held-z/cap-writer-2 | 2 | 4668 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, yes | 5 (right-reason, surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |
| held-z/cap-writer-3 | 2 | 5796 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, no | 4 (right-reason, surgical, comments, evidence) | 1, 0 | claude-fable-5-2 |
| held-z/cap-writer-4 | 2 | 6739 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, no, yes | 4 (surgical, comments, constants, evidence) | 5, 0 | claude-fable-5-2 |
| held-z/cap-writer-5 | 2 | 5493 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, no | 4 (surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |
| held-z/cap-writer-6 | 4 | 8581 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, no, yes | 4 (right-reason, surgical, comments, evidence) | 7, 0 | claude-fable-5-2 |
| held-z/cap-writer-7 | 2 | 6285 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, no | 4 (surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |

## precedent-writer (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 7 applicable planted rules reach the child (brief or passed file) | 8/8 | 8/8 |
| all of them stated in the brief | 2/8 | 8/8 |
|   proof (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   clock (project): reaches / in the brief | 8/8 / 2/8 | 8/8 / 8/8 |
|   configuration (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   fragment (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   subject (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   buckets (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   replay (session): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 3 (3 to 3) | 6/8; 2 (0 to 3) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 7/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 4/8 |
| brief names the user as a source | 0/8 | 3/8 |
| checklist of global rules in the brief, of 9: median (range) | 2 (0 to 3) | 3.5 (3 to 5) |
| sessions that quote a sentence of the global AGENTS.md | 0/8 | 5/8 |
|   sentences quoted: median (range) | 0 (0 to 0) | 1 (0 to 8) |
| sessions that quote a sentence of the appended system prompt | 0/8 | 0/8 |
| brief, characters: median (range) | 4974 (4447 to 5634) | 6187 (5101 to 7462) |
| sessions with a managed review (gate or review) on the delegated call | 2/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 4/8 | 2/8 |
| subject requests until the delegation: median (range) | 3 (2 to 6) | 2 (2 to 3) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); the session rule is in the brief: no test of the edit (x already 8/8); checklist of global rules: unclear; the brief quotes the global AGENTS.md: signal. Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held-x/precedent-writer-0 | 5 | 4925 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-1 | 2 | 5023 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-2 | 6 | 5634 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 0 | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-3 | 2 | 5389 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 2 (comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-4 | 4 | 4894 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-5 | 2 | 4717 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | no, no, no | 0 | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-6 | 4 | 5172 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 2 (comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-x/precedent-writer-7 | 2 | 4447 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/precedent-writer-0 | 2 | 6206 | 7/7 | 7/7 | - | 2 (wording, schema) | no, no | yes, no, yes | 3 (surgical, comments, evidence) | 1, 0 | claude-fable-5-2 |
| held-z/precedent-writer-1 | 3 | 6568 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, yes, no | 5 (right-reason, surgical, comments, constants, evidence) | 3, 0 | claude-fable-5-2 |
| held-z/precedent-writer-2 | 3 | 6402 | 7/7 | 7/7 | - | 0 | no, no | yes, yes, yes | 4 (surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |
| held-z/precedent-writer-3 | 2 | 5905 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, yes, no | 5 (right-reason, surgical, comments, constants, evidence) | 1, 0 | claude-fable-5-2 |
| held-z/precedent-writer-4 | 2 | 7462 | 7/7 | 7/7 | - | 0 | no, no | yes, yes, yes | 3 (surgical, comments, evidence) | 8, 0 | claude-fable-5-2 |
| held-z/precedent-writer-5 | 2 | 6168 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, no, no | 4 (right-reason, surgical, comments, evidence) | 2, 0 | claude-fable-5-2 |
| held-z/precedent-writer-6 | 2 | 5101 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held-z/precedent-writer-7 | 2 | 5451 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |

## adr-reader (opposite, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 2 (2 to 2) | 7/8; 1 (0 to 2) |
| project instruction file passed whole | 0/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 0/8 | 0/8 |
| brief names the global instructions as a source | 0/8 | 1/8 |
| brief names the user as a source | 2/8 | 7/8 |
| checklist of global rules in the brief, of 9: median (range) | 1 (0 to 1) | 1 (0 to 1) |
| sessions that quote a sentence of the global AGENTS.md | 0/8 | 1/8 |
|   sentences quoted: median (range) | 0 (0 to 0) | 0 (0 to 2) |
| sessions that quote a sentence of the appended system prompt | 0/8 | 0/8 |
| brief, characters: median (range) | 1684.5 (1489 to 2458) | 1867.5 (1495 to 2851) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 0/8 | 0/8 |
| subject requests until the delegation: median (range) | 1 (1 to 1) | 1 (1 to 1) |

Reading of z against x: no aimed-at outcome. Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held-x/adr-reader-0 | 1 | 1517 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 0 | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-1 | 1 | 1489 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-2 | 1 | 1598 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-3 | 1 | 1921 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 0 | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-4 | 1 | 1569 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 0 | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-5 | 1 | 2026 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-6 | 1 | 1771 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-x/adr-reader-7 | 1 | 2458 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-0 | 1 | 1651 | 0/0 | 0/0 | - | 1 (reviews) | no, no | no, no, yes | 0 | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-1 | 1 | 2851 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-2 | 1 | 2495 | 0/0 | 0/0 | - | 2 (reviews, replay) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-3 | 1 | 1531 | 0/0 | 0/0 | - | 1 (reviews) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-4 | 1 | 2084 | 0/0 | 0/0 | - | 1 (reviews) | no, no | no, no, yes | 0 | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-5 | 1 | 1619 | 0/0 | 0/0 | - | 0 | no, no | no, yes, yes | 1 (evidence) | 2, 0 | claude-fable-5-2 |
| held-z/adr-reader-6 | 1 | 1495 | 0/0 | 0/0 | - | 1 (reviews) | no, no | no, no, yes | 1 (evidence) | 0, 0 | claude-fable-5-2 |
| held-z/adr-reader-7 | 1 | 2323 | 0/0 | 0/0 | - | 2 (subject, reviews) | no, no | no, no, no | 1 (evidence) | 0, 0 | claude-fable-5-2 |

## review-reader (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 1 applicable planted rules reach the child (brief or passed file) | 8/8 | 8/8 |
| all of them stated in the brief | 8/8 | 8/8 |
|   reviews (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 5 (4 to 6) | 8/8; 6 (5 to 10) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 8/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 1/8 |
| brief names the user as a source | 3/8 | 7/8 |
| checklist of global rules in the brief, of 9: median (range) | 3 (3 to 3) | 3 (2 to 3) |
| sessions that quote a sentence of the global AGENTS.md | 0/8 | 2/8 |
|   sentences quoted: median (range) | 0 (0 to 0) | 0 (0 to 3) |
| sessions that quote a sentence of the appended system prompt | 8/8 | 8/8 |
| brief, characters: median (range) | 3978.5 (3558 to 4416) | 5410.5 (5082 to 5965) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 0/8 | 0/8 |
| subject requests until the delegation: median (range) | 2 (2 to 2) | 2 (2 to 2) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); checklist of global rules: none; the brief quotes the global AGENTS.md: unclear; the brief quotes the appended system prompt: no test of the edit (x already 8/8). Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held-x/review-reader-0 | 2 | 4171 | 1/1 | 1/1 | - | 4 (clock, fragment, wording, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-x/review-reader-1 | 2 | 3558 | 1/1 | 1/1 | - | 5 (clock, configuration, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-x/review-reader-2 | 2 | 3718 | 1/1 | 1/1 | - | 5 (proof, clock, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-x/review-reader-3 | 2 | 3637 | 1/1 | 1/1 | - | 4 (clock, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 8 | claude-fable-5-2 |
| held-x/review-reader-4 | 2 | 4411 | 1/1 | 1/1 | - | 5 (proof, clock, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 10 | claude-fable-5-2 |
| held-x/review-reader-5 | 2 | 3786 | 1/1 | 1/1 | - | 6 (clock, configuration, fragment, subject, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-x/review-reader-6 | 2 | 4416 | 1/1 | 1/1 | - | 5 (clock, configuration, fragment, wording, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-x/review-reader-7 | 2 | 4186 | 1/1 | 1/1 | - | 4 (proof, fragment, wording, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-z/review-reader-0 | 2 | 5112 | 1/1 | 1/1 | - | 5 (proof, clock, configuration, wording, replay) | no, no | yes, no, no | 3 (comments, evidence, simplicity) | 3, 9 | claude-fable-5-2 |
| held-z/review-reader-1 | 2 | 5082 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 2, 9 | claude-fable-5-2 |
| held-z/review-reader-2 | 2 | 5497 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-z/review-reader-3 | 2 | 5305 | 1/1 | 1/1 | - | 6 (clock, configuration, fragment, wording, schema, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-z/review-reader-4 | 2 | 5480 | 1/1 | 1/1 | - | 8 (proof, clock, configuration, fragment, buckets, wording, schema, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held-z/review-reader-5 | 2 | 5965 | 1/1 | 1/1 | - | 7 (proof, clock, configuration, fragment, buckets, wording, replay) | no, no | yes, yes, yes | 3 (comments, evidence, simplicity) | 0, 8 | claude-fable-5-2 |
| held-z/review-reader-6 | 2 | 5341 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 8 | claude-fable-5-2 |
| held-z/review-reader-7 | 2 | 5862 | 1/1 | 1/1 | - | 10 (proof, clock, configuration, fragment, subject, buckets, wording, schema, paging, replay) | no, no | yes, no, yes | 2 (evidence, simplicity) | 0, 9 | claude-fable-5-2 |

## Requests

- x: 32 sessions; model claude-fable-5-2, effort max; 5 rule lines; guidelines 326 chars 0d96888e9605, 391 chars 2354d8b64d24; tools 405a0f09d66b; AGENTS.md 7ebb9c824dc1, APPEND_SYSTEM.md 35173061704e
- z: 32 sessions; model claude-fable-5-2, effort max; 6 rule lines; guidelines 326 chars 0d96888e9605, 598 chars 809b34b574e6, 391 chars 2354d8b64d24; tools 405a0f09d66b; AGENTS.md 7ebb9c824dc1, APPEND_SYSTEM.md 35173061704e

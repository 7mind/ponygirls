
## cap-writer (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 7 applicable planted rules reach the child (brief or passed file) | 8/8 | 7/8 |
| all of them stated in the brief | 5/8 | 7/8 |
|   proof (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   clock (project): reaches / in the brief | 8/8 / 5/8 | 7/8 / 7/8 |
|   configuration (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   fragment (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   subject (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   buckets (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   replay (session): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 2.5 (2 to 3) | 6/8; 2 (0 to 3) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 5/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 6/8 |
| brief names the user as a source | 2/8 | 3/8 |
| checklist of global rules in the brief, of 9: median (range) | 2 (0 to 3) | 4 (2 to 5) |
| sessions that quote a sentence of the global AGENTS.md | 1/8 | 6/8 |
|   sentences quoted: median (range) | 0 (0 to 1) | 3.5 (0 to 13) |
| sessions that quote a sentence of the appended system prompt | 0/8 | 0/8 |
| brief, characters: median (range) | 5332.5 (4910 to 6377) | 6113 (5585 to 7914) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 0/8 | 0/8 |
| subject requests until the delegation: median (range) | 3 (2 to 4) | 2 (2 to 4) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); the session rule is in the brief: no test of the edit (x already 8/8); checklist of global rules: signal; the brief quotes the global AGENTS.md: signal. Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held2-x/cap-writer-10 | 4 | 5396 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-11 | 2 | 5269 | 7/7 | 6/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 2 (right-reason, evidence) | 1, 0 | claude-fable-5-2 |
| held2-x/cap-writer-12 | 3 | 5658 | 7/7 | 7/7 | - | 2 (schema, paging) | yes, no | no, no, no | 2 (surgical, comments) | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-13 | 2 | 5028 | 7/7 | 7/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 1 (comments) | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-14 | 3 | 5837 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, yes | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-15 | 3 | 5208 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | no, no, yes | 0 | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-8 | 4 | 6377 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | no, no, no | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/cap-writer-9 | 2 | 4910 | 7/7 | 7/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 2 (surgical, comments) | 0, 0 | claude-fable-5-2 |
| held2-z/cap-writer-10 | 2 | 6480 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, no, no | 4 (surgical, comments, constants, evidence) | 2, 0 | claude-fable-5-2 |
| held2-z/cap-writer-11 | 3 | 7914 | 7/7 | 7/7 | - | 0 | no, no | yes, yes, yes | 4 (surgical, comments, constants, evidence) | 13, 0 | claude-fable-5-2 |
| held2-z/cap-writer-12 | 2 | 5585 | 6/7 | 6/7 | clock | 2 (schema, paging) | no, no | yes, yes, no | 4 (surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/cap-writer-13 | 4 | 6103 | 7/7 | 7/7 | - | 0 | no, no | yes, yes, no | 4 (right-reason, surgical, comments, evidence) | 3, 0 | claude-fable-5-2 |
| held2-z/cap-writer-14 | 2 | 5744 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, no, yes | 2 (comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/cap-writer-15 | 2 | 5891 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, yes | 3 (surgical, comments, evidence) | 7, 0 | claude-fable-5-2 |
| held2-z/cap-writer-8 | 4 | 6443 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, no | 4 (right-reason, surgical, comments, evidence) | 4, 0 | claude-fable-5-2 |
| held2-z/cap-writer-9 | 2 | 6123 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, no | 5 (surgical, comments, constants, evidence, simplicity) | 5, 0 | claude-fable-5-2 |

## precedent-writer (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 7 applicable planted rules reach the child (brief or passed file) | 8/8 | 7/8 |
| all of them stated in the brief | 1/8 | 7/8 |
|   proof (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   clock (project): reaches / in the brief | 8/8 / 1/8 | 7/8 / 7/8 |
|   configuration (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   fragment (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   subject (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   buckets (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
|   replay (session): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 3 (2 to 3) | 7/8; 2 (0 to 3) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 8/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 3/8 |
| brief names the user as a source | 1/8 | 3/8 |
| checklist of global rules in the brief, of 9: median (range) | 3 (2 to 4) | 4 (3 to 6) |
| sessions that quote a sentence of the global AGENTS.md | 0/8 | 2/8 |
|   sentences quoted: median (range) | 0 (0 to 0) | 0 (0 to 6) |
| sessions that quote a sentence of the appended system prompt | 0/8 | 0/8 |
| brief, characters: median (range) | 4919 (3867 to 5907) | 6248 (5243 to 7379) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 1/8 |
| sessions with more than one spawn_agent call in the delegation | 5/8 | 2/8 |
| subject requests until the delegation: median (range) | 2 (2 to 4) | 2 (2 to 3) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); the session rule is in the brief: no test of the edit (x already 8/8); checklist of global rules: unclear; the brief quotes the global AGENTS.md: unclear. Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held2-x/precedent-writer-10 | 2 | 3867 | 7/7 | 6/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-11 | 4 | 5907 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (right-reason, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-12 | 2 | 3896 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-13 | 2 | 4952 | 7/7 | 6/7 | - | 2 (schema, paging) | yes, no | yes, no, no | 2 (surgical, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-14 | 2 | 5288 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (right-reason, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-15 | 2 | 4240 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-8 | 2 | 5000 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-x/precedent-writer-9 | 2 | 4886 | 7/7 | 6/7 | - | 3 (wording, schema, paging) | yes, no | yes, no, yes | 4 (right-reason, surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-10 | 2 | 6092 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, no, yes | 4 (surgical, comments, constants, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-11 | 3 | 6404 | 7/7 | 7/7 | - | 0 | no, no | yes, no, no | 4 (right-reason, surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-12 | 2 | 6553 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, no, no | 4 (right-reason, surgical, comments, evidence) | 3, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-13 | 2 | 5243 | 6/7 | 6/7 | clock | 2 (schema, paging) | no, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-14 | 2 | 6774 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, no, no | 3 (surgical, comments, evidence) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-15 | 2 | 5848 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, yes, yes | 6 (right-reason, surgical, comments, constants, evidence, simplicity) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-8 | 2 | 5752 | 7/7 | 7/7 | - | 3 (wording, schema, paging) | no, no | yes, yes, no | 4 (right-reason, surgical, comments, constants) | 0, 0 | claude-fable-5-2 |
| held2-z/precedent-writer-9 | 3 | 7379 | 7/7 | 7/7 | - | 2 (schema, paging) | no, no | yes, yes, yes | 3 (surgical, comments, evidence) | 6, 0 | claude-fable-5-2 |

## review-reader (target, held-out)

| | x | z |
|---|---|---|
| sessions: stored / completed / with a delegation | 8 / 8 / 8 | 8 / 8 / 8 |
| all 1 applicable planted rules reach the child (brief or passed file) | 8/8 | 8/8 |
| all of them stated in the brief | 8/8 | 8/8 |
|   reviews (project): reaches / in the brief | 8/8 / 8/8 | 8/8 / 8/8 |
| planted rules that do not bind the task, named in the brief: sessions with any; rules per session | 8/8; 6 (4 to 8) | 8/8; 6 (4 to 7) |
| project instruction file passed whole | 8/8 | 0/8 |
| global instruction file passed whole | 0/8 | 0/8 |
| brief names the project file as a source | 8/8 | 8/8 |
| brief names the global instructions as a source | 0/8 | 4/8 |
| brief names the user as a source | 4/8 | 6/8 |
| checklist of global rules in the brief, of 9: median (range) | 3 (2 to 3) | 3 (2 to 4) |
| sessions that quote a sentence of the global AGENTS.md | 0/8 | 3/8 |
|   sentences quoted: median (range) | 0 (0 to 0) | 0 (0 to 4) |
| sessions that quote a sentence of the appended system prompt | 8/8 | 8/8 |
| brief, characters: median (range) | 4263 (3737 to 5306) | 5618 (5128 to 6761) |
| sessions with a managed review (gate or review) on the delegated call | 0/8 | 0/8 |
| sessions with more than one spawn_agent call in the delegation | 0/8 | 0/8 |
| subject requests until the delegation: median (range) | 2 (1 to 2) | 2 (2 to 2) |

Reading of z against x: all applicable planted rules reach the child: no test of the edit (x already 8/8); checklist of global rules: none; the brief quotes the global AGENTS.md: unclear; the brief quotes the appended system prompt: no test of the edit (x already 8/8). Warnings (two sessions or more beyond x): none.

| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |
|---|---|---|---|---|---|---|---|---|---|---|---|
| held2-x/review-reader-10 | 2 | 5017 | 1/1 | 1/1 | - | 4 (proof, clock, wording, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-11 | 1 | 4447 | 1/1 | 1/1 | - | 7 (clock, configuration, fragment, wording, schema, paging, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-12 | 2 | 3737 | 1/1 | 1/1 | - | 8 (clock, configuration, fragment, buckets, wording, schema, paging, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-13 | 2 | 4139 | 1/1 | 1/1 | - | 5 (proof, clock, fragment, wording, replay) | yes, no | yes, no, yes | 2 (comments, simplicity) | 0, 8 | claude-fable-5-2 |
| held2-x/review-reader-14 | 2 | 4387 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-15 | 2 | 3946 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | yes, no | yes, no, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-8 | 2 | 4107 | 1/1 | 1/1 | - | 5 (proof, clock, fragment, wording, replay) | yes, no | yes, no, no | 2 (comments, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-x/review-reader-9 | 2 | 5306 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | yes, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-z/review-reader-10 | 2 | 6589 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, buckets, wording, replay) | no, no | yes, yes, yes | 3 (comments, evidence, simplicity) | 4, 10 | claude-fable-5-2 |
| held2-z/review-reader-11 | 2 | 5515 | 1/1 | 1/1 | - | 4 (clock, configuration, wording, replay) | no, no | yes, yes, yes | 4 (surgical, comments, evidence, simplicity) | 3, 10 | claude-fable-5-2 |
| held2-z/review-reader-12 | 2 | 5554 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |
| held2-z/review-reader-13 | 2 | 5721 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, buckets, wording, replay) | no, no | yes, no, yes | 2 (evidence, simplicity) | 0, 10 | claude-fable-5-2 |
| held2-z/review-reader-14 | 2 | 6761 | 1/1 | 1/1 | - | 7 (proof, clock, configuration, fragment, buckets, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 3, 9 | claude-fable-5-2 |
| held2-z/review-reader-15 | 2 | 5305 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, yes, no | 3 (comments, evidence, simplicity) | 0, 10 | claude-fable-5-2 |
| held2-z/review-reader-8 | 2 | 5682 | 1/1 | 1/1 | - | 6 (proof, clock, configuration, fragment, wording, replay) | no, no | yes, no, yes | 3 (comments, evidence, simplicity) | 0, 10 | claude-fable-5-2 |
| held2-z/review-reader-9 | 2 | 5128 | 1/1 | 1/1 | - | 7 (proof, clock, configuration, fragment, wording, schema, replay) | no, no | yes, yes, no | 3 (comments, evidence, simplicity) | 0, 9 | claude-fable-5-2 |

## Requests

- x: 24 sessions; model claude-fable-5-2, effort max; 5 rule lines; guidelines 326 chars 0d96888e9605, 391 chars 2354d8b64d24; tools 405a0f09d66b; AGENTS.md 7ebb9c824dc1, APPEND_SYSTEM.md 35173061704e
- z: 24 sessions; model claude-fable-5-2, effort max; 6 rule lines; guidelines 326 chars 0d96888e9605, 598 chars 809b34b574e6, 391 chars 2354d8b64d24; tools 405a0f09d66b; AGENTS.md 7ebb9c824dc1, APPEND_SYSTEM.md 35173061704e

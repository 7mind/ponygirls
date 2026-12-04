# Patches against upstream pi

The three changes of `../20261204-1830-pi-upstream-session-cost.md` as diffs against `earendil-works/pi` `main`
at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04), with the message of each commit. They apply in the
order of their numbers; each also applies alone.

| File | Commit on the branch `fix/session-cost-per-event` | Touches |
|---|---|---|
| `1-context-event-copy.patch` | 97d16f7da4669b45d8419015ce7e45e4428163c7 | `src/core/extensions/runner.ts`, `src/utils/clone-data.ts`, two test files |
| `2-boundary-preview-without-drafts.patch` | ad20137d44fe61b45d0481f17babc1824857fa12 | `src/core/agent-session.ts`, one test file |
| `3-session-leaf-path.patch` | 58ac7123757327f5847f56e297d6cdbcac9b4da3 | `src/core/session-manager.ts`, one test file |

Nothing here has been submitted.

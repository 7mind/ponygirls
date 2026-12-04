# Patches against upstream pi

The two changes offered upstream (`../20261204-1830-pi-upstream-session-cost.md`, section 5) as diffs against
`earendil-works/pi` `main` at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04), with the message of each
commit. They apply in the order of their numbers; each also applies alone.

| File | Commit on the branch `fix/boundary-preview-and-leaf-path` | Touches |
|---|---|---|
| `1-boundary-preview-without-drafts.patch` | 590bdce5ff3ecfd433c0b3e5300ba35fa70f6b5d | `src/core/agent-session.ts`, `test/suite/agent-session-boundary-preview.test.ts` |
| `2-session-leaf-path.patch` | 38a436ebb37ec852e0630873d3fe707975cc9030 | `src/core/session-manager.ts`, `test/session-manager/leaf-path.test.ts` |

The copy of the `context` event is not among them: it stays a local patch. Nothing here has been submitted.

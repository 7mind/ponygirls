# Patches against upstream pi

The two changes offered upstream (`../20261204-1830-pi-upstream-session-cost.md`, section 6) as diffs against
`earendil-works/pi` `main` at 41ceb4da736e18d7df8b5c0eef7479a23b2cd629 (2026-12-04), with the message of each
commit. They apply in the order of their numbers; each also applies alone.

| File | Commit on the branch `fix/boundary-preview-and-leaf-path-2` | Touches |
|---|---|---|
| `1-boundary-preview-without-drafts.patch` | ef6360f0980c779dca1ca2c7e3155be3a1f1ec6f | `src/core/agent-session.ts`, `test/suite/agent-session-boundary-preview.test.ts` |
| `2-session-leaf-path.patch` | bce15222b65fb1452605bdae7d453c2ccbe6441d | `src/core/session-manager.ts`, `test/session-manager/leaf-path.test.ts` |

`not-applied/context-event-copy.patch` is the local patch of the copy of the `context` event as it was when it
was taken out of the build (against pi 1.7.0 with the 22 earlier local patches; section 3 of the draft). It is
a record, not a build input, and is not offered upstream.

Nothing here has been submitted.

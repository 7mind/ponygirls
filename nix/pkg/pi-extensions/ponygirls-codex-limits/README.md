# Codex maximum context

Loaded by `nix/hm/pi.nix`. Overlays only `openai-codex` model metadata, retaining Pi's built-in authentication and streaming implementation. It does not register a native provider or affect the separate `openai` provider or OpenAI-compatible third-party endpoints.

Requires this repository's Pi `model-metadata-overlay.patch`. The configuration-form `modelMetadata` hook preserves provider transport classification, so subagents receive the discovered limits through their existing bounded public model descriptor. Native/custom-stream providers remain rejected; worker catalog defaults do not replace discovered limits.

At session startup and subsequent Pi model-catalog refreshes, query Codex's authenticated model catalog. Match exact model slugs already known to Pi; select `max_context_window` when present, otherwise `context_window`. Missing metadata leaves Pi's catalog value unchanged except for the pinned rollout fallbacks below. New model IDs are not fabricated: they require Pi's remaining model/transport metadata. Configured models and unrelated fields are preserved; explicit user `models.json` `modelOverrides` take precedence.

### Rollout fallbacks

For `gpt-6.3-astra`, successful authenticated discovery without a limit uses **872,000 tokens** (`max_context_window` from `codex debug models --bundled` in Codex 0.178.0). OpenAI's direct Responses API documentation separately states a 1,050,000-token context window; that value is not the Codex CLI's maximum context override.

After a successful authenticated discovery against the official endpoint, missing limits for exact IDs `gpt-6.2-astra` and `gpt-6.2-sol` use **872,000 tokens**, from OpenAI's [bundled Codex catalog at `6c0cee502d215e5df2dd9a303cf2e252229c9e12`](https://github.com/openai/codex/blob/6c0cee502d215e5df2dd9a303cf2e252229c9e12/codex-rs/models-manager/models.json). Any defined live limit takes precedence, including a smaller value. `/codex-limits` identifies loaded bundled fallbacks separately from live limits. No other family members, aliases, or future versions inherit them.

The fallbacks follow the existing account/endpoint invalidation and publication rules. They do not activate before discovery or after an initial discovery failure. A same-scope failure retains previously published values. Pi must independently know the model definition (its public catalog refresh already supplies GPT-6.2); these overrides do not create models or establish account availability. This is a bounded mitigation for an authenticated catalog rollout gap, not live per-account evidence of maximum-window acceptance.

Metadata-only live reproduction: Pi's refreshed catalog supplied both GPT-6.2 IDs, but authenticated Codex discovery omitted them with client versions `0.165.0`, `0.167.1`, and `0.169.1`. Before the fallback their effective context limits remained 272,000 (Astra) and 500,000 (Sol). The live-check script now reports `catalogContext: null` when a model appeared only during refresh, instead of dereferencing a missing startup entry.

The quick model picker can set a smaller window on the active session model. Synchronization keeps that window without lowering the catalog maximum. If a refresh lowers the maximum below the chosen window, Pi warns and returns to Auto for the session; saved favourites remain unchanged.

**Output limits remain Pi's catalog values.** The inspected Codex discovery contract has no output-token maximum; neither its context window nor its truncation policy is an output limit.

- `/codex-limits`: show discovery state and selected limits.
- `/codex-limits refresh`: retry discovery and synchronize the selected model.
- Network access obeys Pi's offline setting. No persistent cache, credentials, or provider responses are written by this extension.
- Catalog/discovery failures produce a warning at startup/manual refresh; Pi's picker reports failures during its own refresh. A built-in catalog refresh failure does not suppress limit discovery or scope invalidation; both errors remain observable if both fail. Same-account/endpoint last-known limits remain usable after a discovery failure. Account or endpoint changes invalidate discovered limits even during offline refresh. Missing limits for the selected model produce a warning.
- Discovery has a 10-second deadline, a 2-MiB response bound, and no redirects. Nonstandard provider endpoints disable discovery rather than sending credentials to a different endpoint.
- Active metadata is synchronized on startup, selection, input (before prompt compaction), and before agent start. Authentication acquired after startup can trigger deferred discovery on the next prompt.

The discovery request's `client_version=0.165.0` matches this repository's pinned Codex version at implementation time. It identifies the catalog protocol/client compatibility, not per-model configuration.

## Contract evidence

Inspected upstream OpenAI Codex `main` on 2026-11-08:

- [`codex-rs/codex-api/src/endpoint/models.rs`](https://github.com/openai/codex/blob/main/codex-rs/codex-api/src/endpoint/models.rs): GET `models?client_version=...`, `{models: [...]}` response.
- [`codex-rs/protocol/src/openai_models.rs`](https://github.com/openai/codex/blob/main/codex-rs/protocol/src/openai_models.rs): `context_window`, `max_context_window` (maximum permitted configuration override), no output maximum.
- [`codex-rs/model-provider/src/bearer_auth_provider.rs`](https://github.com/openai/codex/blob/main/codex-rs/model-provider/src/bearer_auth_provider.rs): bearer authentication and optional account header.

This opts into the advertised maximum override, not Codex CLI's default context policy. Metadata discovery does not prove that a full-window inference succeeds for every model/account.

## Validation

From the repository root:

```bash
nix build .#checks.x86_64-linux.ponygirls-codex-limits --no-link -L
```

For a separate, metadata-only live acceptance check (uses configured Codex OAuth, may refresh it, prints only model IDs/limits):

```bash
PI_PACKAGE_ROOT=/path/to/installed/pi-monorepo PI_OFFLINE=1 PI_TELEMETRY=0 \
  node nix/pkg/pi-extensions/ponygirls-codex-limits/live-check.mjs
```

`PI_OFFLINE=1` disables unrelated Pi catalog traffic; the script explicitly enables only the Codex discovery refresh. It fails when Codex is unconfigured or no known model receives live limits. It sends no prompts or repository contents.

The Nix check performs strict TypeScript checking, parser/provider tests, the same provider contract against memory and real local HTTP adapters, transport boundary checks, lifecycle checks, actual Pi extension-loader/model-runtime checks, and Codex-to-subagent descriptor/auth composition. Overlay tests cover configured-model preservation, user precedence, non-chat isolation, invalid overrides, rejected publication, cancellation, and inherited streaming. External OpenAI availability is not a CI dependency.

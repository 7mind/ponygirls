# Unit S6b: the embedding runtime as a Home Manager user service

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); section 5 of
`docs/drafts/20261205-1815-local-search-engine.md` (the proposal: what the engine needs of an embedding service).

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.

## Purpose

The local search engine of the Pi extensions embeds text through a service that speaks the OpenAI embeddings API
and publishes a manifest of what it serves (`embedding-manifest-v1`, with the stamp `X-Embedding-Space` on every
answer). The owner's decision on where such a service comes from: "You provide home-manager configuration modules.
The wiring will happen in ../paddock [...] You can deploy a permanent vllm that way." So this repository offers a
module, and a host's configuration (another repository) enables it. This unit builds that module. It deploys
nothing.

This repository already runs the same model server, but only from a NixOS module and only together with Chronicle:
`nix/nixos/chronicle-models.nix` (options `smind.services.chronicle.models.embedding.*`), with the launcher
`nix/pkg/chronicle/model-runtime.py`, the manifest middleware `nix/pkg/chronicle/embedding_manifest.py` and the
package `nix/pkg/chronicle/embedding-runtime.nix`. A host configured by standalone Home Manager, without root,
cannot use it.

## Trust and limits

- Trusted: the user whose Home Manager configuration this is, and that user's processes. Not trusted: other users
  of the host (the service listens on loopback and asks for a key, as the NixOS one does), and whatever reaches the
  port.
- Not in scope: a GPU, real weights or a running server in any check (the sandbox has none); Chronicle's NixOS
  module and its behaviour; the engine's own options; any host's configuration.

## The contract

A Home Manager module, exported as `homeManagerModules.embeddingServer`, in `nix/hm/embedding-server.nix`.

- **What it runs.** systemd user units that do what the NixOS module's embedding units do: fetch the model's
  weights once, checked against the hashes the configuration names, and serve them with the manifest middleware.
  The manifest the service publishes is generated from the options, as the NixOS module generates it, so that the
  identity a client reads is the configured one.
- **Options** under one option path of its own (propose it; the existing Home Manager modules of this repository
  show the naming), with the meaning of their NixOS counterparts and no others: enable; the runtime package; the
  weights (repository, revision, files with their hashes, an optional token file); the served model name; the
  loopback port; dtype, the maximum input length, the share of GPU memory, eager mode; which GPUs it may use; the
  key file; the identity members the manifest needs (dimensions, whether dimensions are sent, the two prefixes) and
  its details (name, native dimensions, the trained widths, pooling); the readiness timeout; where the NVIDIA
  driver's libraries are, if the runtime package needs to be told.
- **State** lives under the user's state and cache directories, not under `/var`; nothing needs root.
- **The key file** is a path outside the Nix store; an empty file means no authorisation, as in the NixOS module.
  An assertion refuses a store path.
- **Listening** on loopback only; an assertion refuses another address if the option allows one at all.
- **Sharing with the NixOS module.** What both modules must agree on (the manifest document, the arguments of the
  launcher, the meaning of an option) is one piece of code used by both, if that can be had without changing what
  the NixOS module evaluates to; show that it did not change (the existing checks `chronicle-models` and
  `chronicle-modules` pass, and the generated manifest and unit for one configuration are the same before and
  after). Where sharing would change the NixOS module, copy instead, say so in the report, and name the copies.
  Other sessions are working on Chronicle's model server now: keep your edits of its files as small as sharing
  needs.
- **A client's side is not here.** The module only runs the service. It exposes, for a consumer in the same
  configuration, the values a client needs (the operation URL, the manifest URL, the key file) as read-only
  options, so that a host's configuration can pass them on without repeating them.

## What the checks must show

A new flake check that evaluates the module (the existing `nix/tests/*-hm-eval.nix` show how), and fails unless:

1. With a sample configuration, the user units exist, the serving unit starts the runtime with the manifest
   middleware, the configured port on loopback, the configured GPUs and the key file as a credential, and waits for
   the weights unit.
2. The manifest document the service will publish holds the configured identity, and its id is the one the shared
   cases give for the same values (`shared/retrieval-core/src/test/resources/embedding-manifest-cases.json` and the
   Python test `nix/tests/test_embedding_manifest.py` show how the id is formed).
3. Each assertion fires: a key file in the store; whatever else you assert.
4. Disabled, the module adds no unit and no file.
5. The NixOS module's evaluation for its own test configuration is unchanged (see "Sharing").

No test of the test; no check that needs a network, a GPU or weights.

## Paths

- Yours: `nix/hm/embedding-server.nix`; a new test under `nix/tests/`; in `flake.nix` the module's export and the
  check's entry; `nix/lib/` for code shared by both modules; a short section in the README of the repository where
  the other Home Manager modules are described, if there is one.
- Yours only as far as sharing needs: `nix/nixos/chronicle-models.nix`.
- Not yours: `nix/pkg/chronicle/` (the launcher, the middleware, the runtime package), every other module, the Pi
  extensions and their options, the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#checks.x86_64-linux.<your new check>' --no-link
nix build '.#checks.x86_64-linux.chronicle-models' --no-link
nix build '.#checks.x86_64-linux.chronicle-modules' --no-link
```

All exit 0. Name every other flake check that evaluates a file you changed, run it, and report it.

## Report

At most 600 words: the option path and the options, the units, what is shared with the NixOS module and what is
copied, the commits, the result of each acceptance command and of the other checks you ran, an example of the few
lines a host's configuration needs to enable the service and to hand its address to a client, every place where
this brief left behaviour open (with the options and the one you took), and what could not be verified without a
GPU (so that the first live start knows what to look at).

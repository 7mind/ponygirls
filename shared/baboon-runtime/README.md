# First-party service transport

Upgrade each server and its clients together. Existing domain versions do **not** make a JSON build
compatible with a UEBA build. There is no wire fallback.

1. Pause writers, preserve spool and upload directories, and stop the old workers and clients. Follow each
   service's storage and backup instructions; this transport change does not convert the database.
2. Install matching server, dashboard, CLI, Pi extension, collector and worker builds where applicable. Include
   the Reins gateway and Manure's Python clients. Replace cached dashboard assets and reload open pages.
3. Run a read with the matching client. Check an authenticated operation as well as a health probe before
   resuming writes. A 406 or 415 is a negotiation failure, not a reason to retry a write with JSON.
4. Resume the same queues. Keep Chronicle request IDs and pending payloads, and Manure upload IDs and source
   files. Reconcile any uncertain write against its receipt before starting another. Never clear a spool to
   resolve a version mismatch. Roll back clients and server as a set, only if the service's storage policy permits it.

## Wire contract

- Request a structured HTTP reply with exactly `Accept: application/x-baboon-ueba`, including GETs and
  version checks. For structured request bodies send the same `Content-Type`. Each body is **one compact
  Baboon value**. Method, path, direction and status identify the type. The [account](../account-wire/models/accounts.baboon)
  and [Models](../models-wire/models/current.baboon) routes have their own contracts; even an account mutation
  taking an empty record sends its encoded `EmptyRequest`. A bodyless operation is different.
- Send one binary WebSocket message per application frame. Retain the service's handshake, heartbeat,
  scope, size and expiry checks. Text frames are not a second dialect. Rites worker and Reins gateway
  framing are documented with those services.
- Raw content, form navigation, provider callbacks, MCP JSON-RPC, vendor APIs and CLI output keep their
  formats. JSON codecs still serve stored representations, external protocols and in-memory projections,
  not as an alternative network API. A gateway outage can be an empty HTTP error rather than a typed reply.

## Generation and framing

Regenerate a domain with its `scripts/generate.sh` in the pinned backend shell; the shared Models generator is
`shared/models-wire/generate.sh`. Rebuild the account ESM with `shared/account-wire/scripts/bundle.sh` and
Manure's dashboard codecs with `manure/scripts/generate-web.sh` using the pinned TypeScript compiler. See each
service for required local tool dependencies. Do not edit the emitted code.

`prepare-ueba.py` binds the pinned generators' primitive reads to checks on compact headers, lengths, flags
and UTF-8. Call `ponygirls.wire.Ueba.encode/decode` or `encodeUeba/decodeUeba` in the generated TypeScript
runtime on a size-bounded frame, not a raw reader on an unrestricted stream. The wrappers require full
consumption. They do not replace endpoint-specific admission limits or semantic validation.

## One compiled Scala runtime

Pinned Baboon 0.0.202's eleven root Scala runtime sources are canonical here,
compiled only in `baboonRuntime` (Scala 2.13.18). Every generated domain project
uses a project dependency and excludes root `Baboon*.scala` from compilation.
`verifyBaboonRuntime` fails before domain compilation if emitted runtime files
have a different file set or bytes. This is not assembly duplicate selection.
The pinned generator also supports `--runtime without`; common runtime verification
can regenerate runtime-only output from the current Chronicle model.

Only current domain models/codecs are supported. This shared compiler runtime does
not add any historical domain codecs or wire compatibility requirement.

`contractCoassembly` compiles the root build's service and shared domains and packages their
classes and canonical runtime into `target/contracts-coassembly.jar`. It rejects
all duplicate class names, verifies each domain is present and that every runtime
class comes only from `baboonRuntime`. This is a contract bundle/proof, not an
executable service or a substitute for application/native acceptance. App assemblies
also execute `verifySingleBaboonRuntime` over their actual compiled classpaths.

# Unit U2: the model server reports its manifest, a run on a GPU (2026-12-05)

A record of one run, made for the campaign "embedding models" (`../20261205-0030-embedding-models.md`, sections 4.1,
4.2 and 5.2). It says what was started, what was asked and what the server answered. The inputs were three public
sentences written for the run; no private text was involved.

## 1. What was started

- Runtime: the packaged vLLM 0.32.0, the build `chronicle-embedding-runtime-0.32.0` of store hash
  `nrnibq4mdlaqd4bfaqyg231jx872ia3x` (`GET /version` answered `{"version":"0.32.0"}`).
- Model: `google/embeddinggemma-2` at `914f7f89142e33e77833254d9c9b90c3cef7303b`, 13 files. The launcher's `provision`
  copied them from the local Hugging Face cache into a directory of its own and verified each against the pinned list;
  the identity of the list is `a5a720932e92ad90b8a6501282ef9706e8da3fbebe4cc82e3fa918694d30b3d4`.
- Source: commit `5616b9b41` of `agent/em-model-server`, `nix/pkg/chronicle` clean.
- Each start: `python3 nix/pkg/chronicle/model-runtime.py serve <configuration>`, GPU 5 (`CUDA_VISIBLE_DEVICES=5`; no
  memory in use before each start and after each stop), `127.0.0.1:47392`, an API key made for the start in a file of
  mode 0600. vLLM configuration: served name `google/embeddinggemma-2`, `runner: pooling`, `dtype: bfloat16`,
  `max-model-len: 8192`, `gpu-memory-utilization: 0.1`, `enforce-eager: true`,
  `hf-overrides: {vision_config: null, audio_config: null}`. The run passed these two overrides through the vLLM
  file; the launcher now refuses `hf-overrides` there and takes the two as `hfOverrides` of its own configuration,
  from which vLLM 0.32.0's argument parser ends with the same options for each of the four manifests (run by hand,
  section 7; the launcher's test pins the argument lists it gives a stub, not what vLLM's parser makes of them).
  What sections 3 and 6 say of the launcher's reading of the file is its state at the commit of the run.
- Six starts. The five that were to come up passed the launcher's readiness check after 127 to 178 seconds:

| Start | Manifest | What the launcher added to `vllm serve <dir> --config <file>` |
|---|---|---|
| `today-768` | 768 dimensions, not sent | `--middleware embedding_manifest.Serving` |
| `sent-768` | 768, sent | the middleware; `--hf-overrides` with `matryoshka_dimensions: [768]`, `embedding_size: 768` beside the configuration's own two members |
| `sent-256` | 256, sent | the middleware; `--hf-overrides` with `matryoshka_dimensions: [256]`, `embedding_size: 768`; `--pooler-config {"dimensions": 256}` |
| `unsent-128` | 128, not sent | the middleware; `--hf-overrides` with `matryoshka_dimensions: [128]`, `embedding_size: 768`; `--pooler-config {"dimensions": 128}` |
| `no-manifest` | none (`"manifest": null`) | nothing |
| `invalid-manifest-direct` | vLLM started by hand with the middleware and a manifest whose `weights` are no SHA-256 | – |

  Every manifest: model `google/embeddinggemma-2`, revision
  `914f7f89142e33e77833254d9c9b90c3cef7303b:vllm-0.32.0:bf16:text-only:8192:mean:768`, prefixes
  `task: search result | query: ` and `title: none | text: `, `cosine`; details: `EmbeddingGemma 2`, the weights
  identity above, `vllm 0.32.0`, `bfloat16`, `mean`, 8192 input tokens, native 768, Matryoshka 768, 512, 256, 128.

## 2. What the server answered

71 checks, none failed. Each of the four starts with a manifest:

- **The manifest.** `GET /v1/embeddings/manifest` with the key: `200`, `Content-Type: application/json`, 564 or 565
  bytes, the JSON value of the file. Its id, computed by the run's script from the document and not by the module:
  `today-768` `dd7f554c00b0b4e81b7bd053acd393da715d046892b5e130c4b224b9439f26be` and `sent-256`
  `7ccc20583e82f9a694fd6b5851f125877ef9659938a7e6f65fb574f019680012`, the ids the shared cases give for these two
  spaces; `sent-768` `87dc8c7f…b0385`; `unsent-128` `ee135323…272cc`.
- **Without the key**, and with another key: `401` with the body `{"error":"Unauthorized"}`, byte for byte the answer
  of `POST /v1/embeddings` without the key on the same server. `POST` of the manifest path: `405` with `Allow: GET`
  with the key, `401` without it.
- **An embedding answer.** `POST /v1/embeddings` with the three inputs: `200`, `X-Embedding-Space` equal to the
  manifest's id, three vectors of the manifest's dimensions, each of norm 1.000000. No stamp on `GET /v1/models`
  (`200`), `GET /v1/embeddings` (`405`), a refused embedding request (`400`) or one without the key (`401`).
- **Fewer dimensions, both ways.** On `sent-256` and on `unsent-128` the request without `dimensions` and the request
  that names the manifest's dimensions gave the same vectors (largest difference 0.0). Against the first 256 (128)
  components of the vector of `today-768`, normalised in double precision, the largest difference of a component was
  1.7e-8 at 256 and 2.8e-8 at 128; the same measure of the 768 vectors of `sent-768` against those of `today-768`
  gave 6.9e-9, which is what normalising the printed single-precision components again costs. A request for any
  other width was refused: `400`, "only supports Matryoshka dimensions [256], got 128." On `today-768` every
  `dimensions` request was refused as before ("does not support Matryoshka embeddings").
- The same request twice gave identical vectors on every start, and `no-manifest` gave the vectors of `today-768`
  exactly.

`no-manifest`: `POST /v1/embeddings` `200` without the header, vectors of 768; the manifest path `404` with the key
(vLLM's own answer) and `401` without it; `dimensions: 256` refused.

`invalid-manifest-direct`: vLLM loaded the model, then ended with exit status 1 after 110 seconds without ever
listening; its log holds the one line `Embedding manifest refused: the manifest's weights are not a SHA-256` and no
traceback. Through the launcher the same manifest is refused before vLLM is started.

## 3. What was found in vLLM

Read in the packaged 0.32.0 runtime and confirmed by running it:

- **Order.** `init_entrypoints_middleware` (`entrypoints/serve/middleware/register.py`) adds the `--middleware`
  classes last, and Starlette 1.8.0 puts each added middleware outside the earlier ones
  (`applications.py`: `user_middleware.insert(0, …)`). A `--middleware` class is therefore outside vLLM's
  `AuthenticationMiddleware`: a request it answers itself never meets vLLM's check, whatever its path. Run on a bare
  application with vLLM's own registration function, a probe class came out first of `Outer`,
  `XRequestIdMiddleware`, `AuthenticationMiddleware`, `CORSMiddleware`, and saw the request under `/v1` that vLLM
  then refused with `401`. So the middleware checks the key itself, by vLLM's rule (`Authorization: Bearer`, the
  scheme in any case, a comparison in constant time) and with vLLM's key (`VLLM_API_KEY`); the launcher refuses a
  vLLM configuration that sets `api-key`, the one other source of a key.
- **Start.** The class is instantiated when uvicorn sends the first event, and uvicorn 0.54.0 with its default
  `lifespan="auto"` takes a failure there for "protocol unsupported" and goes on listening: run with the runtime's
  uvicorn and FastAPI and a middleware whose constructor raises, without vLLM, the server logged "Application
  startup complete", listened and answered `500`. The manifest is therefore read when vLLM takes the class from the
  module (`getattr(module, "Serving")` in `register.py`), which is inside `build_app` and before uvicorn exists.
  vLLM builds its application after the engine has loaded the model, so a server started by hand learns of a bad
  manifest after about two minutes; the launcher refuses first.
- **`embedding_size`.** vLLM checks a requested width against `ModelConfig.embedding_size`, which without a Dense
  module falls back to the hidden size. EmbeddingGemma 2 has `hidden_size: 512` and `embedding_dim: 768`, so vLLM
  refused `dimensions: 768` ("only supports dimensions in range [1, 512]") even with 768 declared. The override
  `embedding_size: 768` corrects it; in 0.32.0 the member is read by that check and by two other models' code only.
- **Cutting.** The pooler's `dimensions` (`--pooler-config`) are given to every request that names none
  (`pooling_params.py`, `_merge_default_parameters`); the head cuts, then normalises
  (`model_executor/layers/pooler/seqwise/heads.py`).
- **A command-line option replaces the configuration file's value whole** (`utils/argparse_utils.py`): `--hf-overrides`
  on the command line would drop the file's `vision_config: null`. The launcher therefore reads the file and passes
  its members again with the derived ones, which is why the file must be JSON when a manifest is served.
- **Not the unit's, observed:** a request with `use_activation: false` was answered `200` with vectors of norm 480
  to 985, and stamped: the stamp says what the server is, not what a request asked for. `POST /pooling` and
  `POST /invocations` without the key answered `200` with vectors and no stamp: vLLM asks for the key under `/v1`,
  `/v2`, `/inference` and `/cohere` only.

## 4. vLLM 0.33.0, the version this repository pins: read, not run

The wheel of the pinned list (`vllm-0.33.0-cp38-abi3-manylinux_2_28_x86_64.whl`, SHA-256 `4b6bdec4…883aa` as
listed) was fetched and compared with the packaged 0.32.0. Identical: `entrypoints/serve/middleware/register.py` and
`authenticate.py`, `entrypoints/launchers/app.py`, `model_executor/layers/pooler/seqwise/heads.py`, and within their
files `build_and_serve`, `serve_http`, `parse_args` and the loading of a configuration file, `is_matryoshka`,
`matryoshka_dimensions`, `embedding_size`, `get_hidden_size`, the merging and checking of `dimensions` in
`pooling_params.py`, `EmbeddingGemma2ModelConfig`, and every line that names `hf_overrides` in
`transformers_utils/config.py`. Changed without touching this: the options moved to `entrypoints/common/cli_args.py`
with `api_key` and `middleware` as they were, `VLLM_API_KEY` is read as before, and the EmbeddingGemma 2 model gained
`@support_torch_compile`. The pinned list has the same Starlette 1.8.0, uvicorn 0.54.0 and FastAPI 0.136.3 as the
packaged 0.32.0. Nothing of 0.33.0 was executed.

## 5. Not verified

- The container backend of the NixOS module (its default image is vLLM 0.29.0): not started; whether that version
  has the three options with these meanings was not read.
- Widths other than 768, 256 and 128; batches of mixed length; inputs near the token limit.
- Whether the declared `embedding_size` is needed or harmless for a model other than EmbeddingGemma 2.

## 6. Choices the brief and the design left open

Each was made as said here and is the coordinator's to strike.

1. **Who guards the manifest.** The middleware itself (section 3, "Order"). The other way, passing the request on
   and replacing vLLM's `404`, would take vLLM's own answer but rest on the list of guarded prefixes and on a `404`
   meaning "let through". The path is `/v1/embeddings/manifest`, beside the operation. The middleware knows the key
   of `VLLM_API_KEY` only. Through the launcher that is vLLM's only key; a vLLM started by hand with `--api-key` and
   without the variable would guard the operation and leave the manifest open. Covering that too means reading
   vLLM's parsed options from the application's state, which was not done.
2. **When a bad manifest stops the start.** When vLLM takes the class (section 3, "Start"), by `SystemExit` with one
   line, after the model is loaded. Earlier is the launcher's refusal only.
3. **One width, not the model's list.** The launcher declares to vLLM the manifest's dimensions alone, so a server
   never gives a stamped vector of another width. A server that should give several widths (a benchmark) is not one
   that reports a manifest; the other choice, declaring `details.matryoshka` whole, would let a request get 128
   under the stamp of a 256 manifest.
4. **The native size told to vLLM** (`embedding_size`), whenever a width is declared, because vLLM's own value is
   wrong for this model (section 3). Told only when needed, a manifest of 256 would work without it.
5. **The vLLM configuration must be JSON when a manifest is served**, because the launcher has no YAML reader and
   must pass the file's `hf-overrides` again. Both present producers write JSON. Otherwise: a YAML dependency, or
   the settings as members of the launcher's own configuration.
6. **"The served model name"** is read from the vLLM configuration (`served-model-name`, a text or a list), not from
   the launcher's key `model`, which `ready` compares with the running server.
7. **A stricter reader than the services'.** `768.0` for a dimension, a member named twice and a text with an
   unpaired surrogate are refused here; the Scala reader takes the first for 768. A server never publishes what a
   reader refuses, so the difference is one way. (The format has since been made to refuse the first and the third
   for every reader.)
8. **What a stamp does not say** (section 3, last item): a request's own `use_activation: false`. Closing it means
   the middleware reads every request body, or the services' client checks the norm; neither was done.
9. **New required options** of the NixOS embedding role (`manifest.name`, `.nativeDimensions`, `.matryoshka`,
   `.pooling`), without defaults: a configuration that enables the role must add them. `details.runtime` is the
   image reference or the package's store path, the value the revision is derived from.
10. **`ready` does not ask for the manifest**; a server whose middleware failed to load never listens (section 2).
    (Since then `ready` asks for it and for a probe embedding: section 7.)

## 7. After the run: the vLLM file, vLLM's parser, and `ready`

With a manifest the launcher refuses a vLLM file that could set `hf-overrides`, `pooler-config`, `api-key` or
`middleware`, or drop what the launcher adds. That rule is tested against a stub in place of vLLM. Against vLLM
0.32.0's real argument parser it was run by hand, with the runtime's interpreter and no model, and this is part of no
check (no check has vLLM): the four names and their `_` spellings; the abbreviations `api-ke`, `api_k`, `api`,
`hf-o`, `pooler_c`, `pool`, `middle`, `m`; the dotted keys `hf-overrides.matryoshka_dimensions` (also with `_`, as
`hf-over.…` and with `+`) and `pooler-config.dimensions`; keys with `=` (`api-key=k`, `host=…`,
`enforce-eager=--api-key=k`); values that are options (`--api-key`, `--api-key=k`, `--pooler_config.dimensions=128`,
`--middleware=…`, `--mi=…`, `-api-key=k`, a list item `--hf-overrides.matryoshka_dimensions=[128]`); a dotted key
with the value `true`; `-0.5`, `-.5` and `-` as a value; the whole numbers `-1` and `-7`; and the file of allowed
keys and values of the launcher's test. Each was refused by the launcher, or parsed by vLLM with the four options as
the launcher set them, or refused by vLLM's parser. Two of them had passed the launcher and lost it `--middleware`
before they were refused: a dotted key with `true`, and a last value `-0.5`, which the parser reads as a member of
an option and gives the next argument. A list of spellings cannot be shown complete, so the launcher's `ready` does
not rest on it: with a manifest it requires of the started server the validated manifest's bytes at the manifest
path and, for one probe text, the manifest's id as the one stamp and one vector of the manifest's dimensions, finite
and of norm 1 within 0.001. That holds whatever the parser made of the file.

A second run on a GPU showed it (commit `46e4bbc8b`, the same runtime, model and weights, GPU 7, four starts, the
launcher's `ready` after each, 24 checks, none failed):

| Start | How | `ready` | Asked directly |
|---|---|---|---|
| `today-768` | through the launcher, the manifest of section 1, `hfOverrides` for the two overrides | exit 0 after 118 s | manifest `200`, the file's bytes; stamp `dd7f554c…f26be`, 768 |
| `sent-256` | through the launcher; the probe names `dimensions: 256` | exit 0 after 106 s | manifest `200`, the file's bytes; stamp `7ccc2058…80012`, 256 |
| `dropped-middleware` | vLLM by hand with the arguments the launcher gave before it refused the file: `--middleware` after a file whose last value is `-0.5` | exit 1 after 110 s: "the server does not serve the embedding manifest (its manifest path does not answer 200)" | vLLM's logged arguments name no middleware; manifest `404`; embedding `200`, no stamp, 768; health and name pass |
| `misstated-native-256` | through the launcher, a manifest that calls 256 the native width | exit 1 after 122 s: "the probe embedding's answer is not one vector of the manifest's dimensions" | manifest `200`; embedding `200` with the manifest's stamp and 768 components |

## 8. Evidence

The raw evidence of both runs is kept on the host that ran them and is not part of the repository: the records of
the 71 checks and 16 observations and of the 24 checks, one server log, manifest and configuration per start, the
scripts that started the servers and made the requests (the repository ignores `debug/`), the probes of sections 3
and 7 that need no GPU, and the unpacked vLLM 0.33.0 wheel of section 4. The figures above are taken from it. An
earlier run of the first script, in which 1 of 70 checks failed, is the one in which `dimensions: 768` was refused,
before the launcher declared `embedding_size`.

## 9. Since then: vLLM 0.34.0

The embedding runtime now pins vLLM 0.34.0, and the demonstration was repeated on it:
`u2-model-server-vllm-0.34.0.md`. Two statements of this record are true of 0.32.0 and false of 0.34.0. Section 1's
table says that for `today-768` the launcher adds the middleware alone: it now also adds `--hf-overrides` with
`matryoshka_dimensions: [768]` and `embedding_size: 768`, for every manifest. And section 6, item 3 rested on vLLM
refusing every `dimensions` request of a server to which no width is declared (section 2: "On `today-768` every
`dimensions` request was refused as before"): 0.34.0 declares four widths for EmbeddingGemma 2 by itself, and such a
server gave 256 and 128 components under the 768 manifest's stamp. The statement of item 3 holds again on both
runtimes with the declaration, and `ready` now asks the started server for another width and, for a manifest that
sends its dimensions, once without them (section 7 names two requests; there are three or four). With the
declaration `dimensions: 768` is answered on `today-768`, where section 2 has it refused. Item 4's ground, that
vLLM's own `embedding_size` is wrong for this model, is true of 0.32.0 only.

# Unit U2 on vLLM 0.34.0: the re-run, the correction, and the vectors of two runtimes (2026-12-05)

A record made for the campaign "embedding models" (`../20261205-0030-embedding-models.md`). It follows
`u2-model-server-gpu-run.md` ("the 0.32.0 record"), which showed the model server's manifest on the packaged vLLM
0.32.0. The embedding runtime of this repository has since been moved to vLLM 0.34.0
(`nix/pkg/chronicle/embedding-runtime.nix`). This record says what the same demonstration gave on 0.34.0, what was
changed in the launcher for it, what the corrected launcher gave on both runtimes, and how far the vectors of the two
runtimes differ. The inputs were public: the 0.32.0 record's three sentences and paragraphs of this repository's own
Markdown documents. No text is copied here.

**In short.** vLLM 0.34.0 declares four Matryoshka widths for EmbeddingGemma 2 by itself when the configuration
declares none. A server that the launcher started with a manifest of the native dimensions that are not sent, the
shape of the manifest that states production's values, therefore answered `dimensions: 256` with 256 components
under the 768 manifest's stamp, and `ready` passed. The launcher now declares the manifest's one width for every
manifest and `ready` asks the started server for another width. With that, both runtimes refuse every other width.
The vectors of the two runtimes are not the same: they differ about ten thousand times more than two starts of one
runtime do, and the ten nearest documents of a query are another set for 31 of 303 queries.

## 1. The re-run on vLLM 0.34.0, before the correction

### 1.1 What was started

- Runtime: the packaged vLLM 0.34.0, `chronicle-embedding-runtime-0.34.0` of store hash
  `81z4gsid9px6gz7vp13dg7rqsnlq9b12`, evaluated from this repository's sources with the flake's own nixpkgs
  (`callPackage` of `embedding-runtime.nix`, the package allowed as the one unfree one). It was in the store.
  `GET /version` answered `{"version":"0.34.0"}`. A deployment that calls the same file with another nixpkgs gets
  another output of the same wheels; none such was run.
- Model, weights, vLLM configuration, address and key handling: those of the 0.32.0 record. The provisioned and
  verified copy of the weights was read in place.
- Source: local `main` at `977007474`; the launcher and the middleware of the 0.32.0 record's second run
  (unchanged since `46e4bbc8b`).
- The scripts of the two recorded runs, with these differences beyond paths. The manifests state `vllm 0.34.0` and
  the revision `…:vllm-0.34.0:bf16:text-only:8192:mean:768`, so their ids are others than the recorded ones; one
  start, `today-768` of the first run, kept the recorded manifest byte for byte (646 bytes, id `dd7f554c…f26be`),
  which misstates the runtime on purpose and shows that a server serves and stamps the manifest it is given. The two
  text-only overrides were `hfOverrides` of the launcher's configuration (the launcher refuses them in the vLLM
  file). The start by hand with an invalid manifest was told the file's digest. The checks that expect a refusal
  also recorded the stamp and the widths of what came. The servers' temporary directory had a shorter path: under
  the longer one of this run's directory vLLM's socket path passed 107 characters and a first attempt ended at
  once (`zmq.error.ZMQError`, the same code in both versions).

### 1.2 What the server answered

**First run: 71 checks, 67 passed, 4 failed.** Six starts on GPU 5, ready after 111 to 147 seconds. The manifest
(`200`, `application/json`, the file's bytes), its refusal without the key and with another key (`401`, the bytes
of vLLM's own refusal), `405` for `POST`, the stamp on every `200` of `POST /v1/embeddings` and on no other answer,
the cut widths of `sent-256` and `unsent-128` and their refusal of every other width, the start that ends on an
invalid manifest (exit 1 after 123 seconds, never listening, the one line, no traceback) and the server without a
manifest: as in the 0.32.0 record. The four that failed:

| Start | Request | On 0.32.0 | On 0.34.0 |
|---|---|---|---|
| `today-768` | `dimensions: 768` | `400`, "does not support Matryoshka embeddings; dimensions must be unset" | `200`, 3 vectors of 768, norm 1.0, stamp `dd7f554c…f26be` |
| `today-768` | `dimensions: 256` | `400`, the same text | `200`, 3 vectors of **256**, norm 1.0, stamp `dd7f554c…f26be`, the id of the 768 manifest |
| `today-768` | `dimensions: 128` | `400`, the same text | `200`, 3 vectors of **128**, norm 1.0, the same stamp |
| `no-manifest` | `dimensions: 256` | `400`, the same text | `200`, 3 vectors of 256, no stamp |

**Second run: 24 checks, 24 passed.** Four starts on GPU 7. `ready` exited 0 on `today-768` (104 seconds) and
`sent-256` (106), and 1 with the recorded lines on `dropped-middleware` and `misstated-native-256`. vLLM's logged
arguments of `dropped-middleware` are the recorded ones to the letter
(`'ignore_patterns': ['embedding_manifest.Serving', '-0', '{"5": "--middleware"}']`). `ready` passed on
`today-768`, the start whose server gives other widths under its stamp: its probe named no `dimensions`.

Other differences from the 0.32.0 record, none of them a changed outcome:

- The same request asked twice gave vectors that differ in the tenth decimal (largest difference of a component
  4.0e-10 on three starts, 0.0 on one; recorded 0.0 on all).
- Vectors asked for without activation had norms that differ from the recorded ones by up to 7.6e-4 of their value.
  Section 4 measures the difference of the vectors themselves.
- What the 0.32.0 record observed beside the unit was observed again: a request with `use_activation: false` is
  answered `200` and stamped, with vectors of norm 481 to 986; `POST /pooling` and `POST /invocations` without the
  key answer `200`, unstamped.
- The manifest is answered in 645 or 646 bytes where section 2 of the 0.32.0 record says 564 or 565: since
  `f92ae3582` the middleware answers the file's bytes. That is not the runtime's.

### 1.3 What was read in vLLM 0.34.0

Compared with the packaged 0.32.0, by file and by definition:

- **Identical**: `entrypoints/serve/middleware/register.py` and `authenticate.py`, `entrypoints/launchers/app.py`,
  `model_executor/layers/pooler/seqwise/heads.py`; `build_and_serve`; the parser's `parse_args`,
  `_pull_args_from_config` and `load_config_file`; `is_matryoshka`, `matryoshka_dimensions`, `get_hidden_size`; the
  merging, defaulting and checking of `dimensions` in `pooling_params.py`; the 17 lines of
  `transformers_utils/config.py` that name `hf_overrides`. Starlette 1.8.0, uvicorn 0.54.0 and FastAPI 0.136.3 are
  the same packages, file for file.
- **Changed, and the unit rested on it**: `EmbeddingGemma2ModelConfig` (`model_executor/models/config.py`) gained
  `verify_and_update_model_config`, which sets `matryoshka_dimensions = [128, 256, 512, 768]` when the model's
  configuration has neither that member nor `is_matryoshka` ("Only fill in the default; keep explicit settings such
  as overrides"). And `ModelConfig.embedding_size` now reads the configuration's `embedding_dim` before it falls back
  to the hidden size, so for this model vLLM's own value is 768 and no longer 512; the launcher's `embedding_size`
  is read first, as before.
- **Changed without touching the unit** (read): `serve_http` registers its signal handlers inside its `try`; the
  options live in `entrypoints/common/cli_args.py`, `api_key` and `middleware` as they were; 66 option strings are
  new (52 of them `--enable-…` or `--disable-…` forms) and none was removed; no option of 0.34.0 is the beginning of
  the name of one of the four the launcher owns, and none begins with one.

The three probes of the 0.32.0 record that need no GPU, run with the 0.34.0 runtime's interpreter, gave what they
gave with 0.32.0: uvicorn goes on listening when a middleware's constructor raises; a `--middleware` class is outside
vLLM's authentication; and of the 116 cases of the owned-options probe 86 are refused by the launcher, 24 parse with
the four options as the launcher set them, 6 are refused by vLLM's parser, and none leaves one of the four other
than the launcher set it. The probe's output is the same line for line with both interpreters.

## 2. The correction

The 0.32.0 record's section 6, item 3 says that a server which reports a manifest never gives a stamped vector of
another width. For a manifest of the native dimensions that are not sent, the launcher achieved that by declaring
nothing, on the premise that vLLM then refuses every `dimensions` request. 0.34.0 made the premise false. The
services' own client was not misled: it sends `dimensions` only when the manifest says so and refuses a vector of
another width. What broke is the statement.

Two changes of `nix/pkg/chronicle/model-runtime.py` (commit `17c2311c1`):

1. **`dimension_settings` declares the manifest's one width for every manifest**: `matryoshka_dimensions:
   [dimensions]` and `embedding_size` (the native dimensions) in `--hf-overrides`, which now follows `--middleware`
   at every start with a manifest. The pooler's `dimensions` are as before, for fewer than the native ones. The
   launcher no longer rests on what a version of vLLM does when nothing is declared.
2. **`ready` asks the started server for another width.** After its probe it asks for the probe text once more with
   `dimensions` set to the first Matryoshka width of the manifest's details that is not its dimensions (without one:
   half the dimensions, at least 1). It fails only when the answer is `200` and holds a vector of another number of
   components than the manifest's dimensions, with a line that names the width asked, the components that came and
   the manifest's dimensions. Any other status, a `200` of the manifest's width, a `200` without a vector and no
   answer within the request's bound pass: none of them is a vector of another width.

The launcher's test (`nix/tests/chronicle-model-runtime.py`) was changed first and failed on the unchanged launcher
with 15 failures and 1 error, each for the missing declaration or the missing request; with the change its 33 cases
pass, also in `checks.x86_64-linux.chronicle-models`.

**How `ready` is bounded.** Health and the served name are asked until they answer or `readyTimeout` passes
(`readinessTimeoutSeconds`, 600 by default; a request of that loop waits at most 5 seconds). The requests after
them, for a server with a manifest, are outside that deadline: the manifest, the probe and now the request for
another width each wait at most 60 seconds for the server. The unit's start is limited to `readinessTimeoutSeconds`
and 30 seconds. So `ready` could already outlast the unit's limit, and the service manager then fails the start: a
server that becomes healthy at the end of the 600 seconds and then lets every request wait its full 60 seconds
reached about 730 seconds before and reaches about 790 now, against 630. On the servers of this run the whole of
`ready` against a server that was up, five requests and the interpreter's start, took 0.17 to 0.31 seconds. No
timeout was changed.

## 3. The corrected launcher on a GPU

Source `17c2311c1`, `nix/pkg/chronicle` clean; six starts, each on a GPU of 1 to 7 that showed no memory in use;
`127.0.0.1:47392`; the vLLM configuration of the 0.32.0 record without `hf-overrides`, which are `hfOverrides` of
the launcher's configuration. The manifests are `today-768` of the 0.32.0 record's shape, stating the runtime that
serves them (`vllm 0.34.0`: id `fc75db67…7798e`; `vllm 0.32.0`: the recorded `dd7f554c…f26be`), and `sent-256`.
`GET /version` named the runtime on every start. 59 checks, 58 passed.

| Runtime | Start | `ready` | No `dimensions` | `768` | `512` | `256` | `128` |
|---|---|---|---|---|---|---|---|
| 0.34.0 | `today-768`, through the launcher | exit 0 after 188 s | `200`, the stamp, 768 | `200`, the stamp, 768 | `400`, no stamp | `400`, no stamp | `400`, no stamp |
| 0.34.0 | `sent-256`, through the launcher | exit 0 after 158 s | `200`, the stamp, 256 | not asked | not asked | not asked | not asked |
| 0.34.0 | `today-768`, vLLM by hand with the arguments the launcher gave before (the middleware and the two text-only overrides) | **exit 1** after 128 s: "the server answered a request for 512 dimensions with a vector of 512 components, under a manifest of 768 dimensions" | `200`, the stamp, 768 | `200`, the stamp, 768 | `200`, the stamp, **512** | `200`, the stamp, **256** | `200`, the stamp, **128** |
| 0.32.0 | `today-768`, through the launcher | exit 0 after 176 s | `200`, the stamp, 768 | `200`, the stamp, 768 | `400`, no stamp | `400`, no stamp | `400`, no stamp |

Every refusal reads "Model 'google/embeddinggemma-2' only supports Matryoshka dimensions [768], got 512." (or 256,
128). vLLM's logged arguments of the starts through the launcher hold
`'hf_overrides': {'audio_config': None, 'embedding_size': 768, 'matryoshka_dimensions': [768], 'vision_config': None}`
(`[256]` for `sent-256`). `sent-256` is as in the second run of section 1.2: the manifest's bytes, its stamp, 256
components. Two more starts through the launcher, one on each runtime, served the measurement of section 4; `ready`
exited 0 on both.

`dimensions: 768` under the corrected launcher is answered: a right width under a right stamp, on both runtimes
(0.32.0 without a declaration refused it).

The one check that failed: after the stop of the third start `nvidia-smi` showed 74153 MiB in use on its GPU. The
server had ended on the signal and none of its processes was left; it was started with a tenth of the GPU's memory.
The next start found that GPU taken and went to another, and minutes later the GPU showed 0. That another process of
the host used the GPU then is inferred, not observed.

The owned-options probe of the 0.32.0 record's section 7, run again with the corrected launcher and both
interpreters, classifies its 116 cases as before (86, 24, 6, none a second source). Its comparison with the
arguments of the recorded run now differs for the manifest of 768 dimensions that are not sent, by the declaration.

## 4. Are the vectors of vLLM 0.32.0 and 0.34.0 the same?

The revision text of the embedding identity names the runtime's version, so by that text an upgrade of the runtime
is another embedding space. Whether the vectors differ in fact was measured.

**How.** The same weights and vLLM configuration on both runtimes, each started twice through the corrected
launcher with the manifest `today-768` (the two starts of 0.32.0 ran on two GPUs of the same model). 303 texts: the
0.32.0 record's three sentences and 300 paragraphs of this repository's Markdown documents at `ec328fbf3`, chosen by
this rule: every tracked `*.md` outside `docs/drafts/`; the text split at blank lines, each part stripped; a part is
a candidate if it has 12 to 8000 characters and a letter, the same text once; five classes by length (12 to 79, 80
to 299, 300 to 999, 1000 to 2999, 3000 to 8000 characters); in each class the candidates ordered by the SHA-256 of
their text and the first 60 taken. The shortest text has 14 characters, the longest 7942. Each text was embedded
once with the query prefix and once with the document prefix, as a service sends them (`model`, `input`,
`encoding_format: float`, no `dimensions`), eight texts to a request, in a fixed order: 606 vectors of 768
components a start, each of norm 1.000000. Cosines were computed in double precision. For the ranking, the 303
document vectors of a start were ordered for each of its 303 query vectors.

| Compared | Largest difference of a component | Smallest cosine of one text's two vectors | Ten nearest: the same set | Ten nearest: the same order |
|---|---|---|---|---|
| 0.32.0, two starts | 1.6e-7 | 1 − 1.8e-14 | 303 of 303 queries | 303 of 303 |
| 0.34.0, two starts | 1.5e-7 | 1 − 1.4e-14 | 303 of 303 | 303 of 303 |
| 0.32.0, with the declaration against without it | 1.6e-7 | 1 − 2.0e-14 | 303 of 303 | 303 of 303 |
| 0.32.0 against 0.34.0 | **2.0e-3** | **0.999913** (1 − 8.7e-5) | **272 of 303** | **192 of 303** |

The last row is the same for each of the four pairs of a start of 0.32.0 and a start of 0.34.0. Beside it:

- Between the runtimes no vector of the 606 is identical; between two starts of one runtime 171 or 172 are.
- Where the set of the ten nearest differs between the runtimes it differs in one document (9 of 10 shared, for 31
  queries); the nearest document is the same for all 303. The cosine of a query and a document differs by at most
  2.7e-3 between the runtimes, and the smallest gap between a query's tenth and eleventh cosine is 9.6e-7.
- What an upgrade without embedding again would give, query vectors of 0.34.0 ranked against document vectors of
  0.32.0, compared with 0.32.0's own ranking: the same set for 280 of 303 queries, the same order for 229, the
  nearest document the same for all.
- On 0.34.0 the vectors of the server with the declaration and of the server without it (the start by hand of
  section 3) differ as two starts do: 1.0e-7 and 1.3e-7, the ten nearest the same for all 303 queries. The
  declaration does not change a vector that is asked for without `dimensions`.
- The same on 0.32.0, the runtime that by the campaign's account computed the vectors stored today, without a
  declaration (the table's third row):
  one more start, vLLM 0.32.0 by hand with the arguments the launcher gave before (12 checks, none failed; `ready`
  exit 0, every `dimensions` request refused as in the 0.32.0 record), gave vectors that differ from those of the
  two corrected starts by 1.6e-7 and 1.0e-7 at most, 172 and 171 of the 606 identical, so the corrected launcher in
  front of 0.32.0 changes no vector by more than a second start does; in 0.32.0 `embedding_size` and the Matryoshka
  members are read only for a request that names `dimensions` (`pooling_params.py`, `_set_default_parameters`),
  and the pooler's head cuts only then.

**What it says.** The two runtimes do not compute the same vectors. The difference is small for one text (cosine at
least 0.9999) and about ten thousand times what two starts of one runtime differ by, and it is enough to change
the ten nearest documents for a tenth of the queries of this small collection. The revision text is right to call the
upgrade another space; whether vectors of 0.32.0 may stay in an index that 0.34.0 queries is a choice between that
measured change of rankings and embedding everything again, and it is not made here. The measurement is of one
model, one data type (`bfloat16`), 303 texts in English prose and code of one repository, and rankings within those
303; it says nothing of a larger collection, where the tenth and eleventh are closer together.

## 5. Not verified

- The runtime as a deployment's own nixpkgs builds it; the container backend of the NixOS module.
- `ready`'s new request against a server that lets it wait: the bound is the probe's, read and not run to its end.
- The new request with a model that has no Matryoshka width (half the dimensions): by the test's stub only.
- A start without the `embedding_size` override on 0.34.0, where vLLM's own value is now 768 by reading.
- The 66 options new in 0.34.0, one by one, as second sources of the four owned options.
- Widths other than 768, 512, 256 and 128; batches of mixed length beyond the measurement's; inputs near the token
  limit; vectors of other data types or other models across the two runtimes.
- No suite was run but the launcher's test and `checks.x86_64-linux.chronicle-models`.

## 6. Evidence

The raw evidence is kept on the host that ran the starts and is not part of the repository: the outputs and the
per-start server logs, manifests and configurations of the re-run (71 and 24 checks) and of the corrected launcher's
run (59 checks); the line-by-line comparison with the 0.32.0 record's outputs; the sources' comparison and the option
lists; the output of the launcher's test on the unchanged launcher; the scripts; the list of the 303 texts with its
SHA-256 (`07a597e1…59eb`), the 606 vectors of each of the six starts, and the comparisons' output. The figures
above are taken from it.

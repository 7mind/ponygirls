#!/usr/bin/env python3
"""The comparison of two embedding runtimes on 303 public texts: an on-demand check for whoever changes the pin of
the embedding runtime (nix/pkg/chronicle/embedding-runtime.nix, embedding-wheels.json). Run it on a GPU before the
changed runtime serves an index that the runtime before the change built.

    python3 chronicle/scripts/compare-embedding-runtimes.py run --reference <store path | flake reference> \\
        --weights-root DIR --weights-spec FILE --driver-lib DIR --gpu N --port N --work DIR --temporary DIR
    python3 chronicle/scripts/compare-embedding-runtimes.py compare --work DIR

`run` starts the reference runtime (the pin before the change: the store path of a built
chronicle-embedding-runtime, or a flake reference of this repository before the change, for example
`git+file://$PWD?rev=<commit>`, whose embedding-runtime.nix is built with that flake's nixpkgs) and the candidate
(the pin of this tree, built the same way from the tree as it is) through the launcher
(nix/pkg/chronicle/model-runtime.py), each twice, one start at a time on the GPU named, with the same weights, vLLM
configuration and manifest. It embeds the texts of TEXTS_COMMIT by the rule of `public_texts`, each once with the
query prefix and once with the document prefix, as a service sends them (`model`, `input`, `encoding_format: float`,
no `dimensions`), eight to a request, and writes the vectors into --work. `compare`, which `run` ends with, reads
those vectors and prints, as the record docs/drafts/20261205-0030-embedding-models/u2-model-server-vllm-0.34.0.md
(section 4) does: between the two starts of each runtime and between the runtimes (each of the four pairs of a start
of one and a start of the other) the largest difference of a component, the smallest cosine of one text's two
vectors and for how many of the 303 queries the ten nearest of the 303 documents are the same set and the same
order; and for the queries of the candidate against the documents of the reference, the same against the
reference's own ranking. Then one line, the verdict (`verdict`): "within what was benchmarked" (exit status 0) when
the smallest cosine between the runtimes and the number of queries with the same ten are at least the two bounds
below, else "beyond what was benchmarked" (exit status 3). "Within" says that the candidate meets those two bounds
on these texts and nothing more: the bounds admit a little more difference than the one upgrade that was measured
on the benchmark showed, and a candidate that meets them was not itself benchmarked.

These are the statuses of a comparison attempt, `run` or `compare`. An attempt that reaches no verdict ends with a
line that says what was refused or what failed, and exit status 1 (2 for arguments the parser refuses). `--help`
prints the usage and exits 0 without a verdict.

What the check refuses of a reference is one thing: a reference that is the candidate's own program file, in `run`
and in `compare`, by the file's real path, a link to it included. It cannot tell two different files that start one
build apart (a copy of the packaged wrapper at another path starts the same build): given such a pair it compares
one runtime with itself and does not say so. Such a run reads so: the figures between the two "runtimes" are those
between two starts of one, a smallest cosine of 1.000000 and the same ten for all 303 queries, where the one
benchmarked upgrade gave 0.999913 and 280. Whoever changes the pin gives the pin before the change as the
reference; the check does not establish that for them. Two builds of one vLLM version at two store paths are two
programs and are compared.

`compare` checks the saved vectors before it computes a figure: every start's file, 303 vectors of 768 finite
numbers for each prefix, one version and one program for the two starts of a role.

The texts are public (this repository's tracked Markdown at TEXTS_COMMIT, read from git, and three sentences); no
private text is part of this check. A commit that is not in the repository (a shallow clone) ends the run with a
line that names it. --weights-root and --weights-spec are the launcher's: the directory that holds the verified
copy of the weights and the list they were verified against (EmbeddingGemma 2 at the deployed revision).
--driver-lib is the directory of the host's NVIDIA driver libraries alone, as the packaged runtime requires;
--temporary is a directory with a short path, in which vLLM binds a socket. --gpu is the GPU's index as nvidia-smi
shows it; the server is given the same number with CUDA_DEVICE_ORDER=PCI_BUS_ID, and the run ends where nvidia-smi
does not number the GPUs in that order (`memory_used`), so the GPU that is probed is the GPU that is used. Nothing
is started while nvidia-smi shows memory in use on the GPU or the port answers. A key is made for each start and
kept in a file of mode 0600; it is removed on every way out of the script by return or exception, and a signal that
ends the interpreter without unwinding does not run the cleanup (the stop of the server and the removal of the
key). Nothing of a key is printed. Needs Python 3.12, nix, git and nvidia-smi.

When the verdict is "beyond what was benchmarked", the benchmark's comparison is owed. It is, in five lines:
1. Start the reference and the candidate through the launcher with the deployment's manifest text unchanged.
2. Embed the benchmark's tuning tables through the servers (scripts/embedding-benchmark/embed_server.py): corpus and
   queries with the reference, the queries again with a second start of it (the control) and with the candidate.
3. Rank (rank.py --arms full) the reference, the control, and the candidate's queries against the reference's
   documents; pool and judge until no pair of a top list is ungraded.
4. measure.py: the candidate's queries against the reference by the benchmark's rule (nDCG@10 of the real queries at
   most 1.0 point lost with the interval's lower end at least -2.0, the same for recall@10 of the synthetic queries,
   and the interval of the guard's difference not entirely below zero).
5. The first such comparison, vLLM 0.32.0 to 0.34.0, with its commands and figures:
   docs/drafts/20261205-0030-embedding-models/runtime-upgrade-comparison.md.
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import secrets
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

REPOSITORY = Path(__file__).resolve().parents[2]
LAUNCHER = REPOSITORY / "nix/pkg/chronicle/model-runtime.py"
MIDDLEWARE = REPOSITORY / "nix/pkg/chronicle/embedding_manifest.py"
RUNTIME_FILE = "nix/pkg/chronicle/embedding-runtime.nix"
RUNTIME_PROGRAM = "bin/chronicle-embedding-runtime"

# The texts: the record's rule applied to this commit gives the list of this digest (303 texts).
TEXTS_COMMIT = "ec328fbf316038fd062bbdf617b27ffa556ca1e0"
TEXTS_SHA256 = "07a597e14e11fb1ecd72ce4770cc072291f9fdb7d50dc6e5dcce00cd5fae59eb"
RECORD_SENTENCES = ["how does the launcher verify the weight files",
                    "The launcher verifies every weight file against a pinned list of SHA-256 checksums before it starts the model server.",
                    "Matryoshka representation learning trains one embedding whose leading components are themselves usable embeddings."]
LENGTH_CLASSES = [(12, 79), (80, 299), (300, 999), (1000, 2999), (3000, 8000)]
TEXTS_PER_CLASS = 60
TEXT_COUNT = len(LENGTH_CLASSES) * TEXTS_PER_CLASS + len(RECORD_SENTENCES)

# What is served: EmbeddingGemma 2 as deployed, text only, production's prompts.
MODEL = "google/embeddinggemma-2"
QUERY_PREFIX = "task: search result | query: "
DOCUMENT_PREFIX = "title: none | text: "
NATIVE_DIMENSIONS = 768
MATRYOSHKA = [768, 512, 256, 128]
MAX_INPUT_TOKENS = 8192
TEXT_ONLY = {"vision_config": None, "audio_config": None}
GPU_MEMORY_SHARE = 0.1
TEXTS_PER_REQUEST = 8
NEAREST = 10

READY_SECONDS = 600
REQUEST_SECONDS = 300
STOP_SECONDS = 90
RELEASE_SECONDS = 120
STARTS = (("reference-a", "reference"), ("candidate-a", "candidate"), ("reference-b", "reference"), ("candidate-b", "candidate"))

# The verdict's two bounds, each met by the value itself: fixed by the campaign's coordinator on 2026-12-05 and told
# to the owner. They are not the figures of a measured upgrade. The one upgrade whose comparison on the benchmark was
# made, vLLM 0.32.0 to 0.34.0, gave MEASURED_COSINE and MEASURED_SAME_TEN of 303 on these texts, and that comparison
# held: the queries of 0.34.0 against the documents of 0.32.0 differed from 0.32.0 alone by +0.01 points of nDCG@10
# on the real queries (95 % interval -0.18 to +0.20), by +0.00 of recall@10 on the synthetic ones (-0.25 to +0.25)
# and by -0.07 on the guard (-0.42 to +0.26)
# (docs/drafts/20261205-0030-embedding-models/runtime-upgrade-comparison.md). The bounds admit more difference than
# that upgrade showed (0.999900 and 270 meet them), so a candidate that meets them is not shown to differ as little
# as 0.34.0 did from 0.32.0, and was not benchmarked; nor are the bounds a measure of search quality.
MIN_COSINE_BETWEEN_RUNTIMES = 0.9999
MIN_QUERIES_WITH_THE_SAME_TEN = 270
MEASURED_COSINE, MEASURED_SAME_TEN = "0.999913", 280
WITHIN, BEYOND = "within what was benchmarked", "beyond what was benchmarked"
# The exit status of each verdict of a comparison attempt (`run` or `compare`). An attempt that reaches no verdict
# ends with 1 (a refusal or a failure, with its line) or 2 (the argument parser's), so that no verdict's status is
# also that of an attempt that reached none. `--help` is no attempt: it exits 0 without a verdict.
VERDICT_STATUS = {WITHIN: 0, BEYOND: 3}


def public_texts():
    """The record's 303 texts. Files: every tracked `*.md` of TEXTS_COMMIT outside `docs/drafts/`, in the order of
    `git ls-tree`. Paragraphs: a file's text split at blank lines, each stripped. A paragraph is a candidate if it
    has 12 to 8000 characters and a letter; the same text counts once. Five classes by the number of characters
    (LENGTH_CLASSES); in each the candidates ordered by the SHA-256 of their UTF-8 bytes and the first 60 taken.
    Then the record's three sentences. The list must have the digest TEXTS_SHA256."""
    def git(*arguments):
        return subprocess.run(["git", "-C", str(REPOSITORY), *arguments], check=True, capture_output=True).stdout

    if subprocess.run(["git", "-C", str(REPOSITORY), "cat-file", "-e", TEXTS_COMMIT + "^{commit}"], capture_output=True).returncode != 0:
        sys.exit(f"the commit {TEXTS_COMMIT}, from whose Markdown the 303 texts are taken, is not in this repository (a shallow clone?): fetch it and run again")
    files = [name for name in git("ls-tree", "-r", "--name-only", "-z", TEXTS_COMMIT).decode().split("\0") if name.endswith(".md") and not name.startswith("docs/drafts/")]
    candidates = {}
    for name in files:
        for paragraph in re.split(r"\n[ \t]*\n", git("show", f"{TEXTS_COMMIT}:{name}").decode("utf-8", errors="strict")):
            paragraph = paragraph.strip()
            if 12 <= len(paragraph) <= 8000 and any(character.isalpha() for character in paragraph) and paragraph not in RECORD_SENTENCES:
                candidates.setdefault(paragraph, hashlib.sha256(paragraph.encode()).hexdigest())
    chosen = []
    for low, high in LENGTH_CLASSES:
        chosen.extend(paragraph for _, paragraph in sorted((digest, paragraph) for paragraph, digest in candidates.items() if low <= len(paragraph) <= high)[:TEXTS_PER_CLASS])
    chosen.extend(RECORD_SENTENCES)
    if hashlib.sha256(json.dumps(chosen, ensure_ascii=False).encode()).hexdigest() != TEXTS_SHA256:
        sys.exit(f"the texts taken from {TEXTS_COMMIT} are not the record's list (another digest): the rule or git's output changed")
    return chosen


def built_runtime(reference):
    """The program of a runtime, by its real path: of a store path as it is; of a flake reference, of its
    embedding-runtime.nix built with that flake's own nixpkgs."""
    if reference.startswith("/"):
        program = Path(reference) / RUNTIME_PROGRAM
    else:
        expression = (f"let flake = builtins.getFlake {json.dumps(reference)}; pkgs = import flake.inputs.nixpkgs {{ system = \"x86_64-linux\"; config.allowUnfree = true; }}; "
                      f"in pkgs.callPackage (flake.outPath + \"/{RUNTIME_FILE}\") {{ }}")
        built = subprocess.run(["nix", "build", "--impure", "--no-link", "--print-out-paths", "--expr", expression], capture_output=True, text=True)
        if built.returncode != 0:
            sys.exit(f"the runtime of {reference} was not built:\n{built.stderr[-2000:]}")
        program = Path(built.stdout.strip()) / RUNTIME_PROGRAM
    if not program.is_file():
        sys.exit(f"no {RUNTIME_PROGRAM} in the runtime of {reference}")
    return os.path.realpath(program)


def weights_identity(spec):
    return hashlib.sha256(json.dumps(spec, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def manifest(spec):
    """One manifest for every start: the deployed shape (the native dimensions, not sent), under a revision text of
    this check."""
    return {"format": "embedding-manifest-v1", "model": MODEL, "revision": spec["revision"] + ":bf16:text-only:8192:mean:768:runtime-comparison",
            "dimensions": NATIVE_DIMENSIONS, "sendDimensions": False, "queryPrefix": QUERY_PREFIX, "documentPrefix": DOCUMENT_PREFIX, "normalization": "cosine",
            "details": {"name": "EmbeddingGemma 2", "weights": weights_identity(spec), "runtime": "the runtimes under comparison", "dtype": "bfloat16", "pooling": "mean",
                        "maxInputTokens": MAX_INPUT_TOKENS, "nativeDimensions": NATIVE_DIMENSIONS, "matryoshka": MATRYOSHKA}}


def space_id(document):
    values = ["embedding-space-v2"] + [document[name] for name in ("model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization")]
    return hashlib.sha256(json.dumps(values, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()


def memory_used(gpu):
    """The memory in use, in MiB, on the GPU that nvidia-smi shows under the index `gpu`. A server is given the same
    number as its one visible device with CUDA_DEVICE_ORDER=PCI_BUS_ID, under which CUDA numbers the GPUs by their
    PCI bus ids in ascending order. nvidia-smi's index is "the natural enumeration returned by the driver", which
    its manual does not promise to be that order: it is required here at every probe, and a host where it is not
    that order ends the run, so that the GPU that is probed is the GPU a server is started on."""
    answer = subprocess.run(["nvidia-smi", "--query-gpu=index,pci.bus_id,memory.used", "--format=csv,noheader,nounits"], check=True, capture_output=True, text=True).stdout
    rows = [[field.strip() for field in line.split(",")] for line in answer.strip().splitlines()]
    by_bus = sorted(rows, key=lambda row: [int(part, 16) for part in re.split("[:.]", row[1])])
    if [int(row[0]) for row in by_bus] != list(range(len(rows))):
        sys.exit("nothing is started: nvidia-smi does not number this host's GPUs in the order of their PCI bus ids, the order in which a server is given its GPU")
    if not 0 <= gpu < len(rows):
        sys.exit(f"nothing is started: nvidia-smi shows no GPU of index {gpu}")
    return int(by_bus[gpu][2])


def listening(port):
    with socket.socket() as probe:
        return probe.connect_ex(("127.0.0.1", port)) == 0


def call(url, method, path, key, body):
    headers = {"Authorization": "Bearer " + key, **({"Content-Type": "application/json"} if body is not None else {})}
    request = urllib.request.Request(url + path, data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=REQUEST_SECONDS) as response:
            return response.status, response.headers.get_all("x-embedding-space"), response.read()
    except urllib.error.HTTPError as error:
        with error:
            return error.code, error.headers.get_all("x-embedding-space"), error.read()


def one_start(arguments, name, program, spec, texts):
    """Starts one server, embeds the texts and stops it. Returns what the server's `GET /version` answered; the
    vectors are written to vectors-<name>.json in the work directory."""
    work, url = Path(arguments.work), f"http://127.0.0.1:{arguments.port}"
    used = memory_used(arguments.gpu)
    if used != 0 or listening(arguments.port):
        sys.exit(f"nothing started for {name}: GPU {arguments.gpu} shows {used} MiB in use, or port {arguments.port} answers")
    directory = work / name
    directory.mkdir()
    credentials = directory / "credentials"
    credentials.mkdir(mode=0o700)
    (credentials / "api-key").touch(mode=0o600)
    # The key's file exists from here to the end of this block and no longer, whether the block is left by return or
    # by exception. A signal that ends the interpreter without unwinding runs none of the cleanup below.
    try:
        key = secrets.token_urlsafe(32)
        (credentials / "api-key").write_text(key)
        document = manifest(spec)
        (directory / "manifest.json").write_text(json.dumps(document, indent=1))
        # vLLM takes a configuration file by its name's ending; JSON is YAML.
        (directory / "vllm.yaml").write_text(json.dumps({"served-model-name": MODEL, "host": "127.0.0.1", "port": arguments.port, "runner": "pooling", "dtype": "bfloat16",
                                                         "max-model-len": MAX_INPUT_TOKENS, "gpu-memory-utilization": GPU_MEMORY_SHARE, "enforce-eager": True}))
        (directory / "runtime.json").write_text(json.dumps({"root": arguments.weights_root, "weights": spec, "executable": program, "vllmConfig": str(directory / "vllm.yaml"),
                                                            "manifest": {"document": str(directory / "manifest.json"), "middleware": str(MIDDLEWARE), "hfOverrides": TEXT_ONLY},
                                                            "url": url, "model": MODEL, "readyTimeout": READY_SECONDS}))
        home = work / "cache"
        home.mkdir(exist_ok=True)
        # CUDA_DEVICE_ORDER: the number names the GPU that memory_used probes.
        environment = {"PATH": os.environ["PATH"], "CUDA_DEVICE_ORDER": "PCI_BUS_ID", "CUDA_VISIBLE_DEVICES": str(arguments.gpu), "VLLM_TARGET_DEVICE": "cuda",
                       "CHRONICLE_NVIDIA_DRIVER_LIB": arguments.driver_lib, "LD_LIBRARY_PATH": "", "HOME": str(home), "XDG_CACHE_HOME": str(home), "HF_HOME": str(home / "hf"),
                       "VLLM_CACHE_ROOT": str(home / "vllm"), "TRITON_CACHE_DIR": str(home / "triton"), "CUDA_CACHE_PATH": str(home / "cuda"), "TMPDIR": arguments.temporary,
                       "HF_HUB_DISABLE_IMPLICIT_TOKEN": "1", "HF_HUB_DISABLE_TELEMETRY": "1", "CREDENTIALS_DIRECTORY": str(credentials), "PYTHONDONTWRITEBYTECODE": "1"}
        with (directory / "server.log").open("wb") as log:
            server = subprocess.Popen([sys.executable, str(LAUNCHER), "serve", str(directory / "runtime.json")], env=environment, stdin=subprocess.DEVNULL, stdout=log,
                                      stderr=subprocess.STDOUT, start_new_session=True)
        try:
            ready = subprocess.Popen([sys.executable, str(LAUNCHER), "ready", str(directory / "runtime.json")],
                                     env={"PATH": os.environ["PATH"], "CREDENTIALS_DIRECTORY": str(credentials), "PYTHONDONTWRITEBYTECODE": "1"},
                                     stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            while ready.poll() is None and server.poll() is None:
                time.sleep(2)
            if ready.poll() is None:
                ready.kill()
            _, errors = ready.communicate()
            if ready.returncode != 0 or server.poll() is not None:
                sys.exit(f"{name}: the server did not become ready (the launcher's ready: exit {ready.returncode}, {errors.strip()!r}); its log is {directory / 'server.log'}")
            status, _, body = call(url, "GET", "/version", key, None)
            if status != 200:
                sys.exit(f"{name}: GET /version answered {status}")
            version = json.loads(body)["version"]
            found, identifier = {}, space_id(document)
            for kind, prefix in (("query", QUERY_PREFIX), ("document", DOCUMENT_PREFIX)):
                found[kind] = []
                for first in range(0, len(texts), TEXTS_PER_REQUEST):
                    status, stamps, body = call(url, "POST", "/v1/embeddings", key, {"model": MODEL, "input": [prefix + text for text in texts[first:first + TEXTS_PER_REQUEST]], "encoding_format": "float"})
                    if status != 200 or stamps != [identifier]:
                        sys.exit(f"{name}: a request for {kind} vectors was answered {status}, or without the manifest's stamp")
                    found[kind].extend(entry["embedding"] for entry in sorted(json.loads(body)["data"], key=lambda entry: entry["index"]))
            if any(len(vector) != NATIVE_DIMENSIONS for kind in found for vector in found[kind]) or any(len(found[kind]) != len(texts) for kind in found):
                sys.exit(f"{name}: the server did not answer one vector of {NATIVE_DIMENSIONS} components for every text")
            (work / f"vectors-{name}.json").write_text(json.dumps({"runtime": version, "program": program, **found}))
            return version
        finally:
            if server.poll() is None:
                os.killpg(server.pid, signal.SIGTERM)
            try:
                server.wait(STOP_SECONDS)
            except subprocess.TimeoutExpired:
                os.killpg(server.pid, signal.SIGKILL)
                server.wait()
            deadline = time.monotonic() + RELEASE_SECONDS
            while memory_used(arguments.gpu) != 0 and time.monotonic() < deadline:
                time.sleep(2)
    finally:
        (credentials / "api-key").unlink()


def run(arguments):
    work = Path(arguments.work)
    if not work.is_dir() or any(work.iterdir()):
        sys.exit("--work must be an empty directory")
    if not Path(arguments.temporary).is_dir() or len(arguments.temporary) > 40:
        sys.exit("--temporary must be a directory with a path of at most 40 characters: vLLM binds a socket in it")
    spec = json.loads(Path(arguments.weights_spec).read_text())
    texts = public_texts()
    programs = {"reference": built_runtime(arguments.reference), "candidate": built_runtime(f"git+file://{REPOSITORY}")}
    # Refuses the candidate's own program file as the reference, and no more: two different files that start one
    # build are not told apart (the header says how such a run reads).
    if programs["reference"] == programs["candidate"]:
        sys.exit(f"refused: --reference {arguments.reference} is the program {programs['reference']}, which is also the candidate's, the pin of this tree: "
                 "one runtime given twice compares nothing. Give the runtime before the change.")
    print(f"texts: {len(texts)} of commit {TEXTS_COMMIT}, list {TEXTS_SHA256}")
    for role, program in programs.items():
        print(f"{role}: {program}")
    versions = {}
    for name, role in STARTS:
        started = time.monotonic()
        versions[name] = one_start(arguments, name, programs[role], spec, texts)
        print(f"{name}: GET /version {versions[name]}, {2 * len(texts)} vectors, {round(time.monotonic() - started)} s", flush=True)
    compare(arguments)


def unit(vector):
    norm = math.sqrt(math.fsum(value * value for value in vector))
    return [value / norm for value in vector]


def cosines(queries, documents):
    """The cosine of every query with every document, in double precision."""
    documents = [unit(vector) for vector in documents]
    return [[math.sumprod(query, document) for document in documents] for query in map(unit, queries)]


def nearest(table):
    """Each query's NEAREST documents by cosine, equal cosines by the text's place in the list."""
    return [sorted(range(len(row)), key=lambda place: -row[place])[:NEAREST] for row in table]


def rankings(first, second):
    tops = nearest(first), nearest(second)
    shared = [len(set(a) & set(b)) for a, b in zip(*tops)]
    return {"sameSet": sum(count == NEAREST for count in shared), "sameOrder": sum(a == b for a, b in zip(*tops)), "sameNearest": sum(a[0] == b[0] for a, b in zip(*tops)),
            "meanShared": sum(shared) / len(shared), "fewestShared": min(shared)}


def pair(left, right):
    """The record's figures of two starts' vectors; "mixed" is the queries of `right` against the documents of
    `left`, compared with `left`'s own ranking."""
    both = [side["query"] + side["document"] for side in (left, right)]
    own = [math.sumprod(a, b) for a, b in zip(map(unit, both[0]), map(unit, both[1]))]
    tables = cosines(left["query"], left["document"]), cosines(right["query"], right["document"])
    return {"vectors": len(both[0]), "identicalVectors": sum(a == b for a, b in zip(*both)),
            "largestDifferenceOfAComponent": max(abs(x - y) for a, b in zip(*both) for x, y in zip(a, b)), "smallestCosineOfOneText": min(own),
            "queries": len(tables[0]), **rankings(*tables), "mixed": rankings(tables[0], cosines(right["query"], left["document"]))}


def verdict(between):
    """The one line. `between`: the figures of the four pairs of a start of the reference and a start of the
    candidate; the smallest cosine and the fewest queries with the same ten among them are read."""
    cosine = min(figures["smallestCosineOfOneText"] for figures in between)
    same = min(figures["mixed"]["sameSet"] for figures in between)
    queries = between[0]["queries"]
    met = cosine >= MIN_COSINE_BETWEEN_RUNTIMES, same >= MIN_QUERIES_WITH_THE_SAME_TEN
    said = {True: "met", False: "not met"}
    read = (f"smallest cosine between the runtimes {cosine:.6f} (bound: at least {MIN_COSINE_BETWEEN_RUNTIMES}, {said[met[0]]}), the same ten for {same} of {queries} queries of the "
            f"candidate against the reference's documents (bound: at least {MIN_QUERIES_WITH_THE_SAME_TEN}, {said[met[1]]})")
    if all(met):
        return WITHIN, (f"VERDICT: {WITHIN}: the candidate meets both bounds of this check: {read}. The one upgrade whose comparison on the benchmark was made, "
                        f"vLLM 0.32.0 to 0.34.0, gave {MEASURED_COSINE} and {MEASURED_SAME_TEN} on these texts; the bounds admit more difference than that, "
                        "and meeting them is not having been benchmarked.")
    return BEYOND, (f"VERDICT: {BEYOND}: the candidate does not meet both bounds of this check: {read}. The benchmark's comparison (this script's header; "
                    "docs/drafts/20261205-0030-embedding-models/runtime-upgrade-comparison.md) is owed before the candidate serves an index that the reference built.")


def finite(value):
    try:
        return type(value) in (int, float) and math.isfinite(value)
    except OverflowError:
        return False


def saved_starts(work):
    """The vectors `run` saved, checked before any figure is computed from them. Every start has its file, which
    names its runtime's version and program and holds for each prefix TEXT_COUNT vectors of NATIVE_DIMENSIONS finite
    numbers, none of them all zeros; the two starts of a role name one version and one program; and the two roles
    do not name one program file, by the files' real paths. That refuses the candidate's own program file given as
    the reference. Two different files that start one build are not told apart here: their figures are those of
    two starts of one runtime. Anything else ends the comparison with a line that says what was found."""
    starts = {}
    for name, _ in STARTS:
        file = work / f"vectors-{name}.json"
        try:
            found = json.loads(file.read_text())
        except (OSError, ValueError) as error:
            sys.exit(f"refused: {file} cannot be read as the vectors of a start ({type(error).__name__})")
        if not isinstance(found, dict) or not all(isinstance(found.get(member), str) and found[member] for member in ("runtime", "program")):
            sys.exit(f"refused: {file} does not name its runtime's version and program")
        for kind in ("query", "document"):
            rows = found.get(kind)
            if not isinstance(rows, list) or len(rows) != TEXT_COUNT:
                sys.exit(f"refused: {file} holds {len(rows) if isinstance(rows, list) else 'no list of'} vectors of the {kind} prefix, not {TEXT_COUNT}")
            for row in rows:
                if not isinstance(row, list) or len(row) != NATIVE_DIMENSIONS:
                    sys.exit(f"refused: {file} holds, for the {kind} prefix, a vector of {len(row) if isinstance(row, list) else 'no list of'} components, not {NATIVE_DIMENSIONS}")
                if not all(finite(value) for value in row) or not any(row):
                    sys.exit(f"refused: {file} holds, for the {kind} prefix, a vector with a component that is no finite number, or a vector of zeros")
        starts[name] = found
    for role in ("reference", "candidate"):
        for member, said in (("runtime", "versions"), ("program", "programs")):
            if starts[role + "-a"][member] != starts[role + "-b"][member]:
                sys.exit(f"refused: the two starts of the {role} name two {said}: {starts[role + '-a'][member]} and {starts[role + '-b'][member]}")
    programs = {role: os.path.realpath(starts[role + "-a"]["program"]) for role in ("reference", "candidate")}
    if programs["reference"] == programs["candidate"]:
        sys.exit(f"refused: the saved vectors of the reference and of the candidate name one program, {programs['reference']}: one runtime given twice compares nothing")
    return starts


def compare(arguments):
    work = Path(arguments.work)
    starts = saved_starts(work)
    for role in ("reference", "candidate"):
        print(f"{role}: vLLM {starts[role + '-a']['runtime']}, {starts[role + '-a']['program']}")

    def shown(title, figures):
        mixed = figures["mixed"]
        print(f"{title}: largest difference of a component {figures['largestDifferenceOfAComponent']:.1e}, smallest cosine of one text's two vectors "
              f"{figures['smallestCosineOfOneText']:.6f} (1 - {1 - figures['smallestCosineOfOneText']:.1e}), identical vectors {figures['identicalVectors']} of {figures['vectors']}; "
              f"ten nearest the same set for {figures['sameSet']} of {figures['queries']} queries, the same order for {figures['sameOrder']}; "
              f"queries of the second against documents of the first: the same set for {mixed['sameSet']}, the same order for {mixed['sameOrder']}")

    results = {"texts": {"commit": TEXTS_COMMIT, "sha256OfTheList": TEXTS_SHA256}, "pairs": {}}
    for role in ("reference", "candidate"):
        results["pairs"][f"{role}-a:{role}-b"] = pair(starts[role + "-a"], starts[role + "-b"])
        shown(f"two starts of the {role}", results["pairs"][f"{role}-a:{role}-b"])
    between = []
    for reference in ("reference-a", "reference-b"):
        for candidate in ("candidate-a", "candidate-b"):
            between.append(pair(starts[reference], starts[candidate]))
            results["pairs"][f"{reference}:{candidate}"] = between[-1]
            shown(f"{reference} against {candidate}", between[-1])
    results["verdict"], line = verdict(between)
    (work / "comparison.json").write_text(json.dumps(results, indent=1))
    print(line)
    sys.exit(VERDICT_STATUS[results["verdict"]])


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    operations = parser.add_subparsers(dest="operation", required=True)
    running = operations.add_parser("run")
    running.add_argument("--reference", required=True, help="the runtime before the change: a store path, or a flake reference of this repository. The candidate's own program "
                         "file is refused; another file that starts the same build is not recognised, so giving the runtime before the change is the caller's to do")
    running.add_argument("--weights-root", required=True, help="the launcher's root of verified weights")
    running.add_argument("--weights-spec", required=True, help="the list the weights were verified against: a JSON file of repository, revision and files")
    running.add_argument("--driver-lib", required=True, help="a directory that holds the host's NVIDIA driver libraries and nothing else")
    running.add_argument("--gpu", required=True, type=int, help="the GPU's index as nvidia-smi shows it")
    running.add_argument("--port", required=True, type=int)
    running.add_argument("--work", required=True, help="an empty directory: the starts' files and logs, the vectors, the comparison")
    running.add_argument("--temporary", required=True, help="a directory with a short path")
    comparing = operations.add_parser("compare")
    comparing.add_argument("--work", required=True, help="the work directory of a run")
    arguments = parser.parse_args()
    if arguments.operation == "run":
        run(arguments)
    else:
        compare(arguments)


if __name__ == "__main__":
    main()

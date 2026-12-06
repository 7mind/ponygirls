#!/usr/bin/env python3
"""The serving check of the chosen checkpoint (the coordinator's ruling 6 and amendment A10 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12): the delivered directory, served
by the campaign's model server through its launcher, against the harness's own vectors of the same directory, on
public texts, at 768, 256 and 128 dimensions. A reported figure: nothing here has a threshold.

Why. The harness scores vectors it computes itself (embed.Encoder: the tokenizer, the transformer, the pooling and
the normalisation, a narrower arm being the first components of the full vector, normalised). A deployment's
vectors are a server's: vLLM behind the launcher (nix/pkg/chronicle/model-runtime.py), which cuts and normalises by
itself. This says how far the two are apart for one directory, and whether the server takes what the harness takes:
texts of more than 2,048 tokens (the trainer's limit) and texts that hold a placeholder token.

The identity. The launcher takes weights by a list of a repository, a 40-digit revision and the files' SHA-256, and
a local checkpoint has neither of the first two. The check runs with an identity MADE FOR THE CHECK: the repository
`local/b3-serving-check` and a revision that is the first 40 hexadecimal digits of the SHA-256 of the delivered
record's identity. Neither names a repository of a hub or a commit, and the served model's name is the same made
text. A rollout still needs an identity for weights without a repository.

Of the campaign's line (A10: this script is of that line, which holds unit U2's correction): the launcher that
declares a manifest's one width, which `served` is given by its path; unit U2's record,
docs/drafts/20261205-0030-embedding-models/u2-model-server-vllm-0.34.0.md; and
chronicle/scripts/compare-embedding-runtimes.py, whose start of a server this one follows.

    texts      the list of public texts, from the tracked Markdown of one commit of this repository outside
               docs/drafts/ (read from git's objects; nothing is written to the repository). The 303 texts of unit
               U2's record (u2-model-server-vllm-0.34.0.md, section 4) by its rule and in its order: for the
               record's commit the list must have the record's digest, else the command ends 1 and writes nothing.
               Then 6 long texts, the 6 longest files cut to their first 24,000 characters, meant to have more than
               2,048 tokens and fewer than the server's 8,192. Then 6 texts with a placeholder: the first six of
               the 303's class of 300 to 999 characters, each with one of the stock tokenizer's multimodal
               placeholder strings after its first sentence. With a tokenizer's directory every text's number of
               tokens under the document prefix is recorded, and how many texts of a kind have more than 2,048.
    provision  makes the launcher's weights directory of the delivered directory under the identity made for the
               check: <weights-root>/<identity> holds a copy of every file delivered.json lists (hashed while it is
               copied; another SHA-256 than the record's is a refusal) and `.complete.json`, the list; nothing else
               and no link, which is what the launcher's `verify` requires before it serves. Writes the list
               (repository, revision, files) and beside it a file that says what the two made members are. A
               directory that is there is taken only if it is identical.
    harness    the harness's vectors of the texts: embed.Encoder over the delivered directory, as
               student_controls.py `vectors` uses it, every text once under the query prompt and once under the
               document prompt, at the full width, and every text's number of tokens. Needs the harness's
               environment and one GPU (the one CUDA_VISIBLE_DEVICES names; never GPU 0 of this host).
    served     one start of the model server for one width, by the launcher's `serve` and `ready` with the files
               unit U2's run wrote (a key of mode 0600, the manifest, vLLM's configuration, the launcher's
               configuration), then the texts as a service sends them (POST /v1/embeddings, eight texts to a
               request, the manifest's prefix before each, `dimensions` exactly when the manifest sends them),
               then the stop. The manifest of 768 is the deployed shape (the native dimensions, not sent); those of
               256 and 128 state the width as their dimensions, sent, under the native 768, for which the launcher
               has the server cut every answer to the width and normalise it, and refuse a request for another
               (manifest_document). The 303 texts are asked first, in the record's requests; the long texts and
               the texts with a placeholder after them, in requests of their own. A request that is refused is
               asked again text by text, and a text that stays refused is recorded as that. Records the stamp of
               the answers (X-Embedding-Space) and the launcher's and the runtime's paths. Nothing is started while
               nvidia-smi shows memory in use on the GPU or the port answers. --driver-lib is a directory of the
               host's NVIDIA driver libraries alone, as the packaged runtime requires, and --temporary a directory
               with a short path, in which vLLM binds a socket (both as
               chronicle/scripts/compare-embedding-runtimes.py takes them). Needs nvidia-smi, the packaged runtime
               and one GPU of 1 to 7.
    compare    per width, the served vectors against the harness's (its first N components, normalised, as rank.py
               cuts an arm): the largest absolute difference of a component, the smallest cosine of one text's two
               vectors with its first percentile and its median, and for how many of the 303 queries the ten
               nearest of the 303 documents are the same set, are in the same order and have the same nearest: of
               the server's own vectors, and ("mixed") of the served query vectors against the harness's document
               vectors, each against the harness's own ranking. Apart from the 303, the same of the long texts and
               of the texts with a placeholder, text by text. Standard library only, so that it runs anywhere.

Standard output holds names, digests, counts and figures, never a text of the list.
"""

import argparse
import hashlib
import http.client
import json
import math
import operator
import os
from pathlib import PurePosixPath
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

import benchmark_eval
import store
import student_data
import student_deliver

# --- the texts --------------------------------------------------------------------------------------------------

# The 303 texts of unit U2's record: its rule applied to this commit gives the list of this digest (the SHA-256 of
# the list as JSON, written with only the escapes JSON requires).
RECORD_COMMIT = "ec328fbf316038fd062bbdf617b27ffa556ca1e0"
RECORD_SHA256 = "07a597e14e11fb1ecd72ce4770cc072291f9fdb7d50dc6e5dcce00cd5fae59eb"
RECORD_SENTENCES = ["how does the launcher verify the weight files",
                    "The launcher verifies every weight file against a pinned list of SHA-256 checksums before it starts the model server.",
                    "Matryoshka representation learning trains one embedding whose leading components are themselves usable embeddings."]
LENGTH_CLASSES = [(12, 79), (80, 299), (300, 999), (1000, 2999), (3000, 8000)]
TEXTS_PER_CLASS = 60
DRAFTS = "docs/drafts/"
PARAGRAPH_BREAK = re.compile(r"\n[ \t]*\n")
KINDS = ("303", "long", "placeholder")
# The trainer cut a text at this many tokens (its --max-len); the harness and a deployment cut nothing.
TRAINER_TOKENS = 2048
# The most tokens of an input the server is started for (max-model-len, the manifest's maxInputTokens): a request
# beyond them is refused.
SERVER_TOKENS = 8192
# The long texts: this many of the longest files, each cut to its first LONG_CHARACTERS characters so that it stays
# under SERVER_TOKENS (about 6,000 tokens at four characters a token; a file of tables has fewer characters a
# token). The cut is by characters because the list is made without a tokenizer; with --tokenizer-dir `texts`
# counts the tokens, and `served` records a text the server refuses.
LONG_FILES = 6
LONG_CHARACTERS = 24000
# The texts with a placeholder: the first PLACEHOLDER_TEXTS of this class of the 303, with one of these strings of
# the stock tokenizer (its multimodal placeholders) after the first sentence, taken in turn.
PLACEHOLDER_CLASS = (300, 999)
PLACEHOLDER_TEXTS = 6
PLACEHOLDERS = ("<|image|>", "<|audio|>", "<|video|>")
SENTENCE_END = re.compile(r"[.!?](?=\s)")
COMMIT = re.compile("[0-9a-f]{40}")

# --- the identity made for the check, and what the launcher requires of a list of weights -------------------------

# MADE FOR THE CHECK: no repository of a hub has this name, and the revision that goes with it (check_spec) is no
# commit. The launcher's `fetch` is never run with them; `provision` here copies the files from the local directory.
CHECK_REPOSITORY = "local/b3-serving-check"
MADE_FOR_THE_CHECK = ("repository and revision are made for the serving check (student_serving.py): they name no repository of a hub and no commit; "
                      "the revision is the first 40 hexadecimal digits of the SHA-256 of the delivered record's identity")
MARKER = ".complete.json"
TOKENIZER_DATA = ("tokenizer.json", "tokenizer.model", "spiece.model", "vocab.json")
WEIGHT_ENDINGS = (".safetensors", ".bin")
INDEX_ENDINGS = (".safetensors.index.json", ".bin.index.json")
SHARD = re.compile(r"(.*)-[0-9]{5}-of-[0-9]{5}(\.safetensors|\.bin)")
SHA256 = re.compile("[0-9a-f]{64}")
BLOCK = 1 << 24

# --- what is served ---------------------------------------------------------------------------------------------

# The student is of the model family of EmbeddingGemma 2: the harness's prompts for it are production's prefixes.
FAMILY = "gemma"
FORMS = ("query", "document")
QUERY_PREFIX = benchmark_eval.QUERY_PROMPT
DOCUMENT_PREFIX = benchmark_eval.DOCUMENT_PROMPT
NATIVE_DIMENSIONS = benchmark_eval.WIDTHS[0]
MATRYOSHKA = list(benchmark_eval.WIDTHS)
CHECK_WIDTHS = (768, 256, 128)
# The served model's name: made for the check, as the repository is.
SERVED_MODEL = CHECK_REPOSITORY
# What unit U2's run stated of the stock model's server, kept for the student's: 2-byte floats, mean pooling, 8,192
# tokens, a tenth of the GPU's memory. The details of the manifest are texts for people and are not read from the
# delivered directory.
DTYPE = "bfloat16"
POOLING = "mean"
GPU_MEMORY_SHARE = 0.1
# The members of vLLM's --hf-overrides of unit U2's run, which serve the stock model as text only.
TEXT_ONLY = {"vision_config": None, "audio_config": None}
TEXTS_PER_REQUEST = 8
NEAREST = benchmark_eval.TOP
EMBEDDINGS_PATH = "/v1/embeddings"
MANIFEST_PATH = "/v1/embeddings/manifest"
SPACE_HEADER = "x-embedding-space"
SPACE_VERSION = "embedding-space-v2"
SPACE_MEMBERS = ("model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization")
# The host's NVIDIA driver libraries the packaged runtime requires in the directory of --driver-lib, and the file by
# which it knows a system library directory, which it refuses (nix/pkg/chronicle/embedding-runtime.nix).
DRIVERS = ("libcuda.so.1", "libnvidia-ml.so.1", "libnvidia-ptxjitcompiler.so.1")
SYSTEM_LIBRARY = "libc.so.6"
# vLLM binds a socket in its temporary directory, and a socket's path has at most 107 characters.
TEMPORARY_PATH_CHARACTERS = 40
MEMORY_QUERY = ["nvidia-smi", "--query-gpu=index,pci.bus_id,memory.used", "--format=csv,noheader,nounits"]
READY_SECONDS = 600
READY_POLL_SECONDS = 2
REQUEST_SECONDS = 300
STOP_SECONDS = 90
RELEASE_SECONDS = 60
WRITTEN_SECONDS = 30
MESSAGE_CHARACTERS = 300
ENDING_SIGNALS = (signal.SIGTERM, signal.SIGHUP)


# --- texts ------------------------------------------------------------------------------------------------------

def git(repository, *arguments):
    """Standard output of one git command on the repository. Only commands that read objects are run."""
    return subprocess.run(["git", "-C", repository, *arguments], check=True, capture_output=True).stdout


def markdown_files(repository, commit):
    """{path: text} of the commit's tracked `*.md` outside docs/drafts/, in the order of `git ls-tree`. The work
    tree is not looked at."""
    names = [name for name in git(repository, "ls-tree", "-r", "--name-only", "-z", commit).decode().split("\0") if name.endswith(".md") and not name.startswith(DRAFTS)]
    return {name: git(repository, "show", "%s:%s" % (commit, name)).decode("utf-8", errors="strict") for name in names}


def candidates_of(files):
    """The candidates of the record's rule, {paragraph: SHA-256 of its UTF-8 bytes}: every part of a file between
    blank lines, stripped, that has 12 to 8000 characters and a letter; the same text once; the record's three
    sentences are no candidates (they end the list)."""
    low, high = LENGTH_CLASSES[0][0], LENGTH_CLASSES[-1][1]
    found = {}
    for text in files.values():
        for paragraph in PARAGRAPH_BREAK.split(text):
            paragraph = paragraph.strip()
            if low <= len(paragraph) <= high and any(character.isalpha() for character in paragraph) and paragraph not in RECORD_SENTENCES:
                found.setdefault(paragraph, hashlib.sha256(paragraph.encode()).hexdigest())
    return found


def classes_of(candidates):
    """For each class of LENGTH_CLASSES: (how many candidates it has, its first TEXTS_PER_CLASS by their digest)."""
    out = []
    for low, high in LENGTH_CLASSES:
        members = sorted((digest, paragraph) for paragraph, digest in candidates.items() if low <= len(paragraph) <= high)
        out.append((len(members), [paragraph for _, paragraph in members[:TEXTS_PER_CLASS]]))
    return out


def record_list(classes):
    """The record's list: the classes from the shortest, each in its order, then the record's three sentences."""
    return [paragraph for _, taken in classes for paragraph in taken] + RECORD_SENTENCES


def list_digest(value):
    """The SHA-256 of a list as JSON, written with only the escapes JSON requires (the record's digest of its texts)."""
    return hashlib.sha256(json.dumps(value, ensure_ascii=False).encode()).hexdigest()


def long_texts(files):
    """The LONG_FILES longest files by characters (files of one length in the order of `git ls-tree`), each cut to
    its first LONG_CHARACTERS characters."""
    return [files[name][:LONG_CHARACTERS] for name in sorted(files, key=lambda name: -len(files[name]))[:LONG_FILES]]


def with_placeholder(text, placeholder):
    """The text with the placeholder after its first sentence: after the first full stop, question mark or
    exclamation mark that white space follows; in a text without one, after its first line."""
    found = SENTENCE_END.search(text)
    place = found.end() if found else text.index("\n") if "\n" in text else len(text)
    return text[:place] + " " + placeholder + text[place:]


def placeholder_texts(classes):
    """The first PLACEHOLDER_TEXTS texts of PLACEHOLDER_CLASS, each with one of PLACEHOLDERS, taken in turn."""
    taken = classes[LENGTH_CLASSES.index(PLACEHOLDER_CLASS)][1][:PLACEHOLDER_TEXTS]
    return [with_placeholder(text, PLACEHOLDERS[place % len(PLACEHOLDERS)]) for place, text in enumerate(taken)]


def entries_of(by_kind):
    """The list's entries, {"kind", "text"}, of {kind: texts}: the kinds in the order of KINDS."""
    return [{"kind": kind, "text": text} for kind in KINDS for text in by_kind[kind]]


def entries_digest(entries):
    """One digest for the whole list, by which the vectors of a file are known to be of this list."""
    return list_digest([[entry["kind"], entry["text"]] for entry in entries])


def token_counts(tokenizer, entries):
    """Every text's number of tokens as the harness's encoder counts them: the document prefix and the text, with
    the special tokens, nothing cut."""
    return [len(tokenizer(DOCUMENT_PREFIX + entry["text"], add_special_tokens=True)["input_ids"]) for entry in entries]


def counts_of(entries):
    """{kind: its texts' number}, and where the entries have token counts, per kind how many texts have more tokens
    than the trainer took and than the server takes, and the most tokens of one."""
    of_kind = {kind: [entry for entry in entries if entry["kind"] == kind] for kind in KINDS}
    counts = {kind: len(members) for kind, members in of_kind.items()}
    if entries and all("tokens" in entry for entry in entries):
        for name, limit in (("moreThan%dTokens" % TRAINER_TOKENS, TRAINER_TOKENS), ("moreThan%dTokens" % SERVER_TOKENS, SERVER_TOKENS)):
            counts[name] = {kind: sum(1 for entry in members if entry["tokens"] > limit) for kind, members in of_kind.items()}
        counts["mostTokens"] = {kind: max((entry["tokens"] for entry in members), default=None) for kind, members in of_kind.items()}
    return counts


def read_list(path):
    """(the entries of a file `texts` wrote, the list's digest). A file whose entries do not have its digest is
    refused: the vectors of the other files are tied to the list by it."""
    document = store.required_json(path)
    entries = document.get("texts") if isinstance(document, dict) else None
    if (not isinstance(entries, list) or any(not isinstance(entry, dict) or entry.get("kind") not in KINDS or not isinstance(entry.get("text"), str) for entry in entries)
            or entries_digest(entries) != document.get("sha256OfTheList")):
        raise SystemExit("refused: %s is not a list of texts as `texts` writes it (its entries, a kind or the digest)" % path)
    return entries, document["sha256OfTheList"]


def texts(arguments):
    commit = arguments.commit
    if COMMIT.fullmatch(commit) is None:
        raise SystemExit("refused: --commit is the 40 hexadecimal digits of a commit")
    if subprocess.run(["git", "-C", arguments.repository, "cat-file", "-e", commit + "^{commit}"], capture_output=True).returncode != 0:
        raise SystemExit("refused: the commit %s is not in the repository %s (a shallow clone?)" % (commit, arguments.repository))
    files = markdown_files(arguments.repository, commit)
    classes = classes_of(candidates_of(files))
    record = record_list(classes)
    digest = list_digest(record)
    entries = entries_of({"303": record, "long": long_texts(files), "placeholder": placeholder_texts(classes)})
    out = {"commit": commit, "files": len(files), "sha256OfThe303": digest, "sha256OfTheList": entries_digest(entries), "tokenizer": None,
           "classes": [{"characters": list(bounds), "candidates": candidates, "taken": len(taken)} for bounds, (candidates, taken) in zip(LENGTH_CLASSES, classes)],
           "longestCharacters": {kind: max((len(entry["text"]) for entry in entries if entry["kind"] == kind), default=None) for kind in KINDS}}
    if arguments.tokenizer_dir != "none":
        from transformers import AutoTokenizer
        tokenizer = AutoTokenizer.from_pretrained(arguments.tokenizer_dir, local_files_only=True)
        for entry, count in zip(entries, token_counts(tokenizer, entries)):
            entry["tokens"] = count
        # How many tokens each placeholder string is by itself: 1 where the tokenizer knows it as a token.
        out.update({"tokenizer": arguments.tokenizer_dir,
                    "placeholders": {placeholder: len(tokenizer(placeholder, add_special_tokens=False)["input_ids"]) for placeholder in PLACEHOLDERS}})
    out["counts"] = counts_of(entries)
    print(json.dumps(out))
    if commit == RECORD_COMMIT and digest != RECORD_SHA256:
        raise SystemExit("refused: the 303 texts of the record's commit have the digest %s, not the record's %s: the rule or git's output changed; nothing is written"
                         % (digest, RECORD_SHA256))
    store.write_json(arguments.out, {**out, "texts": entries})


# --- provision --------------------------------------------------------------------------------------------------

def spec_identity(spec):
    """The launcher's name of a list of weights (model-runtime.py, `identity`): the SHA-256 of its compact JSON with
    sorted keys. The directory of the weights and the manifest's `details.weights` are this."""
    return hashlib.sha256(json.dumps(spec, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def check_spec(record):
    """The list of weights of a delivered record (delivered.json of student_deliver.py), under the identity MADE FOR
    THE CHECK: CHECK_REPOSITORY, which is no repository of a hub, and a revision that is no commit but the first 40
    hexadecimal digits of the SHA-256 of the record's identity, so that another delivered directory is another
    revision. The files are the record's, each with the SHA-256 the record states."""
    return {"repository": CHECK_REPOSITORY, "revision": hashlib.sha256(record["identity"].encode()).hexdigest()[:40],
            "files": {path: entry["sha256"] for path, entry in sorted(record["files"].items())}}


def spec_refusal(spec):
    """Why the launcher refuses a list of weights (model-runtime.py, `validate_spec`), or None for a list it takes:
    exactly repository, revision and files; a revision of 40 lowercase hexadecimal digits; among the files the
    model's and the tokenizer's configuration, tokenizer data and weights; shards only with their index; every path
    relative, without `..`, written as it is read and not the marker's; every checksum a lowercase SHA-256."""
    if not isinstance(spec, dict) or set(spec) != {"repository", "revision", "files"} or not isinstance(spec["files"], dict):
        return "its members are not repository, revision and files"
    names = spec["files"]
    if not isinstance(spec["revision"], str) or COMMIT.fullmatch(spec["revision"]) is None:
        return "the revision is not 40 lowercase hexadecimal digits"
    if "config.json" not in names or "tokenizer_config.json" not in names:
        return "config.json or tokenizer_config.json is not among the files"
    if not any(name in names for name in TOKENIZER_DATA):
        return "no tokenizer data is among the files (%s)" % ", ".join(TOKENIZER_DATA)
    if not any(name.endswith(WEIGHT_ENDINGS) for name in names):
        return "no weights are among the files"
    for name, checksum in names.items():
        shard = SHARD.fullmatch(name)
        if shard is not None and shard[1] + shard[2] + ".index.json" not in names:
            return "sharded weights are listed without their index"
        path = PurePosixPath(name)
        if path.is_absolute() or ".." in path.parts or name != str(path) or name == MARKER:
            return "a path among the files is unsafe"
        if not isinstance(checksum, str) or SHA256.fullmatch(checksum) is None:
            return "a checksum is no lowercase SHA-256"
    return None


def files_below(directory):
    """(the files below a directory, what else is below it that is no directory: links and other things), each as
    sorted paths with `/` between their parts."""
    files, other = [], []
    for root, directories, names in os.walk(directory):
        for name in directories + names:
            path = os.path.join(root, name)
            relative = os.path.relpath(path, directory).replace(os.sep, "/")
            if os.path.islink(path) or not (os.path.isdir(path) or os.path.isfile(path)):
                other.append(relative)
            elif os.path.isfile(path):
                files.append(relative)
    return sorted(files), sorted(other)


def artifact_differences(directory, spec):
    """How a weights directory differs from what the launcher's `verify` requires of it for the list `spec`, as
    sorted (path, what) pairs; none for a directory the launcher serves. Required: the directory is no link and
    holds none; `.complete.json` is the list; every listed file is there with its SHA-256; a weight index names only
    listed shards; no other file."""
    if os.path.islink(directory) or not os.path.isdir(directory):
        return [("", "a link or no directory")]
    files, other = files_below(directory)
    out = [(path, "a link or no regular file") for path in other]
    try:
        marked = MARKER in files and store.read_json(os.path.join(directory, MARKER)) == spec
    except ValueError:
        marked = False
    if not marked:
        out.append((MARKER, "missing or another list"))
    for path, checksum in spec["files"].items():
        if path not in files:
            out.append((path, "missing"))
        elif student_deliver.sha256_of(os.path.join(directory, path)) != checksum:
            out.append((path, "other content"))
        elif path.endswith(INDEX_ENDINGS):
            try:
                shards = store.read_json(os.path.join(directory, path))["weight_map"]
                indexed = bool(shards) and set(shards.values()) <= set(spec["files"])
            except (ValueError, KeyError, TypeError, AttributeError):
                indexed = False
            if not indexed:
                out.append((path, "a weight index that names no shard or a shard the list does not hold"))
    out.extend((path, "not in the list") for path in files if path not in spec["files"] and path != MARKER)
    return sorted(out)


def copied(source, target):
    """Copies one file and returns the SHA-256 of the bytes that were read and written."""
    digest = hashlib.sha256()
    with open(source, "rb") as reader, open(target, "wb") as writer:
        while True:
            block = reader.read(BLOCK)
            if not block:
                break
            digest.update(block)
            writer.write(block)
        writer.flush()
        os.fsync(writer.fileno())
    return digest.hexdigest()


def provisioned(delivered, spec, weights_root):
    """Makes <weights-root>/<identity of the list> of the delivered directory and returns (the directory, whether
    it was made now). Every file is hashed while it is copied, into a directory beside the final one; the copy is
    read back and must be what the launcher's `verify` requires; then it gets its name. A directory that is there is
    taken if it is that already and refused if it differs."""
    final = os.path.join(weights_root, spec_identity(spec))
    if os.path.lexists(final):
        differences = artifact_differences(final, spec)
        if differences:
            raise SystemExit("refused: %s is there and is not this list's directory: %d differences, the first: %s %s" % (final, len(differences), *differences[0]))
        return final, False
    os.makedirs(weights_root, exist_ok=True)
    staging = "%s.tmp-%d" % (final, os.getpid())
    os.mkdir(staging)
    try:
        for path, checksum in spec["files"].items():
            target = os.path.join(staging, *path.split("/"))
            os.makedirs(os.path.dirname(target), exist_ok=True)
            if copied(os.path.join(delivered, *path.split("/")), target) != checksum:
                raise SystemExit("refused: %s of the delivered directory is not the file its record lists (another SHA-256); nothing is provisioned" % path)
        with open(os.path.join(staging, MARKER), "w", encoding="ascii") as handle:
            handle.write(json.dumps(spec, sort_keys=True))
            handle.flush()
            os.fsync(handle.fileno())
        differences = artifact_differences(staging, spec)
        if differences:
            raise SystemExit("refused: the copy does not read back as the record's files: %d differences, the first: %s %s" % (len(differences), *differences[0]))
        os.rename(staging, final)
    finally:
        if os.path.isdir(staging):
            shutil.rmtree(staging)
    return final, True


def about_path(out):
    """The file beside the list of weights that says what the list's made members are."""
    return (out[:-len(".json")] if out.endswith(".json") else out) + ".about.json"


def provision(arguments):
    record = store.required_json(arguments.record)
    recorded = {path: entry["sha256"] for path, entry in record["files"].items()}
    if student_data.files_identity(recorded) != record["identity"]:
        raise SystemExit("refused: the record's identity is not that of the files it lists")
    spec = check_spec(record)
    refusal = spec_refusal(spec)
    if refusal is not None:
        raise SystemExit("refused: the launcher takes no such list of weights: %s" % refusal)
    files, other = files_below(arguments.delivered)
    if other or files != sorted(recorded):
        raise SystemExit("refused: the delivered directory does not hold the record's files and nothing else: %d missing, %d not in the record, %d links or other things"
                         % (len(set(recorded) - set(files)), len(set(files) - set(recorded)), len(other)))
    directory, made = provisioned(arguments.delivered, spec, arguments.weights_root)
    size = sum(os.path.getsize(os.path.join(directory, *path.split("/"))) for path in spec["files"])
    summary = {"identity": spec_identity(spec), "directory": directory, "files": len(spec["files"]), "bytes": size, "copiedNow": made,
               "repository": spec["repository"], "revision": spec["revision"], "madeForTheCheck": MADE_FOR_THE_CHECK,
               "deliveredIdentity": record["identity"], "delivered": arguments.delivered, "record": arguments.record}
    store.write_json(arguments.out, spec)
    store.write_json(about_path(arguments.out), summary)
    print(json.dumps(summary))


# --- harness ----------------------------------------------------------------------------------------------------

def harness(arguments):
    entries, digest = read_list(arguments.texts)
    if not os.path.isdir(os.path.dirname(os.path.abspath(arguments.out))):
        raise SystemExit("refused: the directory of %s is not there" % arguments.out)
    if os.environ.get("CUDA_VISIBLE_DEVICES", "") in ("", "0") or "," in os.environ["CUDA_VISIBLE_DEVICES"]:
        raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name one GPU of 1 to 7")
    # The model libraries are imported here, so that the other commands run without them.
    import torch
    import embed
    # The cuDNN attention backend fails on this host's driver (embed.py); the default implementation is exact as well.
    torch.backends.cuda.enable_cudnn_sdp(False)
    encoder = embed.Encoder(arguments.model_path, FAMILY)
    agreement = encoder.self_check()
    if agreement < embed.SELF_CHECK_MIN_COSINE:
        raise SystemExit("refused: this path and sentence-transformers disagree")
    out = {"model_path": arguments.model_path, "family": FAMILY, "self_check_cosine": agreement, "sha256OfTheList": digest, "texts": len(entries), "width": encoder.width}
    for form in FORMS:
        out[form] = encoder.encode([embed.PROMPTS[(FAMILY, form)] + entry["text"] for entry in entries]).tolist()
    out["tokens"] = [len(ids) for ids in encoder.tokenizer([embed.PROMPTS[(FAMILY, "document")] + entry["text"] for entry in entries], add_special_tokens=True)["input_ids"]]
    out["longest_tokens"] = encoder.longest
    written(arguments.out, json.dumps(out))
    print(json.dumps({name: value for name, value in out.items() if name not in FORMS + ("tokens",)}
                     | {"vectors": {form: len(out[form]) for form in FORMS}, "moreThan%dTokens" % TRAINER_TOKENS: sum(1 for count in out["tokens"] if count > TRAINER_TOKENS)}))


# --- served: the files of a start -------------------------------------------------------------------------------

def manifest_document(spec, width):
    """The manifest (embedding-manifest-v1) of the start for one width.

    768: the deployed shape, the native dimensions, not sent. 256 and 128: the width as `dimensions`, `sendDimensions`
    true, under `nativeDimensions` 768 (amendment A10: "a manifest that sends 256 dimensions and a second start for
    128"; unit U2's start `sent-256`). What makes the server cut is that the dimensions are fewer than the native
    ones: the launcher then gives vLLM `--pooler-config {"dimensions": N}`, by which every answer that names no
    width is cut to N components and normalised, and declares N as the model's one Matryoshka width under an
    embedding size of 768, by which vLLM answers a request for N and refuses one for another width
    (model-runtime.py, dimension_settings and manifest_launch). A manifest that called N the native width would have
    nothing cut. What `sendDimensions` adds is the client's part: every request names `dimensions: N`, as a service
    does under such a manifest, and the launcher's `ready` asks once with them and once without and requires N
    components both times. The Matryoshka widths of the details hold N, which the manifest's reader requires of
    dimensions that are not the native ones.

    `details.weights` is the launcher's identity of the list, which the launcher requires, and `model` the name vLLM
    serves. Model, revision and the details' name say that this is the check's."""
    revision = spec["revision"] + ":%s:text-only:%d:%s:%d:serving-check" % (DTYPE, SERVER_TOKENS, POOLING, NATIVE_DIMENSIONS)
    return {"format": "embedding-manifest-v1", "model": SERVED_MODEL, "revision": revision, "dimensions": width, "sendDimensions": width < NATIVE_DIMENSIONS,
            "queryPrefix": QUERY_PREFIX, "documentPrefix": DOCUMENT_PREFIX, "normalization": "cosine",
            "details": {"name": "EmbeddingGemma 2, the student's delivered directory, under an identity made for the serving check", "weights": spec_identity(spec),
                        "runtime": "the runtime the serving check was started with", "dtype": DTYPE, "pooling": POOLING, "maxInputTokens": SERVER_TOKENS,
                        "nativeDimensions": NATIVE_DIMENSIONS, "matryoshka": list(MATRYOSHKA)}}


def space_id(document):
    """The id of a manifest's embedding space, which the server stamps on its answers. Computed here, not by the
    module the server loads."""
    return hashlib.sha256(json.dumps([SPACE_VERSION] + [document[name] for name in SPACE_MEMBERS], ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()


def vllm_configuration(model, port):
    """vLLM's configuration of a start, as unit U2's run wrote it (JSON, which is YAML: vLLM takes a configuration
    file by its name's ending). The overrides and the widths are not here: the launcher alone sets them."""
    return {"served-model-name": model, "host": "127.0.0.1", "port": port, "runner": "pooling", "dtype": DTYPE, "max-model-len": SERVER_TOKENS,
            "gpu-memory-utilization": GPU_MEMORY_SHARE, "enforce-eager": True}


def launcher_configuration(weights_root, spec, runtime, directory, middleware, model, port):
    """The launcher's configuration of a start, as unit U2's run wrote it: what `serve` and `ready` read."""
    return {"root": weights_root, "weights": spec, "executable": runtime, "vllmConfig": os.path.join(directory, "vllm.yaml"),
            "manifest": {"document": os.path.join(directory, "manifest.json"), "middleware": middleware, "hfOverrides": TEXT_ONLY},
            "url": "http://127.0.0.1:%d" % port, "model": model, "readyTimeout": READY_SECONDS}


def server_environment(path, gpu, driver_lib, cache, temporary, credentials):
    """The server's whole environment: that of unit U2's run, and added to it CUDA_DEVICE_ORDER, so that the number
    names the GPU that memory_of reads (as chronicle/scripts/compare-embedding-runtimes.py does). The packaged
    runtime's program sets HF_HUB_OFFLINE, TRANSFORMERS_OFFLINE, VLLM_NO_USAGE_STATS and DO_NOT_TRACK itself
    (nix/pkg/chronicle/embedding-runtime.nix): a local directory under a made name is asked of no hub and reported to
    nobody, and what is served is the directory alone. No key is here: the launcher reads the key's file from the
    credentials directory."""
    return {"PATH": path, "CUDA_DEVICE_ORDER": "PCI_BUS_ID", "CUDA_VISIBLE_DEVICES": str(gpu), "VLLM_TARGET_DEVICE": "cuda", "CHRONICLE_NVIDIA_DRIVER_LIB": driver_lib,
            "LD_LIBRARY_PATH": "", "HOME": cache, "XDG_CACHE_HOME": cache, "HF_HOME": os.path.join(cache, "hf"), "VLLM_CACHE_ROOT": os.path.join(cache, "vllm"),
            "TRITON_CACHE_DIR": os.path.join(cache, "triton"), "CUDA_CACHE_PATH": os.path.join(cache, "cuda"), "TMPDIR": temporary,
            "HF_HUB_DISABLE_IMPLICIT_TOKEN": "1", "HF_HUB_DISABLE_TELEMETRY": "1", "CREDENTIALS_DIRECTORY": credentials, "PYTHONDONTWRITEBYTECODE": "1"}


def request_body(document, inputs):
    """The body of one embedding request as a service sends it under a manifest: the served model, the inputs with
    their prefix already before them, floats, and `dimensions` exactly when the manifest sends them."""
    body = {"model": document["model"], "input": inputs, "encoding_format": "float"}
    if document["sendDimensions"]:
        body["dimensions"] = document["dimensions"]
    return body


def requests_of(entries):
    """The requests of a start, in their order, as (kind, form, places of the list): the 303 texts first, under the
    query prefix and then under the document prefix, TEXTS_PER_REQUEST to a request in the list's order, which are
    the requests of unit U2's measurement; then the long texts and then the texts with a placeholder, in requests
    of their own, so that a refusal of one of them takes none of the 303 with it."""
    out = []
    for kind in KINDS:
        places = [place for place, entry in enumerate(entries) if entry["kind"] == kind]
        out.extend((kind, form, places[first:first + TEXTS_PER_REQUEST]) for form in FORMS for first in range(0, len(places), TEXTS_PER_REQUEST))
    return out


def memory_of(answer, gpu):
    """The memory in use, in MiB, on the GPU that nvidia-smi shows under the index `gpu`, of its answer to
    MEMORY_QUERY. The server is given the same number as its one visible device with CUDA_DEVICE_ORDER=PCI_BUS_ID,
    under which CUDA numbers the GPUs by their PCI bus ids. nvidia-smi's index is not promised to be that order: it
    is required of every answer, so that the GPU that is read is the GPU the server is started on."""
    rows = [[field.strip() for field in line.split(",")] for line in answer.strip().splitlines()]
    by_bus = sorted(rows, key=lambda row: [int(part, 16) for part in re.split("[:.]", row[1])])
    if [int(row[0]) for row in by_bus] != list(range(len(rows))):
        raise SystemExit("refused: nvidia-smi does not number this host's GPUs in the order of their PCI bus ids, the order in which the server is given its GPU")
    if not 0 <= gpu < len(rows):
        raise SystemExit("refused: nvidia-smi shows no GPU of index %d" % gpu)
    return int(by_bus[gpu][2])


# --- served: the start ------------------------------------------------------------------------------------------

def memory_used(gpu):
    return memory_of(subprocess.run(MEMORY_QUERY, check=True, capture_output=True, text=True).stdout, gpu)


def listening(port):
    with socket.socket() as probe:
        return probe.connect_ex(("127.0.0.1", port)) == 0


def written(path, text):
    """Writes a file and waits until it reads back as written: on the scratch file system a file just written can
    read back empty for a moment. The files of a start are written so, which the launcher reads at once, and the
    vectors, which cost a GPU's time."""
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text)
    deadline = time.monotonic() + WRITTEN_SECONDS
    while True:
        with open(path, encoding="utf-8") as handle:
            if handle.read() == text:
                return path
        if time.monotonic() > deadline:
            raise SystemExit("refused: %s does not read back as written" % os.path.basename(path))
        time.sleep(1)


def call(url, method, path, key, body):
    """(status, the answer's X-Embedding-Space headers, its body) of one request with the key, whatever the status;
    (None, None, b"") when no answer came within REQUEST_SECONDS or the connection ended without one. No proxy."""
    headers = {"Authorization": "Bearer " + key, **({"Content-Type": "application/json"} if body is not None else {})}
    request = urllib.request.Request(url + path, data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=REQUEST_SECONDS) as response:
            return response.status, response.headers.get_all(SPACE_HEADER), response.read()
    except urllib.error.HTTPError as error:
        with error:
            return error.code, error.headers.get_all(SPACE_HEADER), error.read()
    except (OSError, http.client.HTTPException):
        return None, None, b""


def finite(value):
    try:
        return type(value) in (int, float) and math.isfinite(value)
    except OverflowError:
        return False


def message_of(answer):
    """The server's own words for a refusal, cut short; kept in the start's file and never printed."""
    try:
        return str(json.loads(answer)["error"]["message"])[:MESSAGE_CHARACTERS]
    except (ValueError, KeyError, TypeError):
        return None


def version_of(answer):
    """What the server's `GET /version` names, or None."""
    try:
        return json.loads(answer)["version"]
    except (ValueError, KeyError, TypeError):
        return None


def vectors_of(answer, count, dimensions):
    """The vectors of an answer 200 in the order of its inputs, or None unless it holds `count` vectors of
    `dimensions` finite numbers."""
    try:
        found = [entry["embedding"] for entry in sorted(json.loads(answer)["data"], key=lambda entry: entry["index"])]
    except (ValueError, KeyError, TypeError):
        return None
    if len(found) != count or any(not isinstance(vector, list) or len(vector) != dimensions or not all(finite(value) for value in vector) for vector in found):
        return None
    return found


class NoAnswer(Exception):
    """A request got no answer: the server is gone or does not answer in time, and no further request is made."""


def embedded(url, key, document, entries):
    """The texts as a service sends them (requests_of, request_body). Returns {"query": [...], "document": [...]}
    with a vector for every place of the list or None for a text that got none, and the account of the requests:
    how many were made, the stamps of the answers 200 with how many answers carried each, and the texts that stayed
    refused, each with the status and the server's words. A request of several texts that is not answered with
    their vectors is asked again text by text: one text beyond the server's limit then costs only itself."""
    found = {form: [None] * len(entries) for form in FORMS}
    account = {"requests": 0, "stamps": {}, "refused": [], "noAnswer": False}

    def ask(kind, form, places):
        prefix = document["queryPrefix" if form == "query" else "documentPrefix"]
        status, stamps, body = call(url, "POST", EMBEDDINGS_PATH, key, request_body(document, [prefix + entries[place]["text"] for place in places]))
        account["requests"] += 1
        if status is None:
            raise NoAnswer()
        vectors = vectors_of(body, len(places), document["dimensions"]) if status == 200 else None
        if status == 200:
            stamp = ",".join(stamps) if stamps else "none"
            account["stamps"][stamp] = account["stamps"].get(stamp, 0) + 1
        if vectors is not None:
            for place, vector in zip(places, vectors):
                found[form][place] = vector
        elif len(places) > 1:
            for place in places:
                ask(kind, form, [place])
        else:
            said = message_of(body) if status != 200 else "an answer 200 that does not hold one vector of the manifest's dimensions, of finite numbers"
            account["refused"].append({"kind": kind, "form": form, "place": places[0], "status": status, "message": said})

    try:
        for kind, form, places in requests_of(entries):
            ask(kind, form, places)
    except NoAnswer:
        account["noAnswer"] = True
    return found, account


def stopped(server, gpu, port):
    """Stops the server: SIGTERM to its process group (it was started in a session of its own), STOP_SECONDS, then
    SIGKILL; then up to RELEASE_SECONDS for the GPU's memory to return to 0. The stop is not interrupted by a
    signal. A server that has ended by itself is not signalled: its group's number may be another's by then."""
    for number in ENDING_SIGNALS + (signal.SIGINT,):
        signal.signal(number, signal.SIG_IGN)
    if server.poll() is None:
        os.killpg(server.pid, signal.SIGTERM)
    try:
        server.wait(STOP_SECONDS)
        killed = False
    except subprocess.TimeoutExpired:
        os.killpg(server.pid, signal.SIGKILL)
        server.wait()
        killed = True
    deadline = time.monotonic() + RELEASE_SECONDS
    while memory_used(gpu) != 0 and time.monotonic() < deadline:
        time.sleep(2)
    return {"killed": killed, "exit": server.returncode, "memoryMiB": memory_used(gpu), "portAnswers": listening(port)}


def ended_by_signal(number, frame):
    raise SystemExit("ended by signal %d: the server is stopped and its key removed on the way out" % number)


def start_files(arguments, spec, document, directory):
    """Writes the manifest, vLLM's configuration and the launcher's configuration of a start into its directory and
    returns the path of the last, which `serve` and `ready` are given."""
    written(os.path.join(directory, "manifest.json"), json.dumps(document, indent=1))
    written(os.path.join(directory, "vllm.yaml"), json.dumps(vllm_configuration(document["model"], arguments.port)))
    weights_root, runtime, middleware = (os.path.abspath(path) for path in (arguments.weights_root, arguments.runtime, arguments.middleware))
    launched = launcher_configuration(weights_root, spec, runtime, directory, middleware, document["model"], arguments.port)
    return written(os.path.join(directory, "runtime.json"), json.dumps(launched))


def one_start(arguments, spec, entries, directory):
    """One start of the server for the width, its requests and its stop. Returns (the record of the start, the
    manifest it was started with); the record's `vectors` are None when the server did not become ready. The key is
    made here, kept in a file of mode 0600 and removed on every way out by return or exception; nothing of it is
    printed or recorded. The server is stopped on every such way out."""
    document = manifest_document(spec, arguments.width)
    url = "http://127.0.0.1:%d" % arguments.port
    record = {"manifestId": space_id(document), "vectors": None}
    credentials, cache = os.path.join(directory, "credentials"), os.path.join(os.path.dirname(directory), "cache")
    os.mkdir(credentials, 0o700)
    os.makedirs(cache, exist_ok=True)
    key_file = os.path.join(credentials, "api-key")
    os.close(os.open(key_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
    server = ready = None
    try:
        key = secrets.token_urlsafe(32)
        written(key_file, key)
        configuration = start_files(arguments, spec, document, directory)
        launcher = [sys.executable, os.path.abspath(arguments.launcher)]
        environment = server_environment(os.environ["PATH"], arguments.gpu, os.path.abspath(arguments.driver_lib), cache, arguments.temporary, credentials)
        asking = {"PATH": os.environ["PATH"], "CREDENTIALS_DIRECTORY": credentials, "PYTHONDONTWRITEBYTECODE": "1"}
        if memory_used(arguments.gpu) != 0 or listening(arguments.port):
            raise SystemExit("refused: GPU %d or port %d was taken: nothing is started" % (arguments.gpu, arguments.port))
        started = time.monotonic()
        with open(os.path.join(directory, "server.log"), "wb") as log:
            server = subprocess.Popen(launcher + ["serve", configuration], env=environment, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        ready = subprocess.Popen(launcher + ["ready", configuration], env=asking, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        while ready.poll() is None and server.poll() is None:
            time.sleep(READY_POLL_SECONDS)
        if ready.poll() is None:
            ready.kill()
        _, errors = ready.communicate()
        record["ready"] = {"exit": ready.returncode, "line": errors.strip(), "seconds": round(time.monotonic() - started), "serverExit": server.poll()}
        print(json.dumps({"ready": record["ready"], "gpu": arguments.gpu, "log": os.path.join(directory, "server.log")}), flush=True)
        if ready.returncode == 0 and server.poll() is None:
            status, _, body = call(url, "GET", "/version", key, None)
            record["runtimeVersion"] = version_of(body) if status == 200 else None
            status, _, body = call(url, "GET", MANIFEST_PATH, key, None)
            record["manifestServedAsWritten"] = status == 200 and body == json.dumps(document, indent=1).encode()
            asked = time.monotonic()
            vectors, account = embedded(url, key, document, entries)
            record.update({"vectors": vectors, **account, "requestSeconds": round(time.monotonic() - asked)})
    finally:
        try:
            if ready is not None and ready.poll() is None:
                ready.kill()
                ready.wait()
            if server is not None:
                record["stopped"] = stopped(server, arguments.gpu, arguments.port)
        finally:
            os.unlink(key_file)
    return record, document


def served(arguments):
    for path, said in ((arguments.launcher, "--launcher"), (arguments.middleware, "--middleware"), (arguments.runtime, "--runtime"), (arguments.spec, "--spec")):
        if not os.path.isfile(path):
            raise SystemExit("refused: %s names no file" % said)
    if not os.path.isdir(arguments.work):
        raise SystemExit("refused: --work must be a directory: the start's files, its log and the server's caches go there")
    if not os.path.isabs(arguments.temporary) or not os.path.isdir(arguments.temporary) or len(arguments.temporary) > TEMPORARY_PATH_CHARACTERS:
        raise SystemExit("refused: --temporary must be a directory with an absolute path of at most %d characters: vLLM binds a socket in it" % TEMPORARY_PATH_CHARACTERS)
    if not all(os.path.exists(os.path.join(arguments.driver_lib, name)) for name in DRIVERS) or os.path.exists(os.path.join(arguments.driver_lib, SYSTEM_LIBRARY)):
        raise SystemExit("refused: --driver-lib must hold the host's driver libraries %s and nothing of the system's (no %s): the packaged runtime requires it"
                         % (", ".join(DRIVERS), SYSTEM_LIBRARY))
    if os.path.lexists(arguments.out) or not os.path.isdir(os.path.dirname(os.path.abspath(arguments.out))):
        raise SystemExit("refused: %s is there (the vectors of a start are not written over), or its directory is not" % arguments.out)
    spec = store.required_json(arguments.spec)
    refusal = spec_refusal(spec)
    if refusal is not None:
        raise SystemExit("refused: the launcher takes no such list of weights: %s" % refusal)
    if not os.path.isdir(os.path.join(arguments.weights_root, spec_identity(spec))):
        raise SystemExit("refused: the weights root holds no directory of this list (provision makes it)")
    entries, digest = read_list(arguments.texts)
    used = memory_used(arguments.gpu)
    if used != 0 or listening(arguments.port):
        raise SystemExit("refused: nothing is started: GPU %d shows %d MiB in use, or port %d answers" % (arguments.gpu, used, arguments.port))
    for number in ENDING_SIGNALS:
        signal.signal(number, ended_by_signal)
    began_at, began = time.gmtime(), time.monotonic()
    directory = os.path.join(os.path.abspath(arguments.work), "start-%d-%s" % (arguments.width, time.strftime("%Y%m%dT%H%M%SZ", began_at)))
    os.mkdir(directory)
    record, document = one_start(arguments, spec, entries, directory)
    vectors = record.pop("vectors")
    given = [vector for form in FORMS for vector in vectors[form] if vector is not None] if vectors is not None else []
    norms = [norm(vector) for vector in given]
    record.update({"width": arguments.width, "dimensionsSent": document["sendDimensions"], "manifest": document, "sha256OfTheList": digest, "texts": len(entries),
                   "vectorsGiven": len(given), "norms": [min(norms), max(norms)] if norms else None,
                   "launcher": os.path.abspath(arguments.launcher), "middleware": os.path.abspath(arguments.middleware), "runtime": os.path.abspath(arguments.runtime),
                   "weights": {"root": os.path.abspath(arguments.weights_root), "identity": spec_identity(spec), "repository": spec["repository"], "revision": spec["revision"]},
                   "gpu": arguments.gpu, "port": arguments.port, "directory": directory, "beganAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", began_at),
                   "seconds": round(time.monotonic() - began)})
    # Whole: the server became ready, every text has its two vectors, every answer carried the manifest's id as its
    # one stamp, and the server ended on the first signal with its GPU's memory and its port free afterwards.
    record["whole"] = (vectors is not None and len(given) == len(FORMS) * len(entries) and set(record["stamps"]) == {record["manifestId"]}
                       and not record["stopped"]["killed"] and record["stopped"]["memoryMiB"] == 0 and not record["stopped"]["portAnswers"])
    written(arguments.out, json.dumps({**record, **(vectors if vectors is not None else {form: None for form in FORMS})}))
    shown = {name: value for name, value in record.items() if name not in ("manifest", "refused")}
    print(json.dumps({**shown, "refused": len(record["refused"]) if "refused" in record else None, "out": arguments.out}))
    if not record["whole"]:
        raise SystemExit("the start is not whole (see the line above and %s): what there is was written to %s" % (os.path.join(directory, "server.log"), arguments.out))


# --- compare ----------------------------------------------------------------------------------------------------

def dot(left, right):
    return math.fsum(map(operator.mul, left, right))


def norm(vector):
    return math.sqrt(math.fsum(value * value for value in vector))


def unit(vector):
    length = norm(vector)
    return [value / length for value in vector]


def cut(vector, width):
    """An arm of the harness (rank.py): the first `width` components of the full vector, normalised."""
    return unit(vector[:width])


def percentile(values, hundredth):
    """A percentile as the unit's controls report it (numpy's default): between the two nearest ranks, linearly."""
    ordered = sorted(values)
    position = (len(ordered) - 1) * hundredth / 100.0
    below = math.floor(position)
    above = min(below + 1, len(ordered) - 1)
    return ordered[below] + (ordered[above] - ordered[below]) * (position - below)


def nearest(queries, documents):
    """Each query's NEAREST documents by cosine (of unit vectors, in double precision), as places among the
    documents; equal cosines in the order of the documents' places."""
    out = []
    for query in queries:
        row = [dot(query, document) for document in documents]
        out.append(sorted(range(len(row)), key=lambda place: -row[place])[:NEAREST])
    return out


def rankings(first, second):
    """Two lists of the queries' nearest documents, compared: counts over the queries, under the names of the
    record's comparison."""
    shared = [len(set(a) & set(b)) for a, b in zip(first, second)]
    pairs = list(zip(first, second))
    return {"tenNearestTheSameSet": sum(1 for a, b in pairs if set(a) == set(b)), "tenNearestTheSameOrder": sum(1 for a, b in pairs if a == b),
            "theNearestTheSame": sum(1 for a, b in pairs if a[0] == b[0]), "meanSharedOfTheTenNearest": sum(shared) / len(shared), "fewestSharedOfTheTenNearest": min(shared)}


def answered(served_vectors, places):
    """The places of `places` whose text the server gave both of its vectors."""
    return [place for place in places if all(served_vectors[form][place] is not None for form in FORMS)]


def figures(harness_vectors, served_vectors, places, width):
    """The figures of one width over the texts at `places` of the list. `harness_vectors` and `served_vectors`:
    {"query": [...], "document": [...]} by the list's places, the harness's at its full width, the server's at
    `width` with None for a text it refused. A refused text is left out and counted. The harness's vector of a text
    at the width is its first `width` components, normalised; the server's is taken as it came for the difference
    of a component and for its norm."""
    taken = answered(served_vectors, places)
    out = {"texts": len(places), "answered": len(taken)}
    if not taken:
        return out
    pairs = [(cut(harness_vectors[form][place], width), served_vectors[form][place]) for form in FORMS for place in taken]
    cosines = [dot(own, unit(came)) for own, came in pairs]
    norms = [norm(came) for _, came in pairs]
    out.update({"vectors": len(pairs), "dimensions": width, "largestAbsoluteDifferenceOfAComponent": max(abs(x - y) for own, came in pairs for x, y in zip(own, came)),
                "smallestCosineOfOneText": min(cosines), "firstPercentileOfTheCosineOfOneText": percentile(cosines, 1), "medianCosineOfOneText": percentile(cosines, 50),
                "servedNorms": [min(norms), max(norms)]})
    return out


def ranking_figures(harness_vectors, served_vectors, places, width):
    """For the texts at `places` that the server answered, each a query and a document: for how many queries the ten
    nearest documents are the same as by the harness's own vectors: with the server's own query and document
    vectors, and ("mixed") with the served query vectors against the harness's document vectors, which is what a
    service's query meets in an index of the harness's vectors."""
    taken = answered(served_vectors, places)
    if not taken:
        return {}
    own = {form: [cut(harness_vectors[form][place], width) for place in taken] for form in FORMS}
    theirs = {form: [unit(served_vectors[form][place]) for place in taken] for form in FORMS}
    first = nearest(own["query"], own["document"])
    return {"queries": len(taken), **rankings(first, nearest(theirs["query"], theirs["document"])), "mixed": rankings(first, nearest(theirs["query"], own["document"]))}


def each_text(harness_vectors, served_vectors, places, width, tokens):
    """Text by text, figures only: its number of tokens where it is known, and the cosine of its two vectors under
    each prefix (None for a vector the server did not give)."""
    out = []
    for place in places:
        line = {"tokens": tokens[place] if tokens is not None else None}
        for form in FORMS:
            came = served_vectors[form][place]
            line[form] = None if came is None else dot(cut(harness_vectors[form][place], width), unit(came))
        out.append(line)
    return out


def checked_vectors(path, found, count, digest, width, may_lack):
    """{"query": [...], "document": [...]} of a file of vectors, checked before a figure is computed from it: the
    file is of the list of this digest; for each prefix it holds as many places as the list has texts; every vector
    is `width` finite numbers that are not all zero. A place without a vector is taken only of a served file."""
    if not isinstance(found, dict) or found.get("sha256OfTheList") != digest:
        raise SystemExit("refused: %s is of another list of texts" % path)
    out = {}
    for form in FORMS:
        rows = found.get(form)
        if not isinstance(rows, list) or len(rows) != count:
            raise SystemExit("refused: %s does not hold a place for each of the %d texts under the %s prefix" % (path, count, form))
        for row in rows:
            if row is None and may_lack:
                continue
            if not isinstance(row, list) or len(row) != width or not all(finite(value) for value in row) or not any(row):
                raise SystemExit("refused: %s holds, under the %s prefix, something that is no vector of %d finite numbers, or a vector of zeros" % (path, form, width))
        out[form] = rows
    return out


def compare(arguments):
    entries, digest = read_list(arguments.texts)
    places = {kind: [place for place, entry in enumerate(entries) if entry["kind"] == kind] for kind in KINDS}
    found = store.required_json(arguments.harness)
    harness_vectors = checked_vectors(arguments.harness, found, len(entries), digest, NATIVE_DIMENSIONS, False)
    # The tokens are the harness's where it counted them (the delivered directory's own tokenizer), else the list's.
    tokens, tokens_from = None, None
    if isinstance(found.get("tokens"), list) and len(found["tokens"]) == len(entries):
        tokens, tokens_from = found["tokens"], "harness"
    elif entries and all("tokens" in entry for entry in entries):
        tokens, tokens_from = [entry["tokens"] for entry in entries], "texts"
    over = {kind: sum(1 for place in places[kind] if tokens[place] > TRAINER_TOKENS) if tokens is not None else None for kind in KINDS}
    out = {"sha256OfTheList": digest, "texts": {kind: len(places[kind]) for kind in KINDS}, "tokensFrom": tokens_from, "textsOfMoreThan%dTokens" % TRAINER_TOKENS: over,
           "harness": {name: found.get(name) for name in ("model_path", "self_check_cosine", "longest_tokens")}, "widths": {}}
    for path in arguments.served:
        start = store.required_json(path)
        width = start.get("width")
        if width not in CHECK_WIDTHS or str(width) in out["widths"]:
            raise SystemExit("refused: %s is of no width of the check, or of a width that was given already" % path)
        if not isinstance(start.get("query"), list):
            raise SystemExit("refused: %s holds no vectors: its server did not become ready" % path)
        served_vectors = checked_vectors(path, start, len(entries), digest, width, True)
        of_width = {name: start.get(name) for name in ("dimensionsSent", "manifestId", "stamps", "runtime", "runtimeVersion", "launcher", "whole")}
        of_width["refused"] = len(start["refused"]) if isinstance(start.get("refused"), list) else None
        of_width["303"] = {**figures(harness_vectors, served_vectors, places["303"], width), **ranking_figures(harness_vectors, served_vectors, places["303"], width)}
        for kind in ("long", "placeholder"):
            of_width[kind] = {**figures(harness_vectors, served_vectors, places[kind], width), "textsOfMoreThan%dTokens" % TRAINER_TOKENS: over[kind],
                              "each": each_text(harness_vectors, served_vectors, places[kind], width, tokens)}
        out["widths"][str(width)] = of_width
    store.write_json(arguments.out, out)
    print(json.dumps(out, indent=1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("texts")
    one.add_argument("--repository", required=True, help="a checkout of this repository; only its objects are read")
    one.add_argument("--commit", required=True, help="the commit whose Markdown the texts are taken from, as 40 hexadecimal digits")
    one.add_argument("--tokenizer-dir", required=True, help='a tokenizer\'s directory, for the texts\' token counts (needs transformers), or "none"')
    one.add_argument("--out", required=True)
    two = commands.add_parser("provision")
    two.add_argument("--delivered", required=True, help="the delivered directory")
    two.add_argument("--record", required=True, help="its record, delivered.json")
    two.add_argument("--weights-root", required=True, help="the launcher's root of verified weights")
    two.add_argument("--out", required=True, help="the list of weights (repository, revision, files); what its made members are is written beside it")
    three = commands.add_parser("harness")
    three.add_argument("--model-path", required=True, help="the delivered directory")
    three.add_argument("--texts", required=True)
    three.add_argument("--out", required=True)
    four = commands.add_parser("served")
    four.add_argument("--launcher", required=True, help="nix/pkg/chronicle/model-runtime.py of the campaign's line (the launcher with unit U2's correction)")
    four.add_argument("--middleware", required=True, help="nix/pkg/chronicle/embedding_manifest.py beside it")
    four.add_argument("--runtime", required=True, help="the packaged runtime's program, bin/chronicle-embedding-runtime")
    four.add_argument("--weights-root", required=True)
    four.add_argument("--spec", required=True, help="the list of weights `provision` wrote")
    four.add_argument("--width", required=True, type=int, choices=CHECK_WIDTHS)
    four.add_argument("--gpu", required=True, type=int, choices=range(1, 8), help="the GPU's index as nvidia-smi shows it; never 0")
    four.add_argument("--port", required=True, type=int)
    four.add_argument("--work", required=True, help="a scratch directory: the start's files and log, the server's caches")
    four.add_argument("--driver-lib", required=True, help="a directory that holds the host's NVIDIA driver libraries and nothing else")
    four.add_argument("--temporary", required=True, help="a directory with a path of at most %d characters" % TEMPORARY_PATH_CHARACTERS)
    four.add_argument("--texts", required=True)
    four.add_argument("--out", required=True)
    five = commands.add_parser("compare")
    five.add_argument("--harness", required=True)
    five.add_argument("--served", required=True, action="append", help="the vectors of one start; once for each width")
    five.add_argument("--texts", required=True)
    five.add_argument("--out", required=True)
    arguments = parser.parse_args()
    {"texts": texts, "provision": provision, "harness": harness, "served": served, "compare": compare}[arguments.command](arguments)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Embeds one table of texts of a run with one model and keeps the vectors as 2-byte floats:
<data-dir>/runs/<run>/vectors/<model>/<table>.f16.npy, one row per line of the table, in the table's order,
normalised, at the model's full width. Narrower arms are cut from these vectors at ranking time. `--store f32`
keeps 4-byte floats instead (<table>.f32.npy): what the model returned, for the comparison of the two forms.

The text goes through the model's tokenizer and its transformer, then the pooling the model's own configuration
names (mean over the tokens, or the last token) in 4-byte floats, then normalisation. The model's multimodal
processor is not used: a transcript holds strings such as an image placeholder, which the processor refuses without
an image and which a text-only server embeds as the token it is. --self-check compares this path with
sentence-transformers' own `encode` on plain sentences before anything is embedded.

Needs torch, numpy and sentence-transformers and one GPU (the one CUDA_VISIBLE_DEVICES names; never GPU 0 of this
host). Models are read from local directories, offline.

A table is a JSON-lines file whose lines hold the text as "t" (the corpora) or "text" (queries). --kind says which
prompt goes before each text: `document` or `query`; --family says whose prompts: `gemma` (production's prompts of
EmbeddingGemma 2, also for the student) or `reference` (an instruction before a query, nothing before a document).

A long table is split over processes: --shards N --shard K embeds the lines K, K+N, K+2N, … (longest first, in
blocks; after each block the vectors and the count of finished blocks are flushed, and a restarted shard continues
after them). --merge joins the shards into the table's file once all are complete.
"""

import argparse
import json
import os
import sys
import time

import numpy

import benchmark_eval
import store

BLOCK = 8192
STORED = {"f16": numpy.float16, "f32": numpy.float32}
# The most tokens (longest text of the batch times the batch's size) one forward pass holds.
BATCH_TOKENS = {"gemma": 96000, "reference": 24000}
SELF_CHECK = ["How does the indexing worker renew its lease?", "def cut(vector, width):\n    return vector[:width]",
              "error: connection refused (os error 111) while fetching the manifest", "Die Suche liefert keine Treffer mehr."]
SELF_CHECK_MIN_COSINE = 0.999
PROMPTS = {("gemma", "query"): benchmark_eval.QUERY_PROMPT, ("gemma", "document"): benchmark_eval.DOCUMENT_PROMPT,
           ("reference", "query"): benchmark_eval.REFERENCE_QUERY_PROMPT, ("reference", "document"): ""}
# Nothing is cut: the tokenizer is called without a limit. A longer text than this is refused, so that a table of
# another kind cannot ask a model for more positions than it has (a piece is at most 2,048 bytes, a chunk 8,192; a
# token covers at least one byte).
MAX_TEXT_BYTES = 8192


def table_texts(path, shard, shards):
    texts = []
    with open(path, "rb") as handle:
        for index, line in enumerate(handle):
            if index % shards == shard:
                value = json.loads(line)
                texts.append(value["t"] if "t" in value else value["text"])
    return texts, index + 1


def shard_paths(directory, table, shard, shards, form):
    stem = os.path.join(directory, "%s.shard-%d-of-%d" % (table, shard, shards))
    return stem + ".%s.npy" % form, stem + ".%s.progress.json" % form


class Encoder:
    """A sentence-transformers model's tokenizer, transformer and pooling mode, applied without its processor."""

    def __init__(self, model_path, family):
        import torch
        from sentence_transformers import SentenceTransformer
        self.torch = torch
        self.model = SentenceTransformer(model_path, device="cuda", model_kwargs={"torch_dtype": torch.bfloat16}, local_files_only=True)
        self.tokenizer = self.model[0].tokenizer
        self.transformer = self.model[0].auto_model
        self.mode = self.model[1].get_config_dict()["pooling_mode"]
        if self.mode not in ("mean", "lasttoken") or self.tokenizer.padding_side != "right":
            raise SystemExit("refused: pooling %s with padding on the %s is not implemented" % (self.mode, self.tokenizer.padding_side))
        self.width = self.model.get_embedding_dimension()
        self.budget = BATCH_TOKENS[family]
        self.longest = 0

    def encode(self, texts):
        """Normalised vectors (4-byte floats, on the CPU) of the texts, in their order. Nothing is cut."""
        torch = self.torch
        ids = self.tokenizer(texts, add_special_tokens=True)["input_ids"]
        order = sorted(range(len(texts)), key=lambda index: (-len(ids[index]), index))
        self.longest = max(self.longest, len(ids[order[0]]))
        out = torch.empty((len(texts), self.width), dtype=torch.float32)
        start = 0
        while start < len(order):
            size = max(1, self.budget // len(ids[order[start]]))
            batch = order[start:start + size]
            start += size
            padded = self.tokenizer.pad({"input_ids": [ids[index] for index in batch]}, return_tensors="pt").to("cuda")
            with torch.inference_mode():
                hidden = self.transformer(input_ids=padded["input_ids"], attention_mask=padded["attention_mask"]).last_hidden_state.float()
                mask = padded["attention_mask"]
                if self.mode == "mean":
                    weights = mask.unsqueeze(-1).float()
                    pooled = (hidden * weights).sum(dim=1) / weights.sum(dim=1)
                else:
                    pooled = hidden[torch.arange(len(batch), device="cuda"), mask.sum(dim=1) - 1]
                pooled = torch.nn.functional.normalize(pooled, dim=1)
            if not bool(torch.isfinite(pooled).all()):
                raise SystemExit("refused: the model returned a vector that is not finite")
            out[torch.tensor(batch)] = pooled.cpu()
        return out

    def self_check(self):
        """The lowest cosine between this path and sentence-transformers' encode over SELF_CHECK."""
        with self.torch.inference_mode():
            reference = self.model.encode(SELF_CHECK, convert_to_tensor=True, normalize_embeddings=True, show_progress_bar=False).float().cpu()
        reference = self.torch.nn.functional.normalize(reference, dim=1)
        return float((self.encode(SELF_CHECK) * reference).sum(dim=1).min())


def embed(arguments, directory, table_path):
    import torch
    if os.environ.get("CUDA_VISIBLE_DEVICES", "") in ("", "0") or "," in os.environ["CUDA_VISIBLE_DEVICES"]:
        raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name one GPU of 1 to 7")
    # The cuDNN attention backend fails on this host's driver; the default implementation is exact as well.
    torch.backends.cuda.enable_cudnn_sdp(False)
    started = time.monotonic()
    prompt = PROMPTS[(arguments.family, arguments.kind)]
    texts, total = table_texts(table_path, arguments.shard, arguments.shards)
    order = sorted(range(len(texts)), key=lambda index: (-len(texts[index]), index))
    if any(len(text.encode("utf-8", "surrogatepass")) > MAX_TEXT_BYTES for text in texts):
        raise SystemExit("refused: a text is longer than %d bytes" % MAX_TEXT_BYTES)
    encoder = Encoder(arguments.model_path, arguments.family)
    width = encoder.width
    agreement = encoder.self_check()
    print("self-check: lowest cosine with sentence-transformers %.6f" % agreement, flush=True)
    if agreement < SELF_CHECK_MIN_COSINE:
        raise SystemExit("refused: this path and sentence-transformers disagree")
    vectors_path, progress_path = shard_paths(directory, arguments.table, arguments.shard, arguments.shards, arguments.store)
    progress = store.read_json(progress_path) if os.path.exists(progress_path) else None
    if progress is not None and (progress["texts"], progress["width"], progress["model_path"]) != (len(texts), width, arguments.model_path):
        raise SystemExit("refused: the shard's earlier progress is of another table or model")
    if progress is None:
        vectors = numpy.lib.format.open_memmap(vectors_path, mode="w+", dtype=STORED[arguments.store], shape=(len(texts), width))
        progress = {"texts": len(texts), "table_lines": total, "width": width, "model_path": arguments.model_path, "blocks_done": 0,
                    "complete": False, "seconds": 0.0, "longest_tokens": 0, "self_check_cosine": agreement}
    else:
        vectors = numpy.lib.format.open_memmap(vectors_path, mode="r+")
    blocks = [order[start:start + BLOCK] for start in range(0, len(order), BLOCK)]
    for number, block in enumerate(blocks):
        if number < progress["blocks_done"]:
            continue
        vectors[block] = encoder.encode([prompt + texts[index] for index in block]).numpy().astype(STORED[arguments.store])
        vectors.flush()
        progress.update({"blocks_done": number + 1, "seconds": progress["seconds"] + time.monotonic() - started,
                         "longest_tokens": max(progress["longest_tokens"], encoder.longest)})
        started = time.monotonic()
        store.write_json(progress_path, progress)
        print("shard %d: block %d of %d" % (arguments.shard, number + 1, len(blocks)), flush=True)
    progress["complete"] = True
    store.write_json(progress_path, progress)


def merge(arguments, directory):
    parts = []
    for shard in range(arguments.shards):
        vectors_path, progress_path = shard_paths(directory, arguments.table, shard, arguments.shards, arguments.store)
        if not os.path.exists(progress_path) or not store.read_json(progress_path)["complete"]:
            raise SystemExit("refused: shard %d is not complete" % shard)
        parts.append((numpy.load(vectors_path, mmap_mode="r"), store.read_json(progress_path)))
    total, width = parts[0][1]["table_lines"], parts[0][1]["width"]
    if sum(len(part) for part, _ in parts) != total or any(progress["width"] != width for _, progress in parts):
        raise SystemExit("refused: the shards do not make up the table")
    path = os.path.join(directory, arguments.table + ".%s.npy" % arguments.store)
    merged = numpy.lib.format.open_memmap(path + ".tmp", mode="w+", dtype=STORED[arguments.store], shape=(total, width))
    for shard, (part, _) in enumerate(parts):
        merged[shard::arguments.shards] = part
    merged.flush()
    del merged
    os.replace(path + ".tmp", path)
    check = numpy.load(path, mmap_mode="r")
    norms = numpy.linalg.norm(numpy.asarray(check[:: max(1, total // 20000)], dtype=numpy.float32), axis=1)
    record = {"table": arguments.table, "stored_as": arguments.store, "model_path": arguments.model_path, "family": arguments.family, "kind": arguments.kind, "rows": total,
              "width": width, "shards": arguments.shards, "gpu_seconds": round(sum(progress["seconds"] for _, progress in parts), 1),
              "longest_tokens": max(progress["longest_tokens"] for _, progress in parts),
              "self_check_cosine_min": min(progress["self_check_cosine"] for _, progress in parts),
              "norm_min": float(norms.min()), "norm_max": float(norms.max()), "bytes": os.path.getsize(path)}
    if not (0.99 < record["norm_min"] and record["norm_max"] < 1.01):
        raise SystemExit("refused: merged vectors are not normalised (a shard read back wrong?)")
    store.write_json(os.path.join(directory, arguments.table + (".json" if arguments.store == "f16" else ".%s.json" % arguments.store)), record)
    for shard in range(arguments.shards):
        for stale in shard_paths(directory, arguments.table, shard, arguments.shards, arguments.store):
            os.remove(stale)
    print(json.dumps(record))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data-dir", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--model", required=True, help="the name the vectors are kept under")
    parser.add_argument("--model-path", required=True)
    parser.add_argument("--family", required=True, choices=["gemma", "reference"])
    parser.add_argument("--table", required=True, help="path of the table below the run, without .jsonl, e.g. chronicle/texts")
    parser.add_argument("--kind", required=True, choices=["document", "query"])
    parser.add_argument("--shards", required=True, type=int)
    parser.add_argument("--shard", required=True, type=int, help="the shard to embed; -1 with --merge")
    parser.add_argument("--store", required=True, choices=sorted(STORED))
    parser.add_argument("--merge", action="store_true")
    arguments = parser.parse_args()
    run = os.path.join(store.require_data_dir(arguments.data_dir), "runs", arguments.run)
    directory = os.path.join(run, "vectors", arguments.model)
    os.makedirs(os.path.dirname(os.path.join(directory, arguments.table)), mode=0o700, exist_ok=True)
    if arguments.merge:
        merge(arguments, directory)
    else:
        if not 0 <= arguments.shard < arguments.shards:
            raise SystemExit("--shard is 0 to --shards - 1")
        embed(arguments, directory, os.path.join(run, arguments.table + ".jsonl"))
    sys.exit(0)


if __name__ == "__main__":
    main()

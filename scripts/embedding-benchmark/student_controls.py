#!/usr/bin/env python3
"""The controls of the student unit's training (the plan's section 7 and amendment A9 of its section 12). Each
prints its figures and ends 1 when it fails; none loosens its threshold for the host's load.

    tokens   7.1: for a seeded sample of the corpus file's query and passage rows and its longest passages, the
             trainer's token cache against the harness's tokenization (the checkpoint's tokenizer over the
             harness's prompt and the text, with special tokens, nothing cut). Any row that differs fails.
    zero     A9 (i): every tensor of a run's saved model against the start's, bit for bit, and its other files.
    sample   draws the rows of (ii), (iii) and (iv) and writes their texts as tables under
             <student-dir>/runs/<name>/control/: (ii) 2,000 query rows, 2,000 passage rows and the 200 longest
             passages; (iii) 1,000, 1,000 and the 100 longest; (iv) 2,000 pieces of the benchmark's corpus and its
             200 longest.
    vectors  embeds control tables with one model by the harness's own encoder (embed.Encoder: its tokenizer,
             transformer, pooling and normalisation; embed.PROMPTS), twice: once whole, and once in two halves (the
             even and the odd rows), so in other batches. One process, one GPU.
    packed   A9 (ii): the sampled rows by the trainer's packed encoder, from the token cache (run in the trainer's
             work tree's environment; --trainer-dir names the work tree).
    report   A9 (ii) to (iv): per width the smallest cosine, the first percentile and the median of each control
             and of its two computations by one path; a control holds when its smallest cosine is at most twice
             as far from 1 as that pair's (the plan's rule, fixed before it was measured).
    run      7.3: a finished run: its logged losses and every saved tensor are finite; its steps; its agreement
             report's figures.

Everything written is private; standard output holds counts and figures only.
"""

import argparse
import glob
import json
import math
import os
import random
import sys
import time

import benchmark_eval
import store
import student_data

SAMPLE_SEED = student_data.TRAINING_SEED
SAMPLES = {"ii": (2000, 2000, 200), "iii": (1000, 1000, 100)}
CORPUS_SAMPLE, CORPUS_LONGEST = 2000, 200
TOKEN_SAMPLE, TOKEN_LONGEST = 20000, 500
THRESHOLD_FACTOR = 2.0
TOKENIZE_BATCH = 4096


def utc_now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def cache_of(root):
    """(tokens, offsets, meta) of the one token cache under a root directory (the trainer's layout: tokens.npy holds
    the rows' ids one after another, offsets.npy where each row begins)."""
    import numpy
    found = sorted(glob.glob(os.path.join(root, "*", "meta.json")))
    if len(found) != 1:
        raise SystemExit("refused: %d token caches under %s" % (len(found), root))
    directory = os.path.dirname(found[0])
    return numpy.load(os.path.join(directory, "tokens.npy"), mmap_mode="r"), numpy.load(os.path.join(directory, "offsets.npy")), store.read_json(found[0])


def corpus_rows(student, name):
    import pyarrow.parquet
    table = pyarrow.parquet.read_table(os.path.join(student, name, "corpus", "corpus.parquet"), columns=["mode", "text"])
    return table.column("mode").to_pylist(), table.column("text")


def drawn_rows(modes, lengths, queries, passages, longest, seed):
    """The rows of a control: a seeded draw of query rows and of passage rows, and the passage rows of most tokens
    (equal numbers by row). Sorted, each once."""
    generator = random.Random(seed)
    q_rows = [row for row, mode in enumerate(modes) if mode == "Q"]
    d_rows = [row for row, mode in enumerate(modes) if mode == "D"]
    chosen = set(generator.sample(q_rows, min(queries, len(q_rows)))) | set(generator.sample(d_rows, min(passages, len(d_rows))))
    chosen.update(sorted(d_rows, key=lambda row: (-int(lengths[row]), row))[:longest])
    return sorted(chosen)


def tokens(arguments):
    import numpy
    from sentence_transformers import SentenceTransformer
    student = store.require_data_dir(arguments.student_dir)
    modes, texts = corpus_rows(student, arguments.name)
    cached, offsets, meta = cache_of(os.path.join(student, arguments.name, "tokcache"))
    lengths = numpy.diff(offsets)
    rows = drawn_rows(modes, lengths, TOKEN_SAMPLE // 2, TOKEN_SAMPLE // 2, TOKEN_LONGEST, SAMPLE_SEED)
    tokenizer = SentenceTransformer(arguments.model_dir, device="cpu", local_files_only=True)[0].tokenizer
    prompts = {"Q": benchmark_eval.QUERY_PROMPT, "D": benchmark_eval.DOCUMENT_PROMPT}
    differ = longest = ends_in_white_space = 0
    for start in range(0, len(rows), TOKENIZE_BATCH):
        batch = rows[start:start + TOKENIZE_BATCH]
        batch_texts = [texts[row].as_py() for row in batch]
        ends_in_white_space += sum(1 for text in batch_texts if text != text.rstrip())
        ids = tokenizer([prompts[modes[row]] + text for row, text in zip(batch, batch_texts)], add_special_tokens=True)["input_ids"]
        for row, harness in zip(batch, ids):
            longest = max(longest, len(harness))
            differ += 0 if numpy.array_equal(numpy.asarray(harness, dtype=numpy.int32), cached[offsets[row]:offsets[row + 1]]) else 1
    out = {"control": "7.1, the token cache against the harness's tokenization", "rows": len(rows), "query_rows": sum(1 for row in rows if modes[row] == "Q"),
           "rows_that_end_in_white_space": ends_in_white_space, "rows_that_differ": differ, "longest_row_tokens": longest,
           "cache_max_tokens": int(lengths.max()), "cache_max_len": meta["max_len"], "cache_rows_at_the_limit": meta["truncated_rows"], "holds": differ == 0}
    store.write_json(os.path.join(student, arguments.name, "control-tokens.json"), out)
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def zero(arguments):
    import hashlib
    import torch
    from safetensors.torch import load_file
    student = store.require_data_dir(arguments.student_dir)
    run = os.path.join(student, arguments.run, "model")
    ours, start = load_file(os.path.join(run, "model.safetensors")), load_file(os.path.join(arguments.start_dir, "model.safetensors"))
    differ = [key for key in ours if key in start and not torch.equal(ours[key], start[key])]
    files = {}
    for root, _, names in os.walk(arguments.start_dir):
        for name in names:
            relative = os.path.relpath(os.path.join(root, name), arguments.start_dir)
            other = os.path.join(run, relative)
            if not name.endswith(".safetensors"):
                with open(os.path.join(root, name), "rb") as handle:
                    files[relative] = "missing" if not os.path.exists(other) else "equal" if hashlib.sha256(handle.read()).hexdigest() == hashlib.sha256(open(other, "rb").read()).hexdigest() else "differs"
    steps = sum(1 for _ in open(os.path.join(student, arguments.run, "train_log.jsonl"), "rb"))
    out = {"control": "A9 (i), a run at learning rate 0 against the start", "run": arguments.run, "tensors": len(ours), "tensors_of_the_start": len(start),
           "tensors_in_one_only": len(set(ours) ^ set(start)), "tensors_that_differ": len(differ), "logged_steps": steps,
           "learning_rate": store.read_json(os.path.join(student, arguments.run, "args.json"))["lr"], "other_files": files,
           "holds": not differ and set(ours) == set(start)}
    store.write_json(os.path.join(student, arguments.run, "control-zero.json"), out)
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def sample(arguments):
    import numpy
    from transformers import AutoTokenizer
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, "runs", arguments.name, "control")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    if os.path.exists(os.path.join(directory, "sample.json")):
        raise SystemExit("refused: the controls' sample exists; it is drawn once")
    modes, texts = corpus_rows(student, arguments.name)
    _, offsets, _ = cache_of(os.path.join(student, arguments.name, "tokcache"))
    lengths = numpy.diff(offsets)
    record = {"written_at": utc_now(), "seed": SAMPLE_SEED}
    for number, (control, (queries, passages, longest)) in enumerate(sorted(SAMPLES.items())):
        rows = drawn_rows(modes, lengths, queries, passages, longest, SAMPLE_SEED + 1 + number)
        q_rows, d_rows = [row for row in rows if modes[row] == "Q"], [row for row in rows if modes[row] == "D"]
        store.write_lines(os.path.join(directory, control + "_Q.jsonl"), [{"text": texts[row].as_py()} for row in q_rows])
        store.write_lines(os.path.join(directory, control + "_D.jsonl"), [{"t": texts[row].as_py()} for row in d_rows])
        store.write_json(os.path.join(directory, control + ".rows.json"), {"Q": q_rows, "D": d_rows})
        record[control] = {"query_rows": len(q_rows), "passage_rows": len(d_rows), "longest_passage_tokens": int(max(lengths[row] for row in d_rows))}
    # (iv): pieces of the benchmark's corpus, the longest among them by tokens under the document prompt.
    os.environ["TOKENIZERS_PARALLELISM"] = "true"
    os.environ.setdefault("RAYON_NUM_THREADS", "16")
    tokenizer = AutoTokenizer.from_pretrained(arguments.model_dir, local_files_only=True)
    counts, batch = [], []
    with open(os.path.join(data, "runs", "tuning", "chronicle", "texts.jsonl"), "rb") as handle:
        for raw in handle:
            batch.append(benchmark_eval.DOCUMENT_PROMPT + json.loads(raw)["t"])
            if len(batch) == TOKENIZE_BATCH:
                counts.extend(len(ids) for ids in tokenizer(batch, add_special_tokens=True, return_attention_mask=False)["input_ids"])
                batch = []
    if batch:
        counts.extend(len(ids) for ids in tokenizer(batch, add_special_tokens=True, return_attention_mask=False)["input_ids"])
    chosen = set(random.Random(SAMPLE_SEED + 9).sample(range(len(counts)), CORPUS_SAMPLE))
    chosen.update(sorted(range(len(counts)), key=lambda piece: (-counts[piece], piece))[:CORPUS_LONGEST])
    pieces, wanted, lines = sorted(chosen), set(chosen), {}
    with open(os.path.join(data, "runs", "tuning", "chronicle", "texts.jsonl"), "rb") as handle:
        for piece, raw in enumerate(handle):
            if piece in wanted:
                lines[piece] = {"t": json.loads(raw)["t"]}
    store.write_lines(os.path.join(directory, "iv_D.jsonl"), [lines[piece] for piece in pieces])
    store.write_json(os.path.join(directory, "iv.rows.json"), {"D": pieces})
    record["iv"] = {"pieces_of_the_corpus": len(counts), "pieces": len(pieces), "longest_piece_tokens": max(counts), "pieces_over_2048_tokens": sum(1 for count in counts if count > 2048),
                    "pieces_over_1024_tokens": sum(1 for count in counts if count > 1024)}
    store.write_json(os.path.join(directory, "sample.json"), record)
    print(json.dumps(record, indent=1))


def table_texts(path):
    return [line["t"] if "t" in line else line["text"] for line in store.read_lines(path)]


def vectors(arguments):
    import numpy
    import torch
    import embed
    student = store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, "runs", arguments.name, "control")
    if os.environ.get("CUDA_VISIBLE_DEVICES", "") in ("", "0") or "," in os.environ["CUDA_VISIBLE_DEVICES"]:
        raise SystemExit("refused: CUDA_VISIBLE_DEVICES must name one GPU of 1 to 7")
    torch.backends.cuda.enable_cudnn_sdp(False)
    encoder = embed.Encoder(arguments.model_path, arguments.family)
    agreement = encoder.self_check()
    if agreement < embed.SELF_CHECK_MIN_COSINE:
        raise SystemExit("refused: this path and sentence-transformers disagree")
    out = {"model": arguments.model, "model_path": arguments.model_path, "family": arguments.family, "self_check_cosine": agreement, "tables": {}}
    for spec in arguments.tables.split(","):
        table, kind = spec.split(":")
        prompt = embed.PROMPTS[(arguments.family, kind)]
        texts = [prompt + text for text in table_texts(os.path.join(directory, table + ".jsonl"))]
        whole = encoder.encode(texts).numpy().astype(numpy.float16)
        halves = numpy.empty_like(whole)
        for half in (0, 1):
            halves[half::2] = encoder.encode(texts[half::2]).numpy().astype(numpy.float16)
        numpy.save(os.path.join(directory, "%s.%s.whole.f16.npy" % (table, arguments.model)), whole)
        numpy.save(os.path.join(directory, "%s.%s.halves.f16.npy" % (table, arguments.model)), halves)
        out["tables"][table] = {"rows": len(texts), "width": int(whole.shape[1])}
    out["longest_tokens"] = encoder.longest
    store.write_json(os.path.join(directory, "vectors.%s.json" % arguments.model), out)
    print(json.dumps(out))


def packed(arguments):
    import numpy
    import torch
    student = store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, "runs", arguments.name, "control")
    sys.path.insert(0, arguments.trainer_dir)
    from distill.train_fast import Trainer, embed_ids, parse_args
    flags = store.read_json(arguments.flags)
    trainer_arguments = parse_args(flags)
    if trainer_arguments.epochs != 0:
        raise SystemExit("refused: the flags must say --epochs 0: this only embeds")
    trainer = Trainer(trainer_arguments)
    trainer.student.model.eval()
    encoder = trainer.encoder.enc if trainer_arguments.encoder == "graphed" else trainer.encoder
    rows = store.read_json(os.path.join(directory, "ii.rows.json"))
    for kind in ("Q", "D"):
        ids = numpy.asarray(rows[kind], dtype=numpy.int64)
        vectors_of = torch.nn.functional.normalize(embed_ids(encoder, trainer.cache, ids, trainer_arguments.token_budget, trainer.device, trainer.group_chunks).float(), dim=-1)
        numpy.save(os.path.join(directory, "ii_%s.packed.f16.npy" % kind), vectors_of.cpu().numpy().astype(numpy.float16))
    print(json.dumps({"rows": {kind: len(rows[kind]) for kind in ("Q", "D")}, "encoder": trainer_arguments.encoder, "max_len": trainer_arguments.max_len}))


def cosines(one, other, width):
    """The cosines, row by row, of two arrays of vectors cut to their first `width` coordinates."""
    import numpy
    a, b = numpy.asarray(one[:, :width], dtype=numpy.float64), numpy.asarray(other[:, :width], dtype=numpy.float64)
    return (a * b).sum(axis=1) / (numpy.linalg.norm(a, axis=1) * numpy.linalg.norm(b, axis=1))


def summary(values):
    import numpy
    return {"rows": int(len(values)), "min": float(values.min()), "p1": float(numpy.percentile(values, 1)), "median": float(numpy.median(values))}


def holds(figure_min, pair_min):
    """The plan's threshold (A9): a control's smallest cosine is at most twice as far from 1 as the smallest cosine
    of two computations of the same rows by one path."""
    return (1.0 - figure_min) <= THRESHOLD_FACTOR * (1.0 - pair_min) and not math.isnan(figure_min)


def report(arguments):
    import numpy
    data, student = store.require_data_dir(arguments.data_dir), store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, "runs", arguments.name, "control")

    def load(table, model, form):
        return numpy.load(os.path.join(directory, "%s.%s.%s.f16.npy" % (table, model, form)))

    out = {"written_at": utc_now(), "threshold": "1 - smallest cosine <= %.0f x (1 - smallest cosine of two computations by one path)" % THRESHOLD_FACTOR, "controls": {}}
    # (ii) the trainer's packed encoder against the harness, the start's weights.
    figures = {}
    for width in benchmark_eval.WIDTHS:
        pair = numpy.concatenate([cosines(load("ii_" + kind, "start", "whole"), load("ii_" + kind, "start", "halves"), width) for kind in ("Q", "D")])
        figure = numpy.concatenate([cosines(numpy.load(os.path.join(directory, "ii_%s.packed.f16.npy" % kind)), load("ii_" + kind, "start", "whole"), width) for kind in ("Q", "D")])
        figures[str(width)] = {"control": summary(figure), "two_computations_by_one_path": summary(pair), "holds": holds(float(figure.min()), float(pair.min()))}
    out["controls"]["ii, the packed encoder against the harness"] = figures
    # (iii) the teacher array's rows against teacher vectors computed anew.
    rows = store.read_json(os.path.join(directory, "iii.rows.json"))
    teacher = numpy.load(os.path.join(student, arguments.name, "teacher.f16.npy"), mmap_mode="r")
    width = teacher.shape[1]
    pair = numpy.concatenate([cosines(load("iii_" + kind, "reference", "whole"), load("iii_" + kind, "reference", "halves"), width) for kind in ("Q", "D")])
    figure = numpy.concatenate([cosines(numpy.asarray(teacher[numpy.asarray(rows[kind])]), load("iii_" + kind, "reference", "whole"), width) for kind in ("Q", "D")])
    out["controls"]["iii, the teacher array against vectors computed anew"] = {str(width): {"control": summary(figure), "two_computations_by_one_path": summary(pair),
                                                                                            "holds": holds(float(figure.min()), float(pair.min()))}}
    # (iv) the delivered zero-step directory as the harness loads it, against the benchmark's stored vectors of the start.
    pieces = numpy.asarray(store.read_json(os.path.join(directory, "iv.rows.json"))["D"])
    stored = numpy.asarray(numpy.load(os.path.join(data, "runs", "tuning", "vectors", "student", "chronicle", "texts.f16.npy"), mmap_mode="r")[pieces])
    figures = {}
    for width in benchmark_eval.WIDTHS:
        pair = cosines(stored, load("iv_D", "start", "whole"), width)
        figure = cosines(stored, load("iv_D", "zero", "whole"), width)
        figures[str(width)] = {"control": summary(figure), "two_computations_by_one_path": summary(pair), "holds": holds(float(figure.min()), float(pair.min()))}
    out["controls"]["iv, the delivered zero-step directory against the stored vectors of the start"] = figures
    out["holds"] = all(entry["holds"] for control in out["controls"].values() for entry in control.values())
    store.write_json(os.path.join(directory, "report.json"), out)
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def run(arguments):
    import torch
    from safetensors.torch import load_file
    student = store.require_data_dir(arguments.student_dir)
    directory = os.path.join(student, arguments.run)
    log = store.read_lines(os.path.join(directory, "train_log.jsonl"))
    losses = [value for line in log for key, value in line.items() if key not in ("step", "lr", "elapsed_s")]
    tensors = load_file(os.path.join(directory, "model", "model.safetensors"))
    not_finite = sum(1 for tensor in tensors.values() if not bool(torch.isfinite(tensor).all()))
    agreement = store.read_json(os.path.join(directory, "agreement.json")) if os.path.exists(os.path.join(directory, "agreement.json")) else None
    out = {"control": "7.3, a finished run", "run": arguments.run, "logged_steps": len(log), "last_step": log[-1]["step"] if log else None,
           "logged_values": len(losses), "logged_values_not_finite": sum(1 for value in losses if not isinstance(value, (int, float)) or not math.isfinite(value)),
           "first_loss": log[0]["loss"] if log else None, "last_loss": log[-1]["loss"] if log else None, "seconds": log[-1].get("elapsed_s") if log else None,
           "tensors": len(tensors), "tensors_not_finite": not_finite, "agreement": agreement}
    out["holds"] = bool(log) and out["logged_values_not_finite"] == 0 and not_finite == 0
    store.write_json(os.path.join(directory, "control-run.json"), out)
    print(json.dumps(out, indent=1))
    sys.exit(0 if out["holds"] else 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("tokens")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--name", required=True)
    one.add_argument("--model-dir", required=True, help="the start checkpoint")
    two = commands.add_parser("zero")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--run", required=True, help="the run's directory below the student directory")
    two.add_argument("--start-dir", required=True)
    three = commands.add_parser("sample")
    three.add_argument("--data-dir", required=True)
    three.add_argument("--student-dir", required=True)
    three.add_argument("--name", required=True)
    three.add_argument("--model-dir", required=True)
    four = commands.add_parser("vectors")
    four.add_argument("--student-dir", required=True)
    four.add_argument("--name", required=True)
    four.add_argument("--model", required=True, help="the name the vectors are kept under: start, zero or reference")
    four.add_argument("--model-path", required=True)
    four.add_argument("--family", required=True, choices=["gemma", "reference"])
    four.add_argument("--tables", required=True, help="comma-separated table:kind, e.g. ii_Q:query,ii_D:document")
    five = commands.add_parser("packed")
    five.add_argument("--student-dir", required=True)
    five.add_argument("--name", required=True)
    five.add_argument("--trainer-dir", required=True, help="the trainer's work tree")
    five.add_argument("--flags", required=True, help="a JSON list: the trainer's flags, with --epochs 0")
    six = commands.add_parser("report")
    six.add_argument("--data-dir", required=True)
    six.add_argument("--student-dir", required=True)
    six.add_argument("--name", required=True)
    seven = commands.add_parser("run")
    seven.add_argument("--student-dir", required=True)
    seven.add_argument("--run", required=True)
    arguments = parser.parse_args()
    {"tokens": tokens, "zero": zero, "sample": sample, "vectors": vectors, "packed": packed, "report": report, "run": run}[arguments.command](arguments)


if __name__ == "__main__":
    main()

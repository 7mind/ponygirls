#!/usr/bin/env python3
"""The delivered form of a trained run's directory (the coordinator's ruling 6 and amendment A4 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12): what is scored on the tuning
split and in the final test is what would be shipped.

    make    copies <student-dir>/<run>/model to <student-dir>/<run>/delivered, file for file, with one change: the
            tokenizer's limit (`model_max_length` of tokenizer_config.json, which the trainer sets to its --max-len)
            becomes the stock snapshot's. Writes <run>/delivered.json: every file of the delivered directory with
            its SHA-256 and size, the directory's identity (student_data.files_identity) and what was changed.
            Made once, before the run is scored; an existing delivered directory is refused.
    verify  hashes the delivered directory again and compares it with delivered.json: ends 1 on any difference
            (a file missing, added or changed).

Nothing here needs a GPU or a model library.
"""

import argparse
import hashlib
import json
import os
import shutil
import sys
import time

import store
import student_data

LIMIT_FILE, LIMIT_MEMBER = "tokenizer_config.json", "model_max_length"
BLOCK = 1 << 24


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            block = handle.read(BLOCK)
            if not block:
                return digest.hexdigest()
            digest.update(block)


def files_of(directory):
    """{path below the directory: (SHA-256, size)} of every file under it. A link or anything that is no regular
    file is refused: an identity over names would not be one over content."""
    out = {}
    for root, directories, names in os.walk(directory):
        for name in directories + names:
            path = os.path.join(root, name)
            if os.path.islink(path) or not (os.path.isdir(path) or os.path.isfile(path)):
                raise SystemExit("refused: %s is a link or no regular file" % os.path.relpath(path, directory))
        for name in names:
            path = os.path.join(root, name)
            out[os.path.relpath(path, directory)] = (sha256_of(path), os.path.getsize(path))
    return out


def delivered_record(run_directory):
    """(the record of a run's delivered directory, how the directory differs from it now)."""
    record = store.read_json(os.path.join(run_directory, "delivered.json"))
    found = {path: digest for path, (digest, _) in files_of(os.path.join(run_directory, "delivered")).items()}
    recorded = {path: entry["sha256"] for path, entry in record["files"].items()}
    return record, student_data.files_differences(recorded, found)


def make(arguments):
    run = os.path.join(store.require_data_dir(arguments.student_dir), arguments.run)
    source, target = os.path.join(run, "model"), os.path.join(run, "delivered")
    if os.path.exists(target) or os.path.exists(os.path.join(run, "delivered.json")):
        raise SystemExit("refused: this run has a delivered directory; it is made once, before the run is scored")
    stock = store.read_json(os.path.join(arguments.stock_dir, LIMIT_FILE))
    if LIMIT_MEMBER not in stock:
        raise SystemExit("refused: the stock snapshot's %s has no %s" % (LIMIT_FILE, LIMIT_MEMBER))
    before = files_of(source)
    temporary = target + ".tmp-%d" % os.getpid()
    shutil.copytree(source, temporary)
    configuration = store.read_json(os.path.join(temporary, LIMIT_FILE))
    change = {LIMIT_FILE: {LIMIT_MEMBER: [configuration.get(LIMIT_MEMBER), stock[LIMIT_MEMBER]]}}
    configuration[LIMIT_MEMBER] = stock[LIMIT_MEMBER]
    with open(os.path.join(temporary, LIMIT_FILE), "w", encoding="utf-8") as handle:
        json.dump(configuration, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temporary, target)
    after = files_of(target)
    other = [path for path in sorted(set(before) | set(after)) if path != LIMIT_FILE and before.get(path) != after.get(path)]
    if other or LIMIT_FILE not in after:
        raise SystemExit("refused: the copy differs from the run's model in more than the tokenizer's limit: %d files" % len(other))
    files = {path: {"sha256": digest, "bytes": size} for path, (digest, size) in sorted(after.items())}
    record = {"made_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "run": arguments.run, "made_from": "model", "changed": change,
              "stock_dir": arguments.stock_dir, "files": files, "identity": student_data.files_identity({path: entry["sha256"] for path, entry in files.items()})}
    store.write_json(os.path.join(run, "delivered.json"), record)
    print(json.dumps({"run": arguments.run, "files": len(files), "bytes": sum(entry["bytes"] for entry in files.values()), "changed": change, "identity": record["identity"]}))


def verify(arguments):
    run = os.path.join(store.require_data_dir(arguments.student_dir), arguments.run)
    record, differences = delivered_record(run)
    print(json.dumps({"run": arguments.run, "files": len(record["files"]), "identity": record["identity"], "differences": differences}))
    sys.exit(1 if differences else 0)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("make")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--run", required=True, help="the run's directory below the student directory, e.g. train/LK-s1")
    one.add_argument("--stock-dir", required=True, help="the stock model's snapshot: the tokenizer's limit is taken from it")
    two = commands.add_parser("verify")
    two.add_argument("--student-dir", required=True)
    two.add_argument("--run", required=True)
    arguments = parser.parse_args()
    {"make": make, "verify": verify}[arguments.command](arguments)


if __name__ == "__main__":
    main()

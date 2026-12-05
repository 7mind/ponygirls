#!/usr/bin/env python3
"""The gate of the final test of the student unit (amendment A4 of
docs/drafts/20261205-0030-embedding-models/student-training-plan.md, section 12): the final test is one run, of the
checkpoint that was chosen, as it was scored when it was chosen.

    manifest  refuses without the recorded choice (<student-dir>/choice.json with a chosen run). Hashes the chosen
              run's delivered directory again and refuses unless every file is as student_deliver.py recorded it
              before the run was scored, and as the choice recorded it. Then names in one manifest the choice,
              every file of the delivered directory with its SHA-256, and every input of the final run (the scan
              of the transcripts, the query tables, the corpus export) by SHA-256. Where
              <student-dir>/final/manifest.json exists, it goes on (ends 0) only if the manifest made now is
              identical to it in every member: a resumed run. Otherwise it refuses and names what differs; a report
              of a final run whose identity cannot be shown withholds the verdict.

The inputs are named on the command line as name=path; a path is a file. Nothing here needs a GPU or a model
library. Standard output holds names, digests and counts.
"""

import argparse
import json
import os
import sys
import time

import store
import student_data
import student_deliver

NO_CHOICE = "refused: no recorded choice; the final test is of a chosen checkpoint, and none was chosen"


def manifest_of(choice, delivered, inputs):
    """The manifest of a final run. `choice`: the record of the choice (student_rule.py): its `chosen` names the
    run and the identity of its delivered directory; `delivered`: {path: SHA-256} of every file of that directory
    as it is now; `inputs`: {name: SHA-256} of the scan, the query tables and the corpus export."""
    chosen = choice["chosen"]
    return {"choice": {"recipe": chosen["recipe"], "seed": chosen["seed"], "run": chosen["run"], "recorded_at": choice["recorded_at"]},
            "delivered": {"identity": student_data.files_identity(delivered), "files": dict(sorted(delivered.items()))},
            "inputs": dict(sorted(inputs.items()))}


def manifest_differences(earlier, now):
    """What differs between the manifest of an earlier start of the final run and the one made now, as sorted
    strings; none when the run that goes on is the run that began."""
    out = []
    for member in ("recipe", "seed", "run", "recorded_at"):
        if earlier["choice"].get(member) != now["choice"].get(member):
            out.append("choice: %s" % member)
    out.extend("delivered: %s: %s" % pair for pair in student_data.files_differences(earlier["delivered"]["files"], now["delivered"]["files"]))
    out.extend("input: %s: %s" % pair for pair in student_data.files_differences(earlier["inputs"], now["inputs"]))
    return sorted(out)


def manifest(arguments):
    student = store.require_data_dir(arguments.student_dir)
    choice_path = os.path.join(student, "choice.json")
    if not os.path.exists(choice_path):
        raise SystemExit(NO_CHOICE)
    choice = store.read_json(choice_path)
    if not choice.get("chosen"):
        raise SystemExit(NO_CHOICE)
    chosen = choice["chosen"]
    record, differences = student_deliver.delivered_record(os.path.join(student, chosen["run"]))
    if differences:
        raise SystemExit("refused: the delivered directory is not as it was recorded before it was scored: %s" % json.dumps(differences))
    delivered = {path: entry["sha256"] for path, entry in record["files"].items()}
    if student_data.files_identity(delivered) != chosen["delivered_identity"] or record["identity"] != chosen["delivered_identity"]:
        raise SystemExit("refused: the delivered directory is not the one the choice recorded")
    inputs = {}
    for item in arguments.input:
        name, _, path = item.partition("=")
        if not name or not os.path.isfile(path) or name in inputs:
            raise SystemExit("refused: --input takes name=path of a file, each name once: %s" % name)
        inputs[name] = student_deliver.sha256_of(path)
    now = manifest_of(choice, delivered, inputs)
    directory = os.path.join(student, "final")
    os.makedirs(directory, mode=0o700, exist_ok=True)
    path = os.path.join(directory, "manifest.json")
    if os.path.exists(path):
        earlier = store.read_json(path)
        differs = manifest_differences(earlier["manifest"], now)
        if differs:
            raise SystemExit("refused: a final run exists and this is not that run: %s" % json.dumps(differs))
        print(json.dumps({"resumed": True, "first_written_at": earlier["written_at"], "delivered_identity": now["delivered"]["identity"], "inputs": len(inputs)}))
        return
    store.write_json(path, {"written_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "manifest": now})
    print(json.dumps({"resumed": False, "choice": now["choice"], "delivered_identity": now["delivered"]["identity"], "delivered_files": len(delivered), "inputs": now["inputs"]}))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("manifest")
    one.add_argument("--student-dir", required=True)
    one.add_argument("--input", action="append", required=True, help="name=path of a file the final run reads; repeated")
    arguments = parser.parse_args()
    {"manifest": manifest}[arguments.command](arguments)


if __name__ == "__main__":
    main()

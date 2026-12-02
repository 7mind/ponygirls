"""Keeps a copy of stored runs: one gzip file of JSON lines per label (the result.json of every run, in run order).
A run directory without a result file is written as a line with status "no-result". The first request of a run is
not kept: it holds the whole system prompt. Usage: export-results.py OUT_DIR LABEL_DIR [LABEL_DIR ...]"""
import gzip
import json
import pathlib
import sys


def main() -> None:
    if len(sys.argv) < 3:
        raise SystemExit("usage: export-results.py OUT_DIR LABEL_DIR [LABEL_DIR ...]")
    out = pathlib.Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    for argument in sys.argv[2:]:
        label = pathlib.Path(argument)
        lines = []
        for run in sorted(path for path in label.iterdir() if path.is_dir()):
            result = run / "result.json"
            record = json.loads(result.read_text()) if result.exists() else {"id": run.name, "label": label.name, "scenario": run.name.rsplit("-", 1)[0], "status": "no-result", "errors": ["no result file"], "messages": []}
            lines.append(json.dumps(record, separators=(",", ":")))
        target = out / f"{label.name}.jsonl.gz"
        with gzip.GzipFile(filename="", fileobj=target.open("wb"), mode="wb", mtime=0) as handle:
            handle.write(("\n".join(lines) + "\n").encode())
        print(target.name, len(lines), "runs", target.stat().st_size, "bytes")


if __name__ == "__main__":
    main()

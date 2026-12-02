"""Lists the tool calls of the coder agents from their own session files and reports any call that is not `read` or
`write` on the files a coder was given (the codebook copy, its item part, its answer file).
Usage: coder-audit.py SUBAGENT_SESSIONS_DIR"""
import collections
import glob
import json
import os
import re
import sys

ALLOWED = re.compile(r"^/tmp/manure-review-4edb/coding/s\d+[a-z]?/(CODEBOOK\.md|items-[a-z-]+-[a-z]?part\d+\.md|answers/[a-z0-9]+\.items-[a-z-]+-[a-z]?part\d+\.json)$")
MARK = "You code the stored sessions of an experiment"


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("usage: coder-audit.py SUBAGENT_SESSIONS_DIR")
    total: collections.Counter[str] = collections.Counter()
    outside = []
    coders = 0
    for path in glob.glob(os.path.join(sys.argv[1], "**", "*.jsonl"), recursive=True):
        calls = []
        is_coder = False
        with open(path, "rb") as handle:
            for line in handle:
                try:
                    message = json.loads(line).get("message") or {}
                except json.JSONDecodeError:
                    continue
                if message.get("role") == "user" and MARK in json.dumps(message.get("content"))[:600]:
                    is_coder = True
                if message.get("role") == "assistant":
                    for block in message.get("content") or []:
                        if block.get("type") == "toolCall":
                            arguments = block.get("arguments") or {}
                            calls.append((block["name"], arguments.get("path"), arguments.get("command")))
        if not is_coder:
            continue
        coders += 1
        for name, file_path, command in calls:
            total[name] += 1
            if name not in ("read", "write") or not ALLOWED.match(str(file_path)):
                outside.append((os.path.basename(os.path.dirname(path)), name, str(command or file_path)[:160]))
    print("coder sessions", coders, "tool calls", dict(total), "calls outside the named files or with another tool:", len(outside))
    for item in outside:
        print("  ", item)


if __name__ == "__main__":
    main()

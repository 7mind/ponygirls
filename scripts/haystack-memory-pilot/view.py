#!/usr/bin/env python3
"""Prints a run's session as a bounded transcript. Usage: view.py RUN_DIR [MAX_CHARS_PER_ITEM]"""
import json
import sys
from pathlib import Path


def session_file(run):
    files = sorted(Path(run).glob('home/.pi/agent/sessions/**/*.jsonl'))
    if len(files) != 1: raise SystemExit(f'{run}: expected one session file, found {len(files)}')
    return files[0]


def entries(run):
    with open(session_file(run)) as handle:
        return [json.loads(line) for line in handle]


def main():
    run, limit = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 400
    cut = lambda text: text if len(text) <= limit else text[:limit] + f' …[+{len(text) - limit}]'
    for index, entry in enumerate(entries(run)):
        message = entry.get('message')
        if message is None:
            if entry['type'] not in ('session', 'model_change', 'thinking_level_change', 'usage'): print(f'{index} <{entry["type"]}> {cut(json.dumps(entry)[:limit])}')
            continue
        role = message['role']
        if role == 'system':
            print(f'{index} SYSTEM sections: ' + ', '.join(f'{name} {len(text)}' for name, text in (message.get('sections') or {}).items())); continue
        content = message.get('content')
        for part in content if isinstance(content, list) else [{'type': 'text', 'text': content}]:
            if part.get('type') == 'text': print(f'{index} {role.upper()}: {cut(part["text"])}')
            elif part.get('type') == 'toolCall': print(f'{index} CALL {part["name"]}: {cut(json.dumps(part["arguments"], ensure_ascii=False))}')
            elif part.get('type') == 'thinking': print(f'{index} (thinking {len(part.get("thinking") or "")})')
        if role == 'toolResult' and message.get('isError'): print(f'{index}   ^ error')


if __name__ == '__main__':
    main()

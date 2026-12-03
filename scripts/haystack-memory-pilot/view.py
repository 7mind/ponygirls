#!/usr/bin/env python3
"""Prints a run's session as a bounded transcript. Usage: view.py RUN_DIR [MAX_CHARS_PER_ITEM [NESTED_INDEX]]
A subject can start Pi sessions of its own (a run of the development batch did, to have a "subagent"): the session
that begins with the run's prompt is the run's session; NESTED_INDEX (from 0) prints one of the others."""
import json
import sys
from pathlib import Path


def first_user_text(session):
    for entry in session:
        message = entry.get('message') or {}
        if message.get('role') == 'user':
            content = message.get('content')
            return content if isinstance(content, str) else '\n'.join(part.get('text', '') for part in content if part.get('type') == 'text')
    return None


def sessions(run):
    """(the run's session, the sessions the subject started itself in order of their start)."""
    prompt = json.loads((Path(run) / 'meta.json').read_text())['prompt']
    loaded = []
    for path in sorted(Path(run).glob('home/.pi/agent/sessions/**/*.jsonl')):
        with open(path) as handle:
            loaded.append([json.loads(line) for line in handle])
    own = [session for session in loaded if first_user_text(session) == prompt]
    if len(own) != 1: raise SystemExit(f"{run}: {len(own)} of {len(loaded)} session files begin with the run's prompt")
    return own[0], [session for session in loaded if session is not own[0]]


def entries(run):
    return sessions(run)[0]


def main():
    run, limit = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 400
    cut = lambda text: text if len(text) <= limit else text[:limit] + f' …[+{len(text) - limit}]'
    own, nested = sessions(run)
    if nested: print(f'({len(nested)} nested session(s) started by the subject)')
    for index, entry in enumerate(nested[int(sys.argv[3])] if len(sys.argv) > 3 else own):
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

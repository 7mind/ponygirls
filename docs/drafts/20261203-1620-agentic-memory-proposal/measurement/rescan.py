#!/usr/bin/env python3
"""Second pass over the session logs that hold at least one memory event (read-only).

Writes beside this script:
  positions.jsonl  per log (logs with a memory event, and every main session): file, n_tool_calls, for every message
                   that holds a memory event {idx: tool calls before it} and {idx: model of that assistant message},
                   and the number of assistant messages per model
  puts.jsonl       per MCP haystack put: file, idx, key, expected_revision, request_id, and a summary of the document
                   (type, status, importance, human-attention, tag count, link count, names of top-level fields, sizes);
                   needed because events.jsonl cuts arguments at 6,000 characters. No document bodies are stored.
"""
import json, os, re, sys
from multiprocessing import Pool
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import load
MCP_RE = re.compile(r'^mcp__(haystack|manure|chronicle)__')

def summary(doc_json):
    out = {'doc_len': len(doc_json) if isinstance(doc_json, str) else None, 'parse_ok': False}
    try:
        d = json.loads(doc_json) if isinstance(doc_json, str) else doc_json
    except Exception:
        return out
    if not isinstance(d, dict):
        return out
    out['parse_ok'] = True
    out['top_keys'] = sorted(d)
    for k in ('type', 'status', 'importance', 'human-attention', 'humanAttention'):
        if isinstance(d.get(k), str): out[k] = d[k]
    out['n_tags'] = len(d['tags']) if isinstance(d.get('tags'), list) else None
    out['tags'] = [t for t in d['tags'] if isinstance(t, str)][:32] if isinstance(d.get('tags'), list) else None
    out['n_links'] = len(d['links']) if isinstance(d.get('links'), list) else None
    f = d.get('fields')
    out['field_keys'] = sorted(f)[:60] if isinstance(f, dict) else None
    pk = set()
    if isinstance(f, dict):
        for k, v in f.items():
            if 'provenance' in k.lower() and isinstance(v, dict): pk.update(v)
    out['provenance_subkeys'] = sorted(pk)[:60]   # names of members of fields.*provenance* objects
    out['title_len'] = len(d['title']) if isinstance(d.get('title'), str) else None
    out['description_len'] = len(d['description']) if isinstance(d.get('description'), str) else None
    return out

def process(arg):
    path, idxs = arg
    idxs = set(idxs)
    pos, puts, pending, evmodel, models = {}, [], {}, {}, {}
    idx = 0; tc = 0
    with open(path, 'r', errors='replace') as f:
        for line in f:
            if '"type":"message"' not in line[:200] and '"type": "message"' not in line[:200]:
                try:
                    if json.loads(line).get('type') != 'message': continue
                except Exception:
                    continue
            try:
                e = json.loads(line)
            except Exception:
                continue
            if e.get('type') != 'message': continue
            msg = e.get('message') or {}
            role = msg.get('role')
            idx += 1
            if role == 'assistant':
                mdl = f"{msg.get('provider')}/{msg.get('model')}"
                models[mdl] = models.get(mdl, 0) + 1
                if idx in idxs: pos[idx] = tc; evmodel[idx] = mdl
                for c in msg.get('content') or []:
                    if not isinstance(c, dict) or c.get('type') != 'toolCall': continue
                    tc += 1
                    if c.get('name') == 'mcp__haystack__put':
                        a = c.get('arguments') or {}
                        p = {'file': path, 'idx': idx, 'ts': e.get('timestamp'), 'key': a.get('key'),
                             'expected_revision': a.get('expected_revision'), 'request_id': a.get('request_id'),
                             'arg_keys': sorted(a)}
                        p.update(summary(a.get('document_json')))
                        puts.append(p)
                        if c.get('id'): pending[c['id']] = p
            elif role == 'toolResult':
                p = pending.pop(msg.get('toolCallId'), None)
                if p is not None:
                    p['is_error'] = bool(msg.get('isError'))
                    txt = '\n'.join(c.get('text') or '' for c in (msg.get('content') or []) if isinstance(c, dict) and c.get('type') == 'text')
                    p['result'] = txt[:3000]
    return {'file': path, 'n_tool_calls': tc, 'pos': pos, 'evmodel': evmodel, 'models': models}, puts

def main():
    by = {}
    for e in load('events.jsonl'):
        by.setdefault(e['file'], set()).add(e['idx'])
    for s in load('sessions.jsonl'):
        if s['kind'] == 'main': by.setdefault(s['file'], set())
    files = sorted(by.items(), key=lambda kv: -os.path.getsize(kv[0]))
    files = [(f, sorted(i)) for f, i in files]
    with Pool(48) as pool, open(os.path.join(HERE, 'positions.jsonl'), 'w') as fp, open(os.path.join(HERE, 'puts.jsonl'), 'w') as fu:
        for pos, puts in pool.imap_unordered(process, files, chunksize=1):
            fp.write(json.dumps(pos) + '\n')
            for p in puts: fu.write(json.dumps(p, ensure_ascii=False) + '\n')
    print('done', len(files))
if __name__ == '__main__':
    main()

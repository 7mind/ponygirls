#!/usr/bin/env python3
"""Extract memory-tool events from local Pi session logs (main sessions and subagent sessions).

Output (in the directory given as argv[1]):
  sessions.jsonl  one record per session file
  events.jsonl    one record per memory-related event (tool call + its result, CLI use in bash, tool_search for the services)
  users.jsonl     user messages (bounded text) of main sessions
  writes.jsonl    paths written by write/edit tool calls (path only)
Private data: stays local (debug/ is gitignored).
"""
import json, os, re, sys, glob
from multiprocessing import Pool

HOME = os.path.expanduser('~')
MAIN = os.path.join(HOME, '.pi/agent/sessions')
SUB = os.path.join(HOME, '.pi/agent/subagents')
MCP_RE = re.compile(r'^mcp__(haystack|manure|chronicle)__')
CLI_RE = re.compile(r'(?:^|[\s;&|(`$])(?:[\w./-]*/)?(haystack|manure|chronicle)(?:-run)?\s+[a-z-]')
SEARCH_RE = re.compile(r'haystack|manure|chronicle', re.I)
ARG_CAP, RES_CAP, USER_CAP = 6000, 3000, 800

def text_of(content):
    if isinstance(content, str):
        return content
    out = []
    for c in content or []:
        if isinstance(c, dict) and c.get('type') == 'text':
            out.append(c.get('text') or '')
    return '\n'.join(out)

def process(arg):
    path, kind = arg
    sess = {'file': path, 'kind': kind, 'bytes': os.path.getsize(path), 'session_id': None, 'cwd': None,
            'started': None, 'ended': None, 'models': [], 'n_lines': 0, 'n_user': 0, 'n_assistant': 0,
            'n_tool_calls': 0, 'tool_counts': {}, 'sys_haystack_prose': False, 'sys_manure_prose': False,
            'sys_lists_haystack': False, 'sys_lists_chronicle': False, 'sys_lists_manure': False, 'bad_lines': 0,
            'compactions': 0}
    if kind == 'subagent':
        parts = path.split('/')
        i = parts.index('subagents')
        sess['governing_id'] = parts[i + 1]
        sess['agent_id'] = parts[i + 3]
    events, users, writes = [], [], []
    pending = {}  # toolCallId -> event
    idx = 0
    try:
        f = open(path, 'r', errors='replace')
    except OSError:
        return sess, events, users, writes
    with f:
        for line in f:
            sess['n_lines'] += 1
            try:
                e = json.loads(line)
            except Exception:
                sess['bad_lines'] += 1
                continue
            t = e.get('type')
            ts = e.get('timestamp')
            if ts:
                if sess['started'] is None:
                    sess['started'] = ts
                sess['ended'] = ts
            if t == 'session':
                sess['session_id'] = e.get('id'); sess['cwd'] = e.get('cwd')
                continue
            if t == 'model_change':
                m = f"{e.get('provider')}/{e.get('modelId')}"
                if m not in sess['models']:
                    sess['models'].append(m)
                continue
            if t == 'compaction':
                sess['compactions'] += 1
                continue
            if t != 'message':
                continue
            msg = e.get('message') or {}
            role = msg.get('role')
            idx += 1
            if role == 'system':
                if 'Haystack structured memory' in line: sess['sys_haystack_prose'] = True
                if 'manure file & directory hosting' in line: sess['sys_manure_prose'] = True
                if 'mcp__haystack' in line: sess['sys_lists_haystack'] = True
                if 'mcp__chronicle' in line: sess['sys_lists_chronicle'] = True
                if 'mcp__manure' in line: sess['sys_lists_manure'] = True
            elif role == 'user':
                sess['n_user'] += 1
                if kind == 'main':
                    users.append({'file': path, 'session_id': sess['session_id'], 'idx': idx, 'ts': ts, 'text': text_of(msg.get('content'))[:USER_CAP]})
            elif role == 'assistant':
                sess['n_assistant'] += 1
                for c in msg.get('content') or []:
                    if not isinstance(c, dict) or c.get('type') != 'toolCall':
                        continue
                    name = c.get('name') or '?'
                    sess['n_tool_calls'] += 1
                    sess['tool_counts'][name] = sess['tool_counts'].get(name, 0) + 1
                    args = c.get('arguments')
                    ev = None
                    if MCP_RE.match(name):
                        ev = {'class': 'mcp', 'service': MCP_RE.match(name).group(1)}
                    elif name == 'bash':
                        cmd = (args or {}).get('command') or ''
                        m = CLI_RE.search(cmd)
                        if m:
                            ev = {'class': 'cli', 'service': m.group(1)}
                    elif name == 'tool_search':
                        q = (args or {}).get('query') or ''
                        m = SEARCH_RE.search(q)
                        if m:
                            ev = {'class': 'tool_search', 'service': m.group(0).lower()}
                    elif name in ('write', 'edit'):
                        p = (args or {}).get('path')
                        if p:
                            writes.append({'file': path, 'session_id': sess['session_id'], 'idx': idx, 'ts': ts, 'tool': name, 'path': p})
                    if ev is not None:
                        a = json.dumps(args, ensure_ascii=False)
                        ev.update({'file': path, 'kind': kind, 'session_id': sess['session_id'], 'idx': idx, 'ts': ts, 'tool': name,
                                   'args': a[:ARG_CAP], 'args_len': len(a), 'is_error': None, 'result': None, 'result_len': None, 'duration_ms': None})
                        events.append(ev)
                        if c.get('id'):
                            pending[c['id']] = ev
            elif role == 'toolResult':
                ev = pending.pop(msg.get('toolCallId'), None)
                if ev is not None:
                    txt = text_of(msg.get('content'))
                    ev['is_error'] = bool(msg.get('isError'))
                    ev['result'] = txt[:RES_CAP]
                    ev['result_len'] = len(txt)
                    ev['duration_ms'] = msg.get('durationMs')
    return sess, events, users, writes

def main():
    out = sys.argv[1]
    limit = int(sys.argv[2]) if len(sys.argv) > 2 else None
    files = [(p, 'main') for p in glob.glob(os.path.join(MAIN, '*', '*.jsonl'))]
    files += [(p, 'subagent') for p in glob.glob(os.path.join(SUB, '*', 'sessions', '*', '*.jsonl'))]
    files.sort(key=lambda x: -os.path.getsize(x[0]))
    if limit:
        files = files[-limit:]
    with Pool(64) as pool, open(os.path.join(out, 'sessions.jsonl'), 'w') as fs, open(os.path.join(out, 'events.jsonl'), 'w') as fe, \
            open(os.path.join(out, 'users.jsonl'), 'w') as fu, open(os.path.join(out, 'writes.jsonl'), 'w') as fw:
        n = 0
        for sess, events, users, writes in pool.imap_unordered(process, files, chunksize=4):
            n += 1
            fs.write(json.dumps(sess, ensure_ascii=False) + '\n')
            for x in events: fe.write(json.dumps(x, ensure_ascii=False) + '\n')
            for x in users: fu.write(json.dumps(x, ensure_ascii=False) + '\n')
            for x in writes: fw.write(json.dumps(x, ensure_ascii=False) + '\n')
            if n % 500 == 0:
                print(n, 'of', len(files), flush=True)
    print('done', len(files))

if __name__ == '__main__':
    main()

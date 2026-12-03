#!/usr/bin/env python3
"""Baseline metrics (question 7). Run after extract_events.py and rescan.py:  python3 baselines.py > baselines.md
Each metric is computed for the whole period and for sessions started in the last two ISO weeks of the data."""
from tprelude import *
HO = haystack_ops(D)
weeks = sorted({week(s['started']) for s in RM})
LAST = set(weeks[-2:])
def metrics(sel):
    """sel: predicate on a session record."""
    rm = [s for s in RM if sel(s)]; f = {s['file'] for s in rm}
    big = {s['file'] for s in rm if s['n_tool_calls'] >= 50}
    sub = {s['file'] for s in SUB if sel(s)}
    ho = [o for o in HO if o['file'] in f]
    out = []
    def add(name, a, b, note=''):
        out.append((name, f'{a} of {b}', pct(a, b), note))
    # M1 adoption beyond the prescribed flows
    noproj = lambda o: not o['project'] and not re.search(r'\bproject:', o['query'] or '')
    recall = [o for o in ho if o['flow'] == 'unattributed' and o['query'] is not None and o['how'] == 'none' and (noproj(o) or o['tc'] < 50)]
    outside_w = {o['file'] for o in ho if o['rw'] == 'write' and o['flow'] == 'other'}
    outside_any = {o['file'] for o in ho if o['flow'] == 'other'} | {o['file'] for o in recall}
    add('M1 main sessions (≥ 50 tool calls) with a Haystack write outside the prescribed flows', len(outside_w & big), len(big))
    add('M2 main sessions (≥ 50 tool calls) with any Haystack use outside the prescribed flows (write, keyed read, or recall-like search)', len(outside_any & big), len(big))
    w = [o for o in ho if o['rw'] == 'write']
    add('M3 Haystack writes outside the prescribed flows', sum(1 for o in w if o['flow'] == 'other'), len(w))
    okp = [o for o in ho if o['op'] == 'put' and o['src'] == 'mcp' and not o['is_error']]
    types = collections.Counter(o['put'].get('type') for o in okp)
    out.append(('M4 distinct document types in successful MCP puts', str(len(types)), '', ', '.join(f'{k} {v}' for k, v in types.most_common())))
    # M5 memory read early
    early = set()
    for o in D.ops:
        if o['file'] in f and o['data'] and o['tc'] is not None and o['tc'] < 25:
            if (o['service'] == 'haystack' and o['op'] in ('get', 'search', 'retrieve')) or o['service'] == 'chronicle' or (o['service'] == 'manure' and o['op'] in ('search', 'list', 'list_artifacts', 'info', 'get_artifact', 'get_manifest', 'fetch', 'fetch_artifact')):
                early.add(o['file'])
    add('M5 main sessions (≥ 50 tool calls) with a memory read (any of the three) among the first 25 tool calls', len(early & big), len(big))
    # M6 first put error
    puts = [o for o in ho if o['op'] == 'put' and o['src'] == 'mcp']
    by = collections.defaultdict(list)
    for o in puts: by[o['file']].append(o)
    add('M6 sessions whose first MCP `put` failed', sum(1 for l in by.values() if l[0]['is_error']), len(by))
    add('M6b MCP `put` calls that failed', sum(1 for o in puts if o['is_error']), len(puts))
    gets = [o for o in ho if o['op'] == 'get' and o['src'] == 'mcp']
    add('M7 MCP `get` calls answered not-found (existence probes)', sum(1 for o in gets if o['is_error'] and o['result'].startswith('error not-found')), len(gets))
    # M8 provenance in haystack
    prov = re.compile(r'session|host|cwd|path|repo|branch|commit|worktree|project', re.I)
    add('M8 successful MCP puts with a provenance-like field name (session, host, cwd, path, repo, branch, commit, worktree, project)', sum(1 for o in okp if any(prov.search(k) for k in o['put'].get('field_keys') or [])), len(okp))
    add('M8b … with a field name containing `session`', sum(1 for o in okp if any('session' in k.lower() for k in o['put'].get('field_keys') or [])), len(okp))
    # M9 manure metadata
    ups = [o for o in D.ops if o['service'] == 'manure' and o['op'] in ('upload', 'upload_artifact') and o['file'] in f]
    def meta(o, keys):
        if o['src'] == 'mcp': return any(o['a'].get(k) for k in keys)
        m = {'tags': 'tag', 'project_path': 'project-path', 'hostname': 'hostname'}
        return any(m[k] in o['inv']['optvals'] for k in keys)
    add('M9 Manure uploads with tags, project path or hostname', sum(1 for o in ups if meta(o, ('tags', 'project_path', 'hostname'))), len(ups))
    add('M9b Manure uploads with a project path', sum(1 for o in ups if meta(o, ('project_path',))), len(ups))
    add('M9c Manure uploads through MCP rather than the CLI', sum(1 for o in ups if o['src'] == 'mcp'), len(ups))
    # M10 chronicle
    named = {s['file'] for s in rm if s['sys_lists_chronicle'] and s['n_tool_calls'] >= 50}
    cu = {o['file'] for o in D.ops if o['service'] == 'chronicle' and o['data']}
    add('M10 main sessions (≥ 50 tool calls, server named in the prompt) with Chronicle data use', len(cu & named), len(named))
    ss = [o for o in D.ops if o['service'] == 'chronicle' and o['op'] == 'search_sessions' and o['file'] in f]
    add('M10b Chronicle searches with a scope or filter (project, dates, tags, branch, session IDs)', sum(1 for o in ss if any(o['a'].get(k) for k in ('project', 'after', 'before', 'tags', 'branch', 'sessionIds', 'producerSessionIds'))), len(ss))
    # M11 tool_search
    ts = [e for e in D.tool_searches if e['service'] == 'haystack' and e['file'] in f]
    add('M11 tool_search calls naming haystack that loaded no Haystack tool', sum(1 for e in ts if 'mcp__haystack__' not in (e['result'] or '')), len(ts))
    ms = {o['file'] for o in ho if o['src'] == 'mcp'}
    hr = {e['file'] for e in ts if 'mcp__haystack__retrieve' in (e['result'] or '')}
    add('M11b sessions with Haystack MCP use in which `retrieve` was ever loaded', len(hr & ms), len(ms))
    # M12 subagents
    su = set().union(*(use[sv]['data'] for sv in SVC)) & sub
    add('M12 subagent sessions with real data use of any of the three (CLI)', len(su), len(sub))
    return out
allp = metrics(lambda s: True)
last = metrics(lambda s: s['started'] and week(s['started']) in LAST)
print(f"Whole period: sessions started {min(s['started'] for s in RM)[:10]} to {max(s['started'] for s in RM)[:10]}. Last two ISO weeks: {', '.join(sorted(LAST))}.\n")
T([[a[0], a[1], a[2], b[1], b[2], a[3]] for a, b in zip(allp, last)], ['metric', 'whole period', 'share', 'last two weeks', 'share', 'detail (whole period)'])

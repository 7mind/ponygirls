#!/usr/bin/env python3
"""Tables of questions 4 (Manure), 5 (Chronicle) and 6 (subagents). Counts only."""
from tprelude import *
HO = haystack_ops(D)
H('4a. Manure: operations')
MO = [o for o in D.ops if o['service'] == 'manure']
c = collections.Counter((o['op'], o['src'], o['kind']) for o in MO)
e_ = collections.Counter((o['op']) for o in MO if o['is_error'] and o['src'] == 'mcp')
names_ = sorted({k[0] for k in c}, key=lambda x: -sum(v for k, v in c.items() if k[0] == x))
T([[op, c.get((op, 'mcp', 'main'), 0), e_.get(op, 0), c.get((op, 'cli', 'main'), 0), c.get((op, 'cli', 'subagent'), 0)] for op in names_],
  ['tool / subcommand', 'MCP (main)', 'MCP errors', 'real CLI (main)', 'real CLI (subagent)'])
UP = ('upload', 'upload_artifact')
print(f"Sessions: MCP {len({o['file'] for o in MO if o['src']=='mcp'})} main; real CLI {len({o['file'] for o in MO if o['src']=='cli' and o['kind']=='main'})} main, {len({o['file'] for o in MO if o['src']=='cli' and o['kind']=='subagent'})} subagent; "
      f"sessions with an upload by either route: {len({o['file'] for o in MO if o['op'] in UP and o['kind']=='main'})} main, {len({o['file'] for o in MO if o['op'] in UP and o['kind']=='subagent'})} subagent; "
      f"main sessions using both routes: {len({o['file'] for o in MO if o['src']=='mcp'} & {o['file'] for o in MO if o['src']=='cli'})}.\n")
wk_ = collections.Counter((week(o['ts']), o['src']) for o in MO if o['op'] in UP and o['kind'] == 'main')
T([[w, wk_.get((w, 'mcp'), 0), wk_.get((w, 'cli'), 0)] for w in sorted({k[0] for k in wk_})], ['ISO week', 'MCP uploads (main)', 'CLI uploads (main)'])

H('4b. Uploads: access, metadata, kind of source')
def up_rec(o):
    if o['src'] == 'mcp':
        a = o['a']
        return {'access': a.get('access'), 'hostname': bool(a.get('hostname')), 'project_path': bool(a.get('project_path')), 'tags': bool(a.get('tags')),
                'expires': a.get('expires_in_s') is not None, 'name': bool(a.get('name')), 'path': a.get('local_path') or '', 'fresh': False}
    v = o['inv']['optvals']; w = o['inv']['words']; op = o['inv']['opts']
    return {'access': (v.get('access') or ['(missing)'])[0], 'hostname': 'hostname' in v, 'project_path': 'project-path' in v, 'tags': 'tag' in v,
            'expires': 'expires-in' in v, 'name': 'name' in v, 'path': w[1] if len(w) > 1 else '', 'fresh': 'fresh' in op}
ups = [(o, up_rec(o)) for o in MO if o['op'] in UP]
rows = []
for label, sel in (('MCP, main', lambda o: o['src'] == 'mcp'), ('CLI, main', lambda o: o['src'] == 'cli' and o['kind'] == 'main'), ('CLI, subagent', lambda o: o['src'] == 'cli' and o['kind'] == 'subagent'), ('all', lambda o: True)):
    l = [(o, r) for o, r in ups if sel(o)]
    n = len(l)
    ac = collections.Counter(('variable' if '$' in (r['access'] or '') else r['access']) for o, r in l)
    rows.append([label, n, ', '.join(f'{k} {v}' for k, v in ac.most_common())] + [n_pct(sum(1 for o, r in l if r[k]), n) for k in ('name', 'tags', 'project_path', 'hostname', 'expires')] +
                [n_pct(sum(1 for o, r in l if not (r['tags'] or r['project_path'] or r['hostname'])), n)])
T(rows, ['route', 'uploads', 'access', 'with name', 'with tags', 'with project path', 'with hostname', 'with expiry', 'no tags, project path or hostname'])
def kind_of(p):
    if not p or '$' in p: return 'path in a shell variable'
    if os.path.isdir(p): return 'directory (exists now)'
    ext = os.path.splitext(p.rstrip('/'))[1].lower()
    if ext: return 'file ' + ext
    return 'no extension, path gone (directory or file)' if not os.path.exists(p) else 'file without extension'
kc = collections.Counter((('MCP' if o['src'] == 'mcp' else 'CLI ' + o['kind']), kind_of(r['path'])) for o, r in ups)
kinds = sorted({k[1] for k in kc}, key=lambda x: -sum(v for k, v in kc.items() if k[1] == x))
T([[k, kc.get(('MCP', k), 0), kc.get(('CLI main', k), 0), kc.get(('CLI subagent', k), 0)] for k in kinds], ['source', 'MCP', 'CLI main', 'CLI subagent'])
ec = collections.Counter()
for o, r in ups:
    if o['src'] == 'mcp' and o['is_error']:
        m = re.search(r'"code":\s*"([^"]+)"', o['result']); ec[m.group(1) if m else 'other'] += 1
print('MCP upload errors by code: ' + (', '.join(f'{k} {v}' for k, v in ec.most_common()) or 'none') + f" ({sum(ec.values())} of {sum(1 for o, r in ups if o['src']=='mcp')}).")
cli_up = [o for o, r in ups if o['src'] == 'cli']
ce = collections.Counter()
for o in cli_up:
    m = re.search(r'\b(source-changed|unavailable|missing-credentials|bad-envelope|not-found|unauthorized|forbidden|too-large|payload-too-large|timeout|conflict)\b', o['result'])
    if m: ce[m.group(1)] += 1
print(f"CLI upload commands whose output (first 3,000 characters) shows a fault code: " + (', '.join(f'{k} {v}' for k, v in ce.most_common()) or 'none') + f" (of {len(cli_up)}; a lower bound, since the output is that of the whole shell command).")
print(f"CLI uploads with `--fresh`: {sum(1 for o, r in ups if r['fresh'])}; with `--json`: {sum(1 for o in cli_up if 'json' in o['inv']['opts'])}.")
per = collections.Counter(o['file'] for o, r in ups)
vals = sorted(per.values())
print(f"Uploads per uploading session: median {statistics.median(vals)}, maximum {vals[-1]}; the three heaviest sessions hold {pct(sum(vals[-3:]), sum(vals))} of all uploads.")
dels = [o for o in MO if o['op'] in ('delete', 'delete_artifact')]
print(f"Deletions: {len(dels)} in {len({o['file'] for o in dels})} sessions (a republish cycle: upload, delete the previous one).\n")
cg = collections.Counter((D.S[o['file']]['cwd_group'], o['kind']) for o, r in ups)
T([[k, cg.get((k, 'main'), 0), cg.get((k, 'subagent'), 0)] for k in ('this repository', 'parent directory of this repository', 'elsewhere')], ['uploads by working directory', 'main', 'subagent'])

H('4c. Manure reads')
RD = ('search', 'list', 'list_artifacts', 'info', 'get_artifact', 'get_manifest', 'fetch', 'fetch_artifact')
byf = collections.defaultdict(list)
for o in MO: byf[o['file']].append(o)
role = collections.Counter(); rs_sessions = collections.defaultdict(set)
for f, l in byf.items():
    l.sort(key=lambda o: o['idx'])
    for i, o in enumerate(l):
        if o['op'] not in RD: continue
        prev_up = next((x for x in reversed(l[:i]) if x['op'] in UP and o['tc'] - x['tc'] <= 15), None)
        if prev_up is not None: r = 'within 15 tool calls after own upload (check of the upload)'
        elif o['op'] in ('search', 'list', 'list_artifacts'): r = 'catalogue search or listing, no upload just before'
        else: r = 'read of an artifact, no upload just before'
        role[(r, 'MCP' if o['src'] == 'mcp' else 'CLI', o['kind'])] += 1; rs_sessions[r].add(f)
rs = sorted({k[0] for k in role})
T([[r, role.get((r, 'MCP', 'main'), 0), role.get((r, 'CLI', 'main'), 0), role.get((r, 'CLI', 'subagent'), 0), len(rs_sessions[r])] for r in rs], ['role of the read', 'MCP main', 'CLI main', 'CLI subagent', 'sessions'])
se = [o for o in MO if o['op'] == 'search']
def mshape(q):
    out = [n for n, rx in (('tag:', r'\btag:'), ('project:', r'\bproject:'), ('hostname:', r'\bhostname:'), ('access: state: expired:', r'\b(access|state|expired):'), ('sort: direction:', r'\b(sort|direction):'), ('mode:', r'\bmode:')) if re.search(rx, q)]
    if re.search(r'\w', re.sub(r'\b[a-z]+:("[^"]*"|\S+)', ' ', q)): out.append('free text')
    return out
c = collections.Counter(x for o in se for x in mshape((o['a'].get('query') or '') if o['src'] == 'mcp' else ' '.join(o['inv']['words'][1:])))
print(f"Manure searches (MCP {sum(1 for o in se if o['src']=='mcp')}, CLI main {sum(1 for o in se if o['src']=='cli' and o['kind']=='main')}, CLI subagent {sum(1 for o in se if o['kind']=='subagent')}) by attribute used: " + ', '.join(f'{k} {v}' for k, v in c.most_common()) + '.')
cg = collections.Counter((D.S[o['file']]['cwd_group'], o['kind']) for o in se)
print('Manure searches by working directory: ' + ', '.join(f'{k[0]} ({k[1]}) {v}' for k, v in cg.most_common()) + f"; sessions: {len({o['file'] for o in se})}.")
ms = {o['file'] for o in MO if o['kind'] == 'main' and o['data']}
early = {o['file'] for o in MO if o['kind'] == 'main' and o['op'] in RD and o['tc'] < 25}
print(f"Main sessions with a Manure read among the first 25 tool calls: {len(early)}.\n")
l = [o for o in MO if o['op'] in UP and o['frac'] is not None and o['kind'] == 'main']
c = collections.Counter(bucket(o['frac']) for o in l)
print('Position of uploads in main sessions: ' + ', '.join(f'{b} {n_pct(c.get(b,0), len(l))}' for b in ('first tenth', 'middle', 'last tenth')) + '.\n')

H('5a. Chronicle: operations')
CO = [o for o in D.ops if o['service'] == 'chronicle']
c = collections.Counter((o['op'], o['src'], o['kind']) for o in CO); e_ = collections.Counter(o['op'] for o in CO if o['is_error'] and o['src'] == 'mcp')
names_ = sorted({k[0] for k in c}, key=lambda x: -sum(v for k, v in c.items() if k[0] == x))
T([[op, c.get((op, 'mcp', 'main'), 0), e_.get(op, 0), c.get((op, 'cli', 'main'), 0), c.get((op, 'cli', 'subagent'), 0)] for op in names_], ['tool / subcommand', 'MCP (main)', 'MCP errors', 'real CLI (main)', 'real CLI (subagent)'])
ss = [o for o in CO if o['op'] == 'search_sessions']
c = collections.Counter(o['a'].get('mode') or '(default)' for o in ss)
print('search_sessions modes: ' + ', '.join(f'{k} {v}' for k, v in c.most_common()) + '.\n')
flt = collections.Counter()
SC = ('project', 'after', 'before', 'tags', 'branch', 'sessionIds', 'producerSessionIds')
for o in ss:
    a = o['a']
    for k in SC + ('responseFormat',):
        if a.get(k) not in (None, [], ''): flt[k] += 1
    if not any(a.get(k) for k in SC): flt['no scope or filter at all'] += 1
    if '"' in (a.get('query') or ''): flt['quoted phrase in the query'] += 1
T([[k, v, pct(v, len(ss))] for k, v in flt.most_common()], ['search_sessions argument', 'calls', 'share'])
own = sum(1 for o in CO if o['src'] == 'mcp' and (o['a'].get('producerSessionIds') or o['a'].get('sessionIds')))
print(f"Calls scoped by `producerSessionIds` or `sessionIds` (recall of the own or a named session): {own}. Calls with `tags`: {flt.get('tags', 0)}; `list_facets` or `search_tags` calls: {sum(1 for o in CO if o['op'] in ('list_facets', 'search_tags'))}.")
emp = sum(1 for o in ss if not o['is_error'] and (o['result_len'] or 0) < 200); cap = sum(1 for o in ss if not o['is_error'] and (o['result_len'] or 0) >= 20000)
print(f"search_sessions results: empty (under 200 characters) {n_pct(emp, len(ss))}; 20,000 characters or more (at an output limit) {n_pct(cap, len(ss))}; errors {sum(1 for o in ss if o['is_error'])}.")
ec = collections.Counter()
for o in CO:
    if o['is_error']:
        m = re.search(r'code"?:\s*"([^"]+)"', o['result']); ec[(o['op'], m.group(1) if m else 'other')] += 1
print('Errors: ' + ', '.join(f'{k[0]} `{k[1]}` {v}' for k, v in ec.most_common()) + '.')
bys = collections.defaultdict(list)
for o in CO:
    if o['data']: bys[o['file']].append(o)
deep = sum(1 for f, l in bys.items() if any(o['op'] in ('get_session', 'get_chunks', 'get_messages', 'read_message_context') for o in l))
print(f"Sessions with Chronicle data use: {len(bys)}; sessions that went past search into a transcript (get_session, get_chunks, get_messages, read_message_context): {deep}; "
      f"searches per using session: median {statistics.median(sum(1 for o in l if o['op']=='search_sessions') for l in bys.values())}.")
l = [o for o in CO if o['src'] == 'mcp' and o['frac'] is not None]
c = collections.Counter(bucket(o['frac']) for o in l)
print('Position of Chronicle MCP calls: ' + ', '.join(f'{b} {n_pct(c.get(b,0), len(l))}' for b in ('first tenth', 'middle', 'last tenth')) + f"; within the first 25 tool calls: {sum(1 for o in l if o['tc'] < 25)} calls in {len({o['file'] for o in l if o['tc'] < 25})} sessions.\n")
cg = collections.Counter(cwd_label(D.S[f]['cwd']) for f in bys)
T([[k, v, pct(v, sum(cg.values()))] for k, v in cg.most_common()], ['working directory of main sessions with Chronicle data use', 'sessions', 'share'])
for sv in ('chronicle', 'manure'):
    l = [e for e in D.tool_searches if e['service'] == sv]
    c = collections.Counter(ts_outcome(e, sv) for e in l)
    mf = {o['file'] for o in D.ops if o['service'] == sv and o['src'] == 'mcp'}
    nf = {e['file'] for e in l} - mf
    print(f"tool_search naming {sv}: {len(l)} calls in {len({e['file'] for e in l})} sessions: " + ', '.join(f'{k} {v}' for k, v in c.most_common()) + f"; sessions with such a search and no MCP call of the service: {len(nf)}.")
both = {o['file'] for o in CO if o['data']} & {o['file'] for o in HO if o['kind'] == 'main'}
print(f"Sessions with Chronicle data use that also used Haystack: {len(both)}.\n")

H('6. Subagent sessions: real CLI use')
rows = []
for sv in SVC:
    l = [o for o in D.ops if o['service'] == sv and o['kind'] == 'subagent']
    fs = {o['file'] for o in l}
    gov = {D.S[f].get('governing_id') for f in fs}
    cg = collections.Counter(D.S[f]['cwd_group'] for f in fs)
    c = collections.Counter(o['op'] for o in l)
    rows.append([sv, len(l), len(fs), pct(len(fs), len(SUB)), len(gov), cg.get('this repository', 0), cg.get('parent directory of this repository', 0), cg.get('elsewhere', 0), ', '.join(f'{k} {v}' for k, v in c.most_common(6))])
T(rows, ['service', 'real CLI invocations', 'subagent sessions', 'share of subagent sessions', 'governing main sessions', 'sessions in this repository', 'in its parent directory', 'elsewhere', 'subcommands'])
rows = []
for sv in SVC:
    l = [o for o in D.ops if o['service'] == sv and o['kind'] == 'subagent' and o['data']]
    for grp in ('this repository', 'parent directory of this repository', 'elsewhere'):
        ll = [o for o in l if D.S[o['file']]['cwd_group'] == grp]
        if ll: rows.append([sv, grp, len(ll), len({o['file'] for o in ll}), ', '.join(f'{k} {v}' for k, v in collections.Counter(o['op'] for o in ll).most_common(6))])
T(rows, ['service', 'working directory', 'data operations', 'sessions', 'subcommands'])
sp = {s['file'] for s in SUB if s['sys_haystack_prose']}
print(f"Subagent sessions with the prose in the system prompt: {len(sp)}; of them with real CLI data use: haystack {len(use['haystack']['data'] & sp)}, manure {len(use['manure']['data'] & sp)}, chronicle {len(use['chronicle']['data'] & sp)}.")
hsub = [o for o in HO if o['kind'] == 'subagent']
print('Haystack CLI data operations of subagents by flow: ' + ', '.join(f'{k} {v}' for k, v in collections.Counter(o['flow'] for o in hsub).most_common()) + '.')
wk_ = collections.Counter(week(D.S[f]['started']) for f in {o['file'] for o in D.ops if o['kind'] == 'subagent' and o['data']})
print('Subagent sessions with real CLI data use by week of start: ' + ', '.join(f'{k} {v}' for k, v in sorted(wk_.items())) + '.')
hh = collections.Counter((i['service']) for i in D.cli_invocations if i['kind'] == 'subagent' and i['verdict'] == 'help-or-version')
first_help = 0; n = 0
for sv in SVC:
    for f in {o['file'] for o in D.ops if o['kind'] == 'subagent' and o['service'] == sv}:
        n += 1
        fi = min(o['idx'] for o in D.ops if o['file'] == f and o['service'] == sv)
        if any(i['file'] == f and i['service'] == sv and i['verdict'] == 'help-or-version' and i['idx'] <= fi for i in D.cli_invocations): first_help += 1
print(f"Subagent (session, service) pairs with real CLI use: {n}; a help lookup of that CLI came before the first real invocation in {first_help}.\n")

#!/usr/bin/env python3
"""Tables of question 3 (Haystack). Counts only; the detail of uses outside the prescribed flows goes to
private-outside-uses.txt (private, not for the report)."""
from tprelude import *
HO = haystack_ops(D)
HM = [o for o in HO if o['kind'] == 'main']
H('3a. Haystack: operations by tool')
c = collections.Counter((o['op'], o['src'], o['kind']) for o in D.ops if o['service'] == 'haystack')
e_ = collections.Counter((o['op'], o['src'], o['kind']) for o in D.ops if o['service'] == 'haystack' and o['is_error'] and o['src'] == 'mcp')
opsn = sorted({k[0] for k in c}, key=lambda x: -sum(v for k, v in c.items() if k[0] == x))
T([[op, c.get((op, 'mcp', 'main'), 0), e_.get((op, 'mcp', 'main'), 0), c.get((op, 'cli', 'main'), 0), c.get((op, 'cli', 'subagent'), 0)] for op in opsn],
  ['tool / subcommand', 'MCP calls (main)', 'of them errors', 'real CLI (main)', 'real CLI (subagent)'])
print(f"Sessions: MCP {len({o['file'] for o in HO if o['src']=='mcp'})} main; real CLI data use {len({o['file'] for o in HO if o['src']=='cli' and o['kind']=='main'})} main, "
      f"{len({o['file'] for o in HO if o['src']=='cli' and o['kind']=='subagent'})} subagent.\n")

puts = [o for o in HO if o['op'] == 'put' and o['src'] == 'mcp']
H('3b. `put` (MCP, n=%d): type, project, creation or update' % len(puts))
c = collections.Counter(o['put'].get('type') for o in puts); ce = collections.Counter(o['put'].get('type') for o in puts if o['is_error'])
cs = collections.defaultdict(set)
for o in puts: cs[o['put'].get('type')].add(o['file'])
T([[k, v, ce[k], len(cs[k])] for k, v in c.most_common()], ['document type', 'puts', 'errors', 'sessions'])
c = collections.Counter(('project A (the prescribed one)' if (o['key'] or '').startswith('corporate-activity:') else 'another project') for o in puts)
T([[k, v] for k, v in c.most_common()], ['project', 'puts'])
c = collections.Counter(('creation (expected_revision 0)' if str(o['a']['expected_revision']) == '0' else 'update (expected_revision ≥ 1)', bool(o['is_error'])) for o in puts)
T([[k, c[(k, False)], c[(k, True)]] for k in ('creation (expected_revision 0)', 'update (expected_revision ≥ 1)')], ['kind', 'succeeded', 'failed'])
okp = [o for o in puts if not o['is_error']]
print(f"Distinct keys written successfully: {len({o['key'] for o in okp})}; put sessions: {len({o['file'] for o in puts})}; "
      f"median puts per put session: {statistics.median(collections.Counter(o['file'] for o in puts).values())}.\n")
fk = collections.Counter()
for o in okp:
    for k in o['put'].get('field_keys') or []: fk[k] += 1
prov = re.compile(r'session|host|cwd|path|repo|branch|commit|worktree|project', re.I)
pk = [(k, v) for k, v in fk.most_common() if prov.search(k)]
print(f"Names of top-level `fields` in successful puts: {len(fk)} distinct. Provenance-like names (match session, host, cwd, path, repo, branch, commit, worktree, project): "
      + (', '.join(f'`{k}` {v}' for k, v in pk[:12]) or 'none') + f". Successful puts with at least one such field: {sum(1 for o in okp if any(prov.search(k) for k in o['put'].get('field_keys') or []))} of {len(okp)}; "
      f"with a field whose name contains `session`: {sum(1 for o in okp if any('session' in k.lower() for k in o['put'].get('field_keys') or []))}; `host`: {sum(1 for o in okp if any('host' in k.lower() for k in o['put'].get('field_keys') or []))}.\n")
T([[f'`{k}`', v] for k, v in fk.most_common(14)], ['most frequent top-level field name', 'successful puts'])
sz = sorted(o['put']['doc_len'] for o in okp)
print(f"Size of `document_json` in successful puts (characters): median {sz[len(sz)//2]}, 90th percentile {sz[int(len(sz)*.9)]}, maximum {sz[-1]}.\n")

H('3c. `put` faults')
def fault(o):
    r = o['result']
    r = re.sub(r'[0-9a-f]{8}-[0-9a-f-]{20,}', 'UUID', r); r = re.sub(r'\b[\w-]+:[\w-]{8,}', 'KEY', r)
    return r.strip().split('\n')[0][:120]
c = collections.Counter(fault(o) for o in puts if o['is_error'])
d = collections.defaultdict(list)
for o in puts:
    if o['is_error']: d[fault(o)].append(o['ts'][:10])
T([[f'`{k}`', v, min(d[k]), max(d[k])] for k, v in c.most_common()], ['fault text (first line)', 'n', 'first seen', 'last seen'])
by = collections.defaultdict(list)
for o in puts: by[o['file']].append(o)
first_err = sum(1 for f, l in by.items() if l[0]['is_error'])
before = []
for f, l in by.items():
    n = 0
    for o in l:
        if o['is_error']: n += 1
        else: break
    before.append(n if any(not o['is_error'] for o in l) else None)
never = sum(1 for b in before if b is None)
bb = collections.Counter(b for b in before if b is not None)
print(f"Sessions with a put: {len(by)}. First put of the session failed: {n_pct(first_err, len(by))}. Sessions that never succeeded: {never}. "
      f"Failed attempts before the first success: " + ', '.join(f'{k} failures: {v} sessions' for k, v in sorted(bb.items())) + '.\n')
same = new = none_ = 0; fixed_ok = 0
for f, l in by.items():
    for i, o in enumerate(l):
        if not o['is_error']: continue
        nxt = next((x for x in l[i+1:] if x['key'] == o['key']), None)
        if nxt is None: none_ += 1
        elif nxt['a']['request_id'] == o['a']['request_id']: same += 1
        else: new += 1
        if nxt is not None and not nxt['is_error']: fixed_ok += 1
nerr = sum(1 for o in puts if o['is_error'])
print(f"After a failed put ({nerr}): the next put of the same key used a new request ID: {new}; reused the request ID: {same}; "
      f"no further MCP put of that key in the session: {none_}. The immediately following attempt succeeded: {fixed_ok}.\n")
std = sorted(['description', 'fields', 'human-attention', 'importance', 'links', 'status', 'tags', 'title', 'type'])
ek = collections.Counter(sorted(o['put'].get('top_keys') or []) == std for o in puts if o['is_error'])
ln = collections.Counter(bool(o['put'].get('n_links')) for o in puts if o['is_error'])
lo = collections.Counter(bool(o['put'].get('n_links')) for o in okp)
print(f"Failed puts whose document had exactly the nine standard members: {ek.get(True, 0)}; other member sets: {ek.get(False, 0)}. "
      f"Failed puts with a non-empty `links`: {ln.get(True, 0)} of {nerr}; successful puts with a non-empty `links`: {lo.get(True, 0)} of {len(okp)}.\n")
rid = collections.Counter()
for o in puts:
    r = str(o['a']['request_id'] or '')
    rid['UUID version 7' if re.match(r'^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$', r) else ('other UUID' if re.match(r'^[0-9a-f-]{36}$', r) else 'not a UUID')] += 1
lk = collections.Counter()
for l in by.values():
    for i, o in enumerate(l):
        if o['is_error'] and 'invalid' in o['result']:
            nxt = next((x for x in l[i+1:] if x['key'] == o['key']), None)
            if nxt is not None: lk[(bool(o['put'].get('n_links')), bool(nxt['put'].get('n_links')), not nxt['is_error'])] += 1
print(f"Retries after an invalid-document fault whose first attempt had links: {sum(v for k, v in lk.items() if k[0])}; of them the retry dropped all links: {sum(v for k, v in lk.items() if k[0] and not k[1])}; kept links and succeeded: {sum(v for k, v in lk.items() if k[0] and k[1] and k[2])}.\n")
print('Request IDs of MCP puts: ' + ', '.join(f'{k} {v}' for k, v in rid.most_common()) + '.')
# where does the agent get a UUIDv7: a bash call within the 3 tool calls before the put?
cp = [o for o in HO if o['op'] == 'put' and o['src'] == 'cli']
c = collections.Counter((o['kind'], o['flow'], 'creation' if o.get('cli_rev') == '0' else ('update' if (o.get('cli_rev') or '').isdigit() else 'revision in a variable')) for o in cp)
print()
T([[*k, v] for k, v in sorted(c.items())], ['CLI puts: kind', 'flow', 'creation or update', 'n'])
print(f"CLI puts with `--request-id` given: {sum(1 for o in cp if 'request-id' in o['inv']['opts'])} of {len(cp)}.\n")

gets = [o for o in HO if o['op'] == 'get' and o['src'] == 'mcp']
H('3d. `get` (MCP, n=%d)' % len(gets))
def gcode(o):
    r = o['result']
    m = re.match(r'error ([a-z-]+):', r)
    return m.group(1) if m else ('transport (502 or fetch failed)' if re.search(r'502|fetch failed', r) else 'other')
c = collections.Counter(gcode(o) for o in gets if o['is_error'])
T([['success', len(gets) - sum(c.values()), pct(len(gets) - sum(c.values()), len(gets))]] + [[k, v, pct(v, len(gets))] for k, v in c.most_common()], ['outcome', 'n', 'share'])
byf = collections.defaultdict(list)
for o in HO: byf[o['file']].append(o)
role = collections.Counter(); role_nf = collections.Counter()
for f, l in byf.items():
    l.sort(key=lambda o: (o['idx']))
    for i, o in enumerate(l):
        if o['op'] != 'get' or o['src'] != 'mcp': continue
        prev = next((x for x in reversed(l[:i]) if x.get('key') == o['key']), None)
        nxt = next((x for x in l[i+1:] if x.get('key') == o['key'] and x['op'] in WRITE_OPS), None)
        anyput = next((x for x in l[i+1:] if x['op'] in WRITE_OPS and x['tc'] - o['tc'] <= 60), None)
        if 'revision' in o['a']: r = 'read of a named revision'
        elif prev is not None and prev['op'] in WRITE_OPS and not prev['is_error'] and o['tc'] - prev['tc'] <= 30: r = 'read-back after own write of the key'
        elif nxt is not None and nxt['tc'] - o['tc'] <= 200:
            r = 'before own write of the same key: existence probe (not-found)' if (o['is_error'] and gcode(o) == 'not-found') else 'before own write of the same key: read-modify-write'
        elif anyput is not None: r = 'another key, a write follows within 60 tool calls (overlap inspection)'
        else: r = 'no write nearby (recall, review or inspection)'
        o['role'] = r; role[r] += 1
        if o['is_error'] and gcode(o) == 'not-found': role_nf[r] += 1
T([[k, v, pct(v, len(gets)), role_nf[k]] for k, v in role.most_common()], ['role of the get', 'n', 'share', 'of them not-found'])
cre = [o for o in puts if str(o['a']['expected_revision']) == '0']
probed = sum(1 for o in cre if any(x['op'] == 'get' and x.get('key') == o['key'] and x['idx'] <= o['idx'] for x in byf[o['file']]))
print(f"Creations (expected_revision 0) preceded in the session by a get of the same key: {n_pct(probed, len(cre))}.")
nw = [o for o in gets if o['role'].startswith('no write nearby')]
c = collections.Counter(o['flow'] for o in nw)
print(f"Gets with no write nearby, by flow of the key: " + ', '.join(f'{k} {v}' for k, v in c.most_common()) + f"; in {len({o['file'] for o in nw})} sessions; "
      f"sessions that have such gets and no Haystack write at all: {len({o['file'] for o in nw} - {o['file'] for o in HO if o['rw'] == 'write'})}.\n")

H('3e. `search` and `retrieve` (MCP): query shape')
sr = [o for o in HO if o['op'] in ('search', 'retrieve') and o['src'] == 'mcp']
ATTR = (('type:', r'\btype:'), ('project: (in the query)', r'\bproject:'), ('tag:', r'\btag:'), ('status: or archived:', r'\b(status|archived):'),
        ('importance: or attention:', r'\b(importance|attention|human-attention):'), ('field[...]', r'\bfields?[\[.]'), ('link:', r'\blinks?:'),
        ('other attribute', r'\b(modified|created|author|title|description|key|item|sort)[a-z-]*:'))
def shape(o):
    q = o['query'] or ''
    out = [name for name, rx in ATTR if re.search(rx, q)]
    rest = re.sub(r'\b[a-z-]+(\[[^\]]*\])?:("[^"]*"|\S+)', ' ', q)
    if re.search(r'\w', re.sub(r'\b(AND|OR|NOT)\b', ' ', rest)): out.append('free text')
    if re.search(r'\b(OR|AND|NOT)\b', q): out.append('Boolean operators')
    if '"' in rest: out.append('quoted phrase')
    return out
names = [a[0] for a in ATTR] + ['free text', 'Boolean operators', 'quoted phrase']
rows = []
for op in ('search', 'retrieve'):
    l = [o for o in sr if o['op'] == op]
    c = collections.Counter(x for o in l for x in shape(o))
    rows.append([op, len(l)] + [c.get(n, 0) for n in names] + [sum(1 for o in l if o['a'].get('project')), sum(1 for o in l if set(shape(o)) <= {'free text', 'Boolean operators', 'quoted phrase'})])
hdr = ['tool', 'calls'] + names + ['`project` argument given', 'no attribute at all']
T([[h] + [r[i] for r in rows] for i, h in enumerate(hdr)][1:], ['', 'search', 'retrieve'])
c = collections.Counter(o['a'].get('mode') or '(default)' for o in sr if o['op'] == 'retrieve')
print('retrieve modes: ' + ', '.join(f'{k} {v}' for k, v in c.most_common()) + '. ', end='')
tv = collections.Counter(re.search(r'\btype:\s*"?([\w-]+)', o['query']).group(1) for o in sr if re.search(r'\btype:\s*"?([\w-]+)', o['query'] or ''))
print('Values of `type:` in queries: ' + ', '.join(f'{k} {v}' for k, v in tv.most_common()) + '.')
emp = collections.Counter(o['op'] for o in sr if not o['is_error'] and (o['result_len'] or 0) < 120)
print(f"Results shorter than 120 characters (empty result sets): search {n_pct(emp['search'], sum(1 for o in sr if o['op']=='search'))}, retrieve {n_pct(emp['retrieve'], sum(1 for o in sr if o['op']=='retrieve'))}.")
foll = collections.Counter()
for o in sr:
    l = byf[o['file']]
    foll[(o['op'], any(x['op'] in WRITE_OPS and 0 <= x['tc'] - o['tc'] <= 60 for x in l))] += 1
print(f"Followed by a Haystack write within 60 tool calls: search {n_pct(foll[('search', True)], foll[('search', True)] + foll[('search', False)])}, retrieve {n_pct(foll[('retrieve', True)], foll[('retrieve', True)] + foll[('retrieve', False)])}.\n")

H("3f. Position in the session (MCP calls of main sessions; fraction of the session's tool calls)")
rows = []
for op in ('get', 'search', 'retrieve', 'put'):
    l = [o for o in HO if o['op'] == op and o['src'] == 'mcp' and o['frac'] is not None]
    c = collections.Counter(bucket(o['frac']) for o in l)
    rows.append([op, len(l)] + [n_pct(c.get(b, 0), len(l)) for b in ('first tenth', 'middle', 'last tenth')] + [sum(1 for o in l if o['tc'] < 25), sum(1 for o in l if o['n_tc'] - o['tc'] <= 25)])
T(rows, ['tool', 'calls', 'first tenth', 'middle', 'last tenth', 'within the first 25 tool calls', 'within the last 25 tool calls'])
hs = {o['file'] for o in HM}
early = {o['file'] for o in HM if o['rw'] == 'read' and o['tc'] < 25}
print(f"Main sessions with Haystack data use: {len(hs)}; with a Haystack read among the first 25 tool calls: {len(early)} ({pct(len(early), len(RM))} of real main sessions).")
# position relative to user turns: is the haystack burst the last thing after the final user message?
U = collections.defaultdict(list)
for u in load('users.jsonl'): U[u['file']].append(u['idx'])
after_last = sum(1 for o in HM if U.get(o['file']) and o['idx'] > max(U[o['file']]))
print(f"Haystack data operations of main sessions issued after the session's last user message: {n_pct(after_last, len(HM))}.\n")

H('3g. `tool_search` and Haystack')
ts = [e for e in D.tool_searches if e['service'] == 'haystack' and e['file'] in RMf]
c = collections.Counter(ts_outcome(e) for e in ts)
T([[k, v, pct(v, len(ts))] for k, v in c.most_common()], ['outcome of a tool_search whose query names haystack', 'n', 'share'])
mcpf = collections.defaultdict(list)
for o in D.ops:
    if o['service'] == 'haystack' and o['src'] == 'mcp': mcpf[o['file']].append(o['idx'])
tsf = collections.defaultdict(list)
for e in ts: tsf[e['file']].append(e)
before_first = [sum(1 for e in tsf.get(f, []) if e['idx'] < min(ix)) for f, ix in mcpf.items()]
nocall = [f for f in tsf if f not in mcpf]
nocall_cli = [f for f in nocall if f in use['haystack']['cli']]
nocall_miss = [f for f in nocall if all(ts_outcome(e) != 'loaded tools of the service' for e in tsf[f])]
print(f"Sessions with a Haystack MCP call: {len(mcpf)}; tool_search calls naming haystack before the first call: median {statistics.median(before_first)}, "
      f"mean {statistics.mean(before_first):.2f}, maximum {max(before_first)}; sessions with none before the first call: {sum(1 for b in before_first if b == 0)}; with two or more: {sum(1 for b in before_first if b >= 2)}. "
      f"Whole session: median {statistics.median(len(tsf.get(f, [])) for f in mcpf)} such searches per session with MCP use, {sum(len(tsf.get(f, [])) for f in mcpf)} in total "
      f"for {sum(len(v) for v in mcpf.values())} MCP calls.\n")
print(f"Sessions in which a tool_search named haystack and no Haystack MCP call followed: {len(nocall)}; of them the search never loaded a Haystack tool: {len(nocall_miss)}; "
      f"of them with real Haystack CLI use instead: {len(nocall_cli)}.\n")
miss = [e for e in ts if ts_outcome(e) != 'loaded tools of the service']
mq = collections.Counter(('query begins with `+`' if (args_of(e) or {}).get('query', '').startswith('+') else 'plain query', ts_outcome(e)) for e in ts)
T([[*k, v] for k, v in sorted(mq.items())], ['query form', 'outcome', 'n'])
wk_ = collections.Counter((week(e['ts']), ts_outcome(e) == 'loaded tools of the service') for e in ts)
T([[w, wk_.get((w, True), 0), wk_.get((w, False), 0)] for w in sorted({k[0] for k in wk_})], ['ISO week', 'search loaded Haystack tools', 'search did not'])

H('3h. Flows: prescribed (skill drafts and evidence; GitHub accounting) against everything else')
rows = []
for kind in ('main', 'subagent'):
    for rw in ('write', 'read'):
        l = [o for o in HO if o['kind'] == kind and o['rw'] == rw]
        c = collections.Counter(o['flow'] for o in l)
        how = collections.Counter(o['how'] for o in l if o['flow'] in ('skill', 'github'))
        rows.append([kind, rw, len(l)] + [n_pct(c.get(k, 0), len(l)) for k in ('skill', 'github', 'check', 'other', 'unattributed')] +
                    [f"{how.get('type',0)+how.get('key',0)+how.get('explicit',0)} / {how.get('context',0)} / {how.get('session',0)}"])
T(rows, ['kind', 'operation', 'n', 'skill drafts and evidence', 'GitHub accounting', 'service check', 'other (outside)', 'unattributed search or variable key',
         'prescribed: by type, key or query marker / by context / by session'])
un = [o for o in HO if o['flow'] == 'unattributed' and o['query'] is not None and o['how'] == 'none']
noproj = lambda o: not o['project'] and not re.search(r'\bproject:', o['query'] or '')
c = collections.Counter((('no project restriction' if noproj(o) else 'restricted to the prescribed project'), ('within the first 50 tool calls' if o['tc'] < 50 else 'later')) for o in un)
T([[*k, v] for k, v in sorted(c.items())], ['unattributed searches: project', 'position', 'n'])
recall_like = [o for o in un if noproj(o) or o['tc'] < 50]
other = [o for o in HO if o['flow'] == 'other']
outside_sessions = {o['file'] for o in other} | {o['file'] for o in recall_like}
allr = [o for o in HO if o['rw'] == 'read' and o['kind'] == 'main']; allw = [o for o in HO if o['rw'] == 'write' and o['kind'] == 'main']
print(f"Recall-like unattributed searches (no project restriction, or within the first 50 tool calls): {len(recall_like)} in {len({o['file'] for o in recall_like})} sessions. "
      f"Operations with flow `other`: {len(other)} in {len({o['file'] for o in other})} sessions ({sum(1 for o in other if o['rw']=='write')} writes, {sum(1 for o in other if o['rw']=='read')} reads). "
      f"Sessions with any use outside the prescribed flows (`other`, or a recall-like search): {len(outside_sessions)} "
      f"({len(outside_sessions & RMf)} main = {pct(len(outside_sessions & RMf), len(RM))} of real main sessions).\n")
wo = sum(1 for o in allw if o['flow'] == 'other'); wu = sum(1 for o in allw if o['flow'] == 'unattributed')
ro = sum(1 for o in allr if o['flow'] == 'other'); rr = sum(1 for o in allr if o in recall_like); ru = sum(1 for o in allr if o['flow'] == 'unattributed')
print(f"KEY NUMBERS (main sessions). Writes outside the prescribed flows: {wo} of {len(allw)} ({pct(wo, len(allw))}); upper bound counting unattributed: {wo + wu} ({pct(wo + wu, len(allw))}). "
      f"Reads outside: {ro} `other` + {rr} recall-like searches = {ro + rr} of {len(allr)} ({pct(ro + rr, len(allr))}); upper bound counting every unattributed read: {ro + ru} ({pct(ro + ru, len(allr))}).\n")
with open(os.path.join(HERE, 'private-outside-uses.txt'), 'w') as f:
    for o in HO:
        if o['flow'] in ('other', 'unattributed'):
            s = D.S[o['file']]
            f.write('\t'.join(str(x) for x in (o['kind'], o['src'], o['op'], o['flow'], o['how'], 'recall-like' if o in recall_like else '', cwd_label(s['cwd']), o['ts'][:16], o['tc'], o['n_tc'], o.get('key') or '', (o.get('query') or '')[:160].replace('\n', ' '), o.get('project') or '', (o.get('put') or {}).get('type') or '', o['result_len'])) + '\n')

H('3i. Haystack use per session')
per = collections.Counter(o['file'] for o in HM)
vals = sorted(per.values())
print(f"Main sessions with Haystack data operations: {len(per)}; operations per session: median {statistics.median(vals)}, 90th percentile {vals[int(len(vals)*.9)]}, maximum {vals[-1]}; "
      f"the five heaviest sessions hold {pct(sum(vals[-5:]), sum(vals))} of all operations.")
rg = collections.Counter()
wr = {o['file'] for o in HM if o['rw'] == 'write'}
for f in per: rg['with a write' if f in wr else 'reads only'] += 1
print('Sessions by kind of use: ' + ', '.join(f'{k} {v}' for k, v in rg.items()) + '.')
gh = {o['file'] for o in HM if o['flow'] == 'github'}; sk = {o['file'] for o in HM if o['flow'] == 'skill'}
print(f"Sessions with skill-flow operations: {len(sk)}; with GitHub-accounting operations: {len(gh)}; with both: {len(sk & gh)}.\n")

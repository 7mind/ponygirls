#!/usr/bin/env python3
"""Tables of questions 1 (adoption) and 2 (CLI classification). Counts only."""
from tprelude import *
H('1a. Session population')
allmain = [s for s in D.sessions if s['kind'] == 'main']
T([['main session logs', len(allmain)],
   ['of them scripted-provider or model-less test sessions (excluded everywhere below)', len(allmain) - len(RM)],
   ['real main sessions', len(RM)],
   ['real main sessions with the Haystack / Manure prose in the system prompt', f"{sum(s['sys_haystack_prose'] for s in RM)} / {sum(s['sys_manure_prose'] for s in RM)}"],
   ['real main sessions whose system prompt named the server: haystack / manure / chronicle', f"{sum(s['sys_lists_haystack'] for s in RM)} / {sum(s['sys_lists_manure'] for s in RM)} / {sum(s['sys_lists_chronicle'] for s in RM)}"],
   ['subagent session logs', len(SUB)],
   ['subagent sessions with the Haystack prose in the system prompt', sum(s['sys_haystack_prose'] for s in SUB)],
   ['subagent sessions whose system prompt named any of the three servers', sum(s['sys_lists_haystack'] or s['sys_lists_manure'] or s['sys_lists_chronicle'] for s in SUB)],
   ['median / 90th percentile tool calls per real main session', f"{int(statistics.median(s['n_tool_calls'] for s in RM))} / {sorted(s['n_tool_calls'] for s in RM)[int(len(RM)*.9)]}"],
   ], ['population', 'n'])

H('1b. Sessions with at least one real use (MCP call or real CLI invocation; "data" = reads or writes stored data)')
rows = []
for sv in SVC:
    u = use[sv]
    listed = [s for s in RM if s['sys_lists_' + sv]]
    lf = {s['file'] for s in listed}
    subp = {s['file'] for s in SUB if s['sys_haystack_prose']}
    subf = {s['file'] for s in SUB}
    rows.append([sv, n_pct(len(u['any'] & RMf), len(RM)), n_pct(len(u['data'] & RMf), len(RM)), n_pct(len(u['mcp'] & RMf), len(RM)),
                 n_pct(len(u['cli'] & RMf), len(RM)), n_pct(len(u['write'] & RMf), len(RM)), n_pct(len(u['read'] & RMf), len(RM)),
                 f"{len(u['data'] & lf)} of {len(listed)} ({pct(len(u['data'] & lf), len(listed))})",
                 n_pct(len(u['any'] & subf), len(SUB)), n_pct(len(u['data'] & subf), len(SUB)),
                 f"{len(u['data'] & subp)} of {len(subp)}"])
T(rows, ['service', 'main: any use', 'main: data use', 'main: via MCP', 'main: via CLI', 'main: a write', 'main: a read',
         'main with server named in prompt: data use', 'subagent: any use (CLI)', 'subagent: data use', 'subagent with prose: data use'])
anyof = set().union(*(use[sv]['data'] for sv in SVC))
print(f"Real main sessions with data use of at least one of the three: {n_pct(len(anyof & RMf), len(RM))}; of none: {len(RM) - len(anyof & RMf)}.\n")
big = [s for s in RM if s['n_tool_calls'] >= 50]
bf = {s['file'] for s in big}
print('Restricted to real main sessions with at least 50 tool calls (n=%d): ' % len(big) + '; '.join(f"{sv} {n_pct(len(use[sv]['data'] & bf), len(big))}" for sv in SVC) + '.\n')

H('1c. By week of session start (real main sessions; data use)')
wk = collections.Counter(week(s['started']) for s in RM)
rows = []
for w in sorted(wk):
    f = {s['file'] for s in RM if week(s['started']) == w}
    rows.append([w, wk[w]] + [n_pct(len(use[sv]['data'] & f), wk[w]) for sv in SVC] + [sum(1 for s in RM if week(s['started']) == w and s['sys_lists_chronicle'])])
T(rows, ['ISO week', 'sessions', 'haystack', 'manure', 'chronicle', 'sessions with chronicle named in prompt'])
rows = []
wo = collections.Counter((week(o['ts']), o['service'], o['src']) for o in D.ops if o['kind'] == 'main' and o['data'])
for w in sorted({k[0] for k in wo}):
    rows.append([w] + [wo.get((w, sv, src), 0) for sv in SVC for src in ('mcp', 'cli')])
T(rows, ['ISO week of the operation'] + [f'{sv} {src}' for sv in SVC for src in ('MCP', 'CLI')])

H('1d. By working directory (real main sessions; data use)')
cw = collections.Counter(cwd_label(s['cwd']) for s in RM)
rows = []
for lab, n in cw.most_common():
    f = {s['file'] for s in RM if cwd_label(s['cwd']) == lab}
    rows.append([lab, n] + [n_pct(len(use[sv]['data'] & f), n) for sv in SVC])
f = {s['file'] for s in RM if s['cwd_group'] != 'this repository'}
rows.append(['**all except this repository**', len(f)] + [n_pct(len(use[sv]['data'] & f), len(f)) for sv in SVC])
T(rows, ['working directory (neutral label)', 'sessions', 'haystack', 'manure', 'chronicle'])

H('1e. By model family (dominant model of the session by assistant messages; data use)')
rows = []
for kind, pop in (('main', RM), ('subagent', SUB)):
    fam = collections.Counter(s['family'] for s in pop)
    for fa, n in fam.most_common():
        f = {s['file'] for s in pop if s['family'] == fa}
        rows.append([kind, fa, n] + [n_pct(len(use[sv]['data'] & f), n) for sv in SVC])
T(rows, ['kind', 'family', 'sessions', 'haystack', 'manure', 'chronicle'])
rows = []
for sv in SVC:
    c = collections.Counter(family(o['model']) for o in D.ops if o['service'] == sv and o['data'] and o['kind'] == 'main')
    rows.append([sv] + [c.get(k, 0) for k in ('GPT', 'Claude', 'other', 'unknown')])
T(rows, ['service: data operations in main sessions by the model that issued the call', 'GPT', 'Claude', 'other', 'unknown'])
am = collections.Counter()
for s in RM:
    for m, n in (D.P[s['file']]['models'] or {}).items(): am[family(m)] += n
print('Assistant messages in real main sessions by family: ' + ', '.join(f'{k} {v}' for k, v in am.most_common()) + '.\n')

H('2a. `cli` events: from pattern match to real use')
ev_all = collections.Counter()
for e in D.events:
    if e['class'] == 'cli': ev_all[(e['service'], e['kind'])] += 1
print(f"`cli` events: {D.cli_events}; events with no command-word invocation of any of the three CLIs (the name is an argument, a path, a "
      f"namespace, text in a file being written, a grep pattern…): {D.cli_events_no_invocation}, of which {D.cli_mentions} contain "
      f"`<cli> <subcommand>` inside prose, a quoted script or a wrapper function (not counted as use); command-word invocations: {len(D.cli_invocations)}.\n")
vc = collections.Counter((i['service'], i['kind'], i['verdict']) for i in D.cli_invocations)
verd = ['real', 'help-or-version', 'local-or-test-server', 'url-in-unresolved-variable', 'dev-binary', 'explicit-credentials', 'not-a-subcommand']
rows = []
for sv in SVC:
    for kind in ('main', 'subagent'):
        rows.append([sv, kind, ev_all[(sv, kind)]] + [vc.get((sv, kind, v), 0) for v in verd])
rows.append(['**total**', '', sum(ev_all.values())] + [sum(v2 for (a, b, c), v2 in vc.items() if c == v) for v in verd])
T(rows, ['service', 'kind', 'pattern-matched events'] + [v for v in verd])

H('2b. Real CLI invocations by subcommand')
for sv in SVC:
    c = collections.Counter((i['sub'], i['kind']) for i in D.cli_invocations if i['service'] == sv and i['verdict'] == 'real')
    subs = sorted({k[0] for k in c}, key=lambda x: -(c.get((x, 'main'), 0) + c.get((x, 'subagent'), 0)))
    T([[s_, c.get((s_, 'main'), 0), c.get((s_, 'subagent'), 0)] for s_ in subs] or [['(none)', 0, 0]], [sv + ' subcommand', 'main', 'subagent'])
rows = []
for sv in SVC:
    for kind in ('main', 'subagent'):
        c = collections.Counter(D.S[i['file']]['cwd_group'] for i in D.cli_invocations if i['service'] == sv and i['verdict'] == 'real' and i['kind'] == kind)
        n = len({i['file'] for i in D.cli_invocations if i['service'] == sv and i['verdict'] == 'real' and i['kind'] == kind})
        rows.append([sv, kind, n, c.get('this repository', 0), c.get('parent directory of this repository', 0), c.get('elsewhere', 0)])
T(rows, ['real CLI invocations by working directory', 'kind', 'sessions', 'this repository', 'parent directory', 'elsewhere'])
hc = collections.Counter((i['service'], i['kind']) for i in D.cli_invocations if i['verdict'] == 'help-or-version')
hs = collections.Counter()
for k in {(i['service'], i['kind'], i['file']) for i in D.cli_invocations if i['verdict'] == 'help-or-version'}: hs[k[:2]] += 1
T([[sv, kind, hc[(sv, kind)], hs[(sv, kind)]] for sv in SVC for kind in ('main', 'subagent')], ['help lookups (`--help`, `help`, bare command)', 'kind', 'invocations', 'sessions'])

ex = collections.Counter((i['service'], i['kind']) for i in D.cli_invocations if i['verdict'] == 'real' and (i['url'] == 'remote'))
tot = collections.Counter((i['service'], i['kind']) for i in D.cli_invocations if i['verdict'] == 'real')
print('Real invocations that carried the service URL explicitly (`--url` or `<SERVICE>_URL=` in front of the command): ' + ', '.join(f'{k[0]} {k[1]} {v} of {tot[k]}' for k, v in sorted(ex.items())) + '.\n')

H('1f. Model family, controlled for session size and period (real main sessions with at least 50 tool calls; data use)')
rows = []
for per, sel in (('weeks 43-46', lambda s: week(s['started']) <= '2026-W46'), ('weeks 47-49', lambda s: week(s['started']) >= '2026-W47')):
    for fa in ('GPT', 'Claude'):
        pop = [s for s in RM if s['n_tool_calls'] >= 50 and s['family'] == fa and sel(s)]
        f = {s['file'] for s in pop}
        rows.append([per, fa, len(pop)] + [n_pct(len(use[sv]['data'] & f), len(pop)) for sv in SVC])
T(rows, ['period', 'family', 'sessions', 'haystack', 'manure', 'chronicle'])

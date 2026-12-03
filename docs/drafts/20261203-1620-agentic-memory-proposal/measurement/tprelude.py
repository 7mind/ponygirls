"""Shared set-up of the table scripts (tables1.py … tables4.py)."""
import sys, statistics
from ops import *
from hayflow import haystack_ops, READ_OPS, WRITE_OPS, query_flow
D = Data()
RM = D.real_main(); SUB = D.subagents()
RMf = {s['file'] for s in RM}
SVC = ('haystack', 'manure', 'chronicle')
def H(t): print('\n### ' + t + '\n')
def T(rows, header): print(table(rows, header)); print()
def n_pct(a, b): return f'{a} ({pct(a, b)})'
def bucket(fr): return 'first tenth' if fr < .1 else ('last tenth' if fr >= .9 else 'middle')
WRITES = {'haystack': WRITE_OPS, 'manure': {'upload', 'upload_artifact', 'delete', 'delete_artifact', 'rotate-password'}, 'chronicle': {'ingest', 'purge', 'report-progress'}}
use = {sv: {'any': set(), 'data': set(), 'mcp': set(), 'cli': set(), 'write': set(), 'read': set()} for sv in SVC}
for o in D.ops:
    u = use[o['service']]
    u['any'].add(o['file']); u[o['src']].add(o['file'])
    if o['data']:
        u['data'].add(o['file'])
        u['write' if o['op'] in WRITES[o['service']] else 'read'].add(o['file'])
def ts_outcome(e, sv='haystack'):
    r = e['result'] or ''
    if f'mcp__{sv}__' in r: return 'loaded tools of the service'
    if r.startswith('No matching'): return 'no matching tools'
    if r.startswith('Loaded'): return 'loaded only tools of other servers'
    return 'other'

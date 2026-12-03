"""Flow attribution of Haystack operations.

flow of a write or keyed read:
  skill    document type skill-draft / skill-evidence, or key item beginning with skill-draft / skill-evidence
  github   document type github-*, or key item beginning with github-
  check    project deployment-check (checks of the deployed service)
  other    anything else
flow of a search / retrieve:
  1. marker in the query (skill-draft, skill draft, skill-evidence, amendment draft; github) -> that flow ("explicit")
  2. otherwise the flow of the nearest Haystack operation with a known flow in the same session within 40 tool calls
     ("by context")
  3. otherwise, when the key or query is a shell variable, the only flow seen elsewhere in the session ("by session")
  4. otherwise 'unattributed' (searches) or 'other' (keyed operations)
"""
import re, shlex
from common import *
WINDOW = 40
READ_OPS = {'get', 'search', 'retrieve', 'history', 'values', 'analyze', 'complete', 'watch'}
WRITE_OPS = {'put', 'edit', 'archive', 'unarchive', 'attention', 'restore', 'replay', 'reconcile'}

def key_flow(key, corpus=None):
    proj, _, item = (key or '').partition(':')
    if proj == 'deployment-check': return 'check'
    if re.match(r'skill-(draft|evidence)', item): return 'skill'
    if item.startswith('github-'): return 'github'
    if corpus and key in corpus:
        t = corpus[key]
        if t in ('skill-draft', 'skill-evidence'): return 'skill'
        if t.startswith('github-'): return 'github'
    return 'other'

def type_flow(t, key):
    if t in ('skill-draft', 'skill-evidence'): return 'skill'
    if (t or '').startswith('github-'): return 'github'
    return key_flow(key)

def query_flow(q):
    ql = (q or '').lower()
    if re.search(r'skill[- ]?draft|skill[- ]evidence|type:\s*"?skill|tag:\s*"?skill|amendment', ql): return 'skill'
    if re.search(r'github|type:\s*"?(issue|pr)\b', ql): return 'github'
    return None

def load_corpus():
    d = json.load(open(os.path.join(D, 'haystack-all.json')))
    return {i['key']: i.get('docType') or '' for i in d['result']['items']}

def cli_fields(o):
    """key / query / project of a real CLI invocation."""
    inv = o['inv']; w = inv['words']
    key = w[1] if len(w) > 1 and o['op'] in ('get', 'put', 'edit', 'archive', 'unarchive', 'attention', 'restore', 'history') else None
    query = ' '.join(w[1:]) if o['op'] in ('search', 'retrieve', 'analyze', 'complete') else None
    proj = None; rev = None
    proj = (inv['optvals'].get('project') or [None])[0]
    rev = (inv['optvals'].get('expected-revision') or [None])[0]
    return key, query, proj, rev

def haystack_ops(Dt):
    corpus = load_corpus()
    ops = [o for o in Dt.ops if o['service'] == 'haystack' and o['data']]
    for o in ops:
        if o['src'] == 'mcp':
            o['key'] = o['a'].get('key'); o['query'] = o['a'].get('query'); o['project'] = o['a'].get('project')
        else:
            o['key'], o['query'], o['project'], o['cli_rev'] = cli_fields(o)
        o['rw'] = 'write' if o['op'] in WRITE_OPS else 'read'
        o['flow'] = None; o['how'] = None
        if o['op'] == 'put' and o['src'] == 'mcp':
            o['flow'] = type_flow(o['put'].get('type'), o['key']); o['how'] = 'type'
        elif o['key'] and '$' not in o['key']:
            o['flow'] = key_flow(o['key'], corpus); o['how'] = 'key'
        elif o['key']:
            f = key_flow(o['key'])
            if f != 'other': o['flow'] = f; o['how'] = 'key'   # literal prefix, variable tail
        elif o['query'] is not None:
            f = query_flow(o['query'])
            if f is None and (o['project'] == 'deployment-check'): f = 'check'
            if f: o['flow'] = f; o['how'] = 'explicit'
    by = collections.defaultdict(list)
    for o in ops: by[o['file']].append(o)
    for f, lst in by.items():
        known = [(o['tc'], o['flow']) for o in lst if o['flow'] in ('skill', 'github', 'check') and o['how'] != 'context']
        for o in lst:
            if o['flow'] is None:
                best = None
                for tc, fl in known:
                    d = abs(tc - o['tc'])
                    if d <= WINDOW and (best is None or d < best[0]): best = (d, fl)
                variable = '$' in (o['key'] or '') or '$' in (o['query'] or '')
                flows = {fl for _, fl in known}
                if best: o['flow'] = best[1]; o['how'] = 'context'
                elif variable and len(flows) == 1: o['flow'] = flows.pop(); o['how'] = 'session'
                elif variable: o['flow'] = 'unattributed'; o['how'] = 'variable'
                else: o['flow'] = 'unattributed' if o['query'] is not None else 'other'; o['how'] = 'none'
    return ops

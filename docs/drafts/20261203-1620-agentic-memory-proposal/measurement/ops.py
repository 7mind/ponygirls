"""Unified list of real operations on the three services (MCP calls and real CLI invocations), with session context.

Definitions used by every table:
  real main session   kind main, at least one model, no model of the scripted test provider `faux/*`
  real CLI invocation clilex.real_use(...) == 'real'
  data operation      an operation that reads or writes stored data (not whoami/health/versions/status/help/login)
"""
import datetime
from common import *
from clilex import classify, real_use, SUBS

HERE = os.path.dirname(os.path.abspath(__file__))
ADMIN = {'whoami', 'health', 'versions', 'status', 'session-status', 'settings', 'login', 'logout', 'account', 'token',
         'tokens', 'pending', 'ingest_status', 'usage', 'collectors', 'progress', 'jobs', 'activity', 'receipt'}

def is_real_main(s):
    return s['kind'] == 'main' and bool(s['models']) and not any(m.startswith('faux/') for m in s['models'])

def cwd_group(cwd):
    if not cwd: return 'unknown'
    if cwd == REPO or cwd.startswith(REPO + '/') or re.search(r'/worktrees/wt-ponygirls-', cwd): return 'this repository'
    if cwd == os.path.dirname(REPO): return 'parent directory of this repository'
    return 'elsewhere'

LABELS = {}
def cwd_label(cwd):
    """Neutral label of a working directory."""
    g = cwd_group(cwd)
    if g != 'elsewhere': return g
    if re.search(r'/worktrees/wt-', cwd or ''): return 'worktree of another repository'
    if cwd.startswith('/tmp') or cwd.startswith('/var/tmp'): return 'temporary directory'
    if WORK_TREE and cwd.startswith(WORK_TREE): return 'employer work tree'
    if cwd.startswith(os.path.dirname(REPO) + '/'):
        return LABELS.setdefault(cwd, 'sibling repository ' + 'ABCDEFGHIJ'[len(LABELS) % 10])
    return 'other directory'

def week(ts):
    return datetime.datetime.fromisoformat(ts.replace('Z', '+00:00')).strftime('%G-W%V')

def family(model):
    m = (model or '').lower()
    if 'gpt' in m: return 'GPT'
    if 'claude' in m: return 'Claude'
    if not m or m == 'none/none': return 'unknown'
    return 'other'

class Data:
    def __init__(self):
        self.sessions = sessions()
        self.S = {s['file']: s for s in self.sessions}
        self.P = {}
        with open(os.path.join(HERE, 'positions.jsonl')) as f:
            for l in f:
                d = json.loads(l); self.P[d['file']] = d
        with open(os.path.join(HERE, 'puts.jsonl')) as f:
            self.puts = {}
            for l in f:
                d = json.loads(l); self.puts.setdefault((d['file'], d['idx']), []).append(d)
        for s in self.sessions:
            s['real_main'] = is_real_main(s)
            p = self.P.get(s['file'])
            mods = (p or {}).get('models') or {}
            s['dominant_model'] = max(mods, key=mods.get) if mods else (s['models'][-1] if s['models'] else None)
            s['family'] = family(s['dominant_model'])
            s['cwd_group'] = cwd_group(s['cwd'])
        # stable neutral labels: assign sibling letters by descending number of real main sessions
        cnt = collections.Counter(s['cwd'] for s in self.sessions if s['real_main'])
        for cwd, _ in cnt.most_common():
            cwd_label(cwd)
        self.events = events()
        self.ops = []          # real operations
        self.cli_invocations = []  # every command-word invocation with its verdict
        self.cli_events = 0; self.cli_events_no_invocation = 0; self.cli_mentions = 0
        put_seen = collections.Counter()
        allsubs = {s: '|'.join(sorted(SUBS[s], key=len, reverse=True)) for s in SUBS}
        self.tool_searches = [e for e in self.events if e['class'] == 'tool_search']
        for e in self.events:
            s = self.S[e['file']]
            p = self.P[e['file']]
            base = {'file': e['file'], 'kind': e['kind'], 'idx': e['idx'], 'ts': e['ts'], 'real_main': s['real_main'],
                    'tc': p['pos'].get(str(e['idx'])), 'n_tc': p['n_tool_calls'], 'model': p['evmodel'].get(str(e['idx'])),
                    'is_error': e['is_error'], 'result': e['result'] or '', 'result_len': e['result_len']}
            if e['class'] == 'mcp':
                op = dict(base, src='mcp', service=e['service'], op=e['tool'].split('__', 2)[2], a=args_of(e) or {})
                if op['op'] == 'put' and e['service'] == 'haystack':
                    lst = self.puts[(e['file'], e['idx'])]
                    op['put'] = lst[put_seen[(e['file'], e['idx'])]]; put_seen[(e['file'], e['idx'])] += 1
                    op['a'] = {'key': op['put']['key'], 'expected_revision': op['put']['expected_revision'], 'request_id': op['put']['request_id']}
                self.ops.append(op)
            elif e['class'] == 'cli':
                self.cli_events += 1
                cmd = command_of(e)
                invs = classify(cmd)
                if not invs:
                    self.cli_events_no_invocation += 1
                    if any(re.search(r'(?:^|[\s;&|(`"\'])' + sv + r'\s+(?:--json\s+)?(' + allsubs[sv] + r')(?=\s|$)', cmd) for sv in SUBS):
                        self.cli_mentions += 1
                for inv in invs:
                    v = real_use(inv)
                    inv.update(base, verdict=v)
                    self.cli_invocations.append(inv)
                    if v == 'real':
                        self.ops.append(dict(base, src='cli', service=inv['service'], op=inv['sub'], inv=inv, a={}))
        for o in self.ops:
            o['data'] = o['op'] not in ADMIN
            o['frac'] = (o['tc'] + 0.5) / o['n_tc'] if o['tc'] is not None and o['n_tc'] else None

    def real_main(self):
        return [s for s in self.sessions if s['real_main']]
    def subagents(self):
        return [s for s in self.sessions if s['kind'] == 'subagent']

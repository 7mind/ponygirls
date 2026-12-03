"""Shared loaders for the usage-stats unit."""
import json, os, re, collections
# MEMREV_DATA: directory with sessions.jsonl, events.jsonl, users.jsonl, writes.jsonl (output of extract_events.py).
# MEMREV_REPO: checkout whose sessions count as "this repository". MEMREV_WORK_TREE: optional directory labelled
# "employer work tree" in the tables.
D = os.environ.get('MEMREV_DATA') or os.path.join(os.path.dirname(os.path.abspath(__file__)), 'data')
REPO = os.environ.get('MEMREV_REPO') or os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', '..'))
WORK_TREE = os.environ.get('MEMREV_WORK_TREE')
def load(name):
    with open(os.path.join(D, name)) as f:
        return [json.loads(l) for l in f]
def sessions():
    return load('sessions.jsonl')
def events():
    return load('events.jsonl')
def args_of(e):
    """Parsed arguments, or None when the JSON text was cut at 6,000 characters."""
    try:
        return json.loads(e['args'])
    except Exception:
        return None
def table(rows, header):
    out = ['| ' + ' | '.join(header) + ' |', '|' + '|'.join('---' for _ in header) + '|']
    for r in rows:
        out.append('| ' + ' | '.join(str(x) for x in r) + ' |')
    return '\n'.join(out)
def pct(a, b):
    return f'{100*a/b:.1f}%' if b else 'n/a'
def command_of(e):
    """Shell command text of a bash event, also when the stored arguments were cut (then the text is a prefix)."""
    a = args_of(e)
    if a is not None:
        return a.get('command') or ''
    s = e['args']
    m = re.search(r'"command":\s*"', s)
    if not m:
        return ''
    body = s[m.end():]
    for cut in range(0, 8):
        try:
            return json.loads('"' + body[:len(body) - cut] + '"')
        except Exception:
            continue
    return ''

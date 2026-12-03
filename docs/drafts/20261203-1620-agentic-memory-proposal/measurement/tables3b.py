#!/usr/bin/env python3
"""Addenda to question 3: what tool_search loads; documents whose type contradicts their key."""
from tprelude import *
HO = haystack_ops(D)
H('3j. `tool_search` naming haystack: redundancy and partial loads')
E = [e for e in D.tool_searches if e['service'] == 'haystack']
calls = collections.defaultdict(list); loads = collections.defaultdict(list)
for o in D.ops:
    if o['service'] == 'haystack' and o['src'] == 'mcp': calls[o['file']].append(o['idx'])
for e in E:
    if 'mcp__haystack__' in (e['result'] or ''): loads[e['file']].append(e['idx'])
c = collections.Counter()
for e in E:
    hit = 'mcp__haystack__' in (e['result'] or '')
    prior = any(i < e['idx'] for i in loads[e['file']]) or any(i < e['idx'] for i in calls[e['file']])
    c[('loaded a Haystack tool' if hit else 'loaded no Haystack tool', 'Haystack tools were loaded earlier in the session' if prior else 'first attempt of the session')] += 1
T([[*k, v, pct(v, len(E))] for k, v in sorted(c.items())], ['outcome', 'state', 'n', 'share'])
t = collections.Counter()
for e in E:
    if 'mcp__haystack__' in (e['result'] or ''):
        t[', '.join(sorted(set(re.findall(r'mcp__haystack__(\w+)', e['result']))))] += 1
T([[k, v] for k, v in t.most_common()], ['Haystack tools loaded by one search', 'n'])
has_retr = set(); 
for e in E:
    if 'mcp__haystack__retrieve' in (e['result'] or ''): has_retr.add(e['file'])
used_retr = {o['file'] for o in D.ops if o['service'] == 'haystack' and o['src'] == 'mcp' and o['op'] == 'retrieve'}
ms = {o['file'] for o in D.ops if o['service'] == 'haystack' and o['src'] == 'mcp'}
print(f"Sessions with Haystack MCP calls: {len(ms)}; a tool_search loaded `retrieve` in {len(has_retr & ms)} of them ({pct(len(has_retr & ms), len(ms))}); `retrieve` was called in {len(used_retr)}; "
      f"sessions that called `search` with free text only and never had `retrieve` loaded: "
      f"{len({o['file'] for o in HO if o['src']=='mcp' and o['op']=='search' and not re.search(r'[a-z]+:', o['query'] or '')} - has_retr)}.\n")
lim = collections.Counter((args_of(e) or {}).get('limit') for e in E)
print('`limit` of these searches: ' + ', '.join(f'{k}: {v}' for k, v in lim.most_common(6)) + '.\n')

H('3k. Documents whose `type` does not say what the key says (MCP puts)')
c = collections.Counter()
for o in HO:
    if o['op'] == 'put' and o['src'] == 'mcp':
        item = (o['key'] or '').partition(':')[2]
        m = re.match(r'(skill-draft|skill-evidence|github-issue|github-pr|github-[a-z]+)', item)
        c[(m.group(1) if m else 'other key shape', o['put'].get('type'))] += 1
T([[*k, v] for k, v in sorted(c.items(), key=lambda x: -x[1])], ['key begins with', 'document type', 'puts'])
st = collections.Counter((o['put'].get('type'), o['put'].get('status'), o['put'].get('importance'), o['put'].get('human-attention')) for o in HO if o['op'] == 'put' and o['src'] == 'mcp' and not o['is_error'])
T([[*k, v] for k, v in st.most_common(12)], ['type', 'status', 'importance', 'human-attention', 'successful puts'])
tg = collections.Counter(t for o in HO if o['op'] == 'put' and o['src'] == 'mcp' and not o['is_error'] for t in (o['put'].get('tags') or []))
generic = [(k, v) for k, v in tg.most_common(8)]
print(f"Tags in successful puts: {len(tg)} distinct, {sum(tg.values())} uses; tags used once: {sum(1 for v in tg.values() if v == 1)}; puts with no tag: {sum(1 for o in HO if o['op']=='put' and o['src']=='mcp' and not o['is_error'] and not o['put'].get('tags'))}.\n")

H('3l. Members of `fields.provenance` / `fields.review_provenance` objects in successful MCP puts')
okp = [o for o in HO if o['op'] == 'put' and o['src'] == 'mcp' and not o['is_error']]
pk = collections.Counter(k for o in okp for k in (o['put'].get('provenance_subkeys') or []))
withp = sum(1 for o in okp if any('provenance' in k.lower() for k in o['put'].get('field_keys') or []))
print(f"Successful puts with a top-level field whose name contains `provenance`: {withp} of {len(okp)}; of them the field is an object with named members: {sum(1 for o in okp if o['put'].get('provenance_subkeys'))}.\n")
T([[f'`{k}`', v] for k, v in pk.most_common(16)], ['member name', 'puts'])
ses = sum(1 for o in okp if any(re.search(r'session', k, re.I) for k in (o['put'].get('provenance_subkeys') or [])))
print(f"Puts whose provenance object has a member naming a session: {ses}; a host: {sum(1 for o in okp if any(re.search(r'host', k, re.I) for k in (o['put'].get('provenance_subkeys') or [])))}; a path, repository or working directory: {sum(1 for o in okp if any(re.search(r'path|repo|cwd|dir|project', k, re.I) for k in (o['put'].get('provenance_subkeys') or [])))}.\n")

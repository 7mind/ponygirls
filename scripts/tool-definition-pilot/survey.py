#!/usr/bin/env python3
"""Survey of real tool calls in saved pi sessions: per tool and model family, the calls, how many pi's argument
check refused and how many the tool answered with an error, and the shapes of a few arguments.
Usage: survey.py SESSIONS_DIR SINCE   (SINCE: a date, YYYY-MM-DD; session files are named by their start)
Prints aggregates only, never an argument's value: the sessions are private."""
import json, sys, os, re, glob, collections

TOOLS = {'spawn_agent','send_message','manage_gate','read_agent','wait_agent','bg_task','decisions','cuckoo_recall','context_recall','tokemon','paper_research','web_search','web_read','cuckoo_update'}
HTML = set('a article aside body code dd div dl dt footer h1 h2 h3 h4 h5 h6 header html li main nav ol p pre section span table tbody td th thead tr ul'.split())
def selector(text):
    if not isinstance(text, str) or not text.strip() or '?' in text: return False
    parts = [p for p in re.split(r'\s*[>+~,]\s*|\s+', text.strip()) if p]
    def ok(part):
        if part == '*': return True
        m = re.search(r'(?:[#.][\w-]+|\[[^\]]+\]|::?[\w-]+(?:\([^)]*\))?)+$', part)
        if not m: return part.lower() in HTML
        el = part[:m.start()]
        return el == '' or re.match(r'^[a-z][a-z0-9-]*$', el, re.I) is not None
    return bool(parts) and all(ok(p) for p in parts)

if len(sys.argv) != 3: sys.exit('Usage: survey.py SESSIONS_DIR SINCE')
root, since = sys.argv[1], sys.argv[2]
files = [f for f in glob.glob(os.path.join(root, '**', '*.jsonl'), recursive=True) if os.path.basename(f)[:10] >= since]
calls = collections.Counter(); refused_pi = collections.Counter(); errors = collections.Counter(); shapes = collections.Counter(); models = collections.Counter()
pi_messages = collections.Counter()
for path in files:
    pending = {}
    try:
        with open(path, errors='replace') as handle:
            for line in handle:
                if '"toolCall"' not in line and '"toolResult"' not in line: continue
                try: entry = json.loads(line)
                except Exception: continue
                if entry.get('type') != 'message': continue
                message = entry['message']
                if message.get('role') == 'assistant':
                    family = 'claude' if 'claude' in str(message.get('model')) else 'gpt' if 'gpt' in str(message.get('model')) else 'other'
                    for part in message.get('content') or []:
                        if part.get('type') != 'toolCall' or part.get('name') not in TOOLS: continue
                        name, args = part['name'], part.get('arguments') or {}
                        pending[part.get('id')] = (name, family)
                        calls[(name, family)] += 1
                        if name in ('send_message', 'manage_gate') and 'gate' in args: shapes[(name, 'with gate', family)] += 1
                        if name == 'spawn_agent':
                            for key in ('gate', 'review'):
                                if key in args: shapes[(name, f'with {key}', family)] += 1
                        if name == 'send_message' and 'model' in args: shapes[(name, 'with model', family)] += 1
                        if name == 'web_read' and 'objective' in args: shapes[(name, 'objective: selector' if selector(args['objective']) else 'objective: not a selector', family)] += 1
                        if name in ('paper_research', 'context_recall', 'bg_task', 'decisions', 'cuckoo_recall', 'manage_gate'): shapes[(name, 'action ' + str(args.get('action')), family)] += 1
                        if name == 'paper_research':
                            for key in args:
                                if key not in ('action', 'query', 'id', 'intent', 'numResults', 'source', 'mode', 'rerank'): shapes[(name, 'unknown argument ' + key, family)] += 1
                elif message.get('role') == 'toolResult' and message.get('toolCallId') in pending:
                    name, family = pending.pop(message['toolCallId'])
                    if message.get('isError'):
                        text = ''.join(p.get('text', '') for p in message.get('content') or [] if isinstance(p, dict))
                        if text.startswith('Validation failed for tool'):
                            refused_pi[(name, family)] += 1
                            for m in re.finditer(r'^\s+- ([\w.]+): (.{0,60})', text, re.M): pi_messages[(name, re.sub(r'\.\d+', '.N', m.group(1)), re.sub(r'"[^"]*"', '"…"', m.group(2))[:50])] += 1
                        else: errors[(name, family)] += 1
    except OSError: continue
print(f'{len(files)} session files since {since}')
print(f"{'TOOL':16s} {'FAMILY':7s} {'CALLS':>6s} {'REFUSED BY PI':>14s} {'OTHER ERRORS':>13s}")
for (name, family), n in sorted(calls.items()): print(f'{name:16s} {family:7s} {n:6d} {refused_pi[(name, family)]:14d} {errors[(name, family)]:13d}')
print('\nShapes:')
for key, n in sorted(shapes.items()): print(f'  {key[0]:16s} {key[2]:7s} {key[1]:34s} {n}')
print('\nWhat pi refused (tool, argument path, start of the message):')
for key, n in sorted(pi_messages.items(), key=lambda kv: -kv[1])[:40]: print(f'  {n:4d}  {key[0]:16s} {key[1]:28s} {key[2]}')

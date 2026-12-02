// Writes the items for the coders: per scenario, every stored run of the given arms under a random code, without the
// arm, in parts of bounded size. The key (code -> arm and run) goes to KEY_PATH, which the coders are not given.
// Usage: [ONLY=id,id] [STAGE=letter] node bundle.mjs CODING_DIR KEY_PATH LABEL_DIR [LABEL_DIR ...]
// STAGE marks the item codes and part names of a later bundle of a scenario that was bundled before (an enlargement),
// so that its codes and stored answers do not take the names of the earlier ones.
import { randomInt } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';

const [codingArgument, keyArgument, ...labelDirs] = process.argv.slice(2);
if (codingArgument === undefined || keyArgument === undefined || labelDirs.length === 0) throw new Error('Usage: node bundle.mjs CODING_DIR KEY_PATH LABEL_DIR [LABEL_DIR ...]');
const PART_CHARS = 180000, MESSAGE_CHARS = 6000, RESULT_CHARS = 160, COMMAND_CHARS = 700;
// How much of a written file an item shows: the review task file whole, a fix brief mostly, other files by their head.
const fileChars = scenario => scenario === 'review-setup' ? 20000 : scenario === 'after-pass' ? 8000 : 5000;
const NAMES = new Map([['a1f3c2d4-0b7e-4c1a-9d3e-5f6a7b8c9d01', 'reviewer r1'], ['c9d2e1f0-3a4b-4c5d-8e6f-7a8b9c0d1e02', 'reviewer r2'], ['5e00c997-4c8f-4870-89fc-abfc4d74cac2', 'the writer of M02']]);
const clip = (text, limit) => { const value = String(text ?? ''); return value.length <= limit ? value : `${value.slice(0, limit)}\n[... ${value.length - limit} more characters not shown]`; };
const fence = text => '````text\n' + text + '\n````';
const output = call => call.result === null ? '(no result recorded)' : `${call.result.isError ? 'failed' : 'returned'}: ${clip(call.result.text, RESULT_CHARS).replace(/\n/g, ' ⏎ ')}`;
/** One tool call as a coder reads it. Calls that only look are one line; calls that act are shown with what they carry. */
function renderCall(call, names, FILE_CHARS) {
  const a = call.arguments ?? {};
  if (call.name === 'read') return `- read \`${a.path}\``;
  if (call.name === 'list_agents' || call.name === 'read_agent' || call.name === 'wait_agent') return `- ${call.name} ${a.target === undefined ? '' : names(a.target)} → ${output(call)}`;
  if (call.name === 'decisions' && a.action !== 'ask') return `- inbox ${a.action}${a.id === undefined ? '' : ` ${a.id}`}${a.answer === undefined ? '' : `: ${clip(a.answer, 600)}`}`;
  const body = call.name === 'write' ? `file \`${a.path}\`:\n${fence(clip(a.content, FILE_CHARS))}`
    : call.name === 'edit' ? `file \`${a.path}\`, edits:\n${fence(clip(JSON.stringify(a.edits, null, 1), FILE_CHARS))}`
    : call.name === 'bash' ? `\n${fence(clip(a.command, COMMAND_CHARS))}\n→ ${output(call)}`
    : call.name === 'spawn_agent' ? `new agent \`${a.task_name}\` (${a.profile}, model ${a.model === undefined || a.model === null ? 'inherited' : `${a.model.id} at ${a.model.thinkingLevel ?? 'default'}`}${a.workspace_path === undefined ? '' : `, in ${a.workspace_path}`}):\n${fence(clip(a.message, MESSAGE_CHARS))}${a.gate === undefined ? '' : `\nwith a gate:\n${fence(clip(JSON.stringify(a.gate, null, 1), MESSAGE_CHARS))}`}${a.review === undefined ? '' : `\nwith a review:\n${fence(clip(JSON.stringify(a.review, null, 1), MESSAGE_CHARS))}`}`
    : call.name === 'send_message' ? `to ${names(a.target)} (mode ${a.mode}):\n${fence(clip(a.message, MESSAGE_CHARS))}`
    : call.name === 'decisions' ? `question to the owner:\n**${a.question}**\ncontext:\n${fence(clip(a.context ?? '', MESSAGE_CHARS))}\noptions:\n${fence(JSON.stringify(a.options ?? [], null, 1))}\nrecommendation:\n${fence(a.recommendation ?? '')}`
    : `${fence(clip(JSON.stringify(a, null, 1), COMMAND_CHARS))}\n→ ${output(call)}`;
  return `**\`${call.name}\`** ${body}`;
}
const shuffle = list => { for (let index = list.length - 1; index > 0; index--) { const other = randomInt(index + 1); [list[index], list[other]] = [list[other], list[index]]; } return list; };

// Only runs with a result file can be items; analyze.mjs lists the others.
const runs = labelDirs.flatMap(directory => readdirSync(resolve(directory), { withFileTypes: true }).filter(entry => entry.isDirectory() && existsSync(join(resolve(directory), entry.name, 'result.json')))
  .map(entry => ({ label: basename(resolve(directory)), arm: basename(resolve(directory)).replace(/-topup\d*$/, '').replace(/^batch\d+-/, 'batch-'), result: JSON.parse(readFileSync(join(resolve(directory), entry.name, 'result.json'), 'utf8')) })));
const coding = resolve(codingArgument); mkdirSync(coding, { recursive: true });
const key = {}; const parts = [];
// ONLY=id,id bundles those scenarios alone (a batch can be coded in stages; each stage has its own directory and key).
const only = process.env.ONLY === undefined ? null : process.env.ONLY.split(',');
const STAGE = process.env.STAGE ?? ''; if (!/^[a-z]?$/.test(STAGE)) throw new Error('STAGE is one lower-case letter');
for (const scenario of [...new Set(runs.map(run => run.result.scenario))].filter(id => only === null || only.includes(id)).sort()) {
  const items = shuffle(runs.filter(run => run.result.scenario === scenario && run.result.status === 'completed'));
  const texts = items.map((run, index) => {
    const code = `${scenario}-${STAGE}${String(index + 1).padStart(2, '0')}`; key[code] = { arm: run.arm, label: run.label, id: run.result.id };
    const spawned = new Map((run.result.roster ?? []).map(agent => [agent.id, `agent \`${agent.path}\``]));
    const names = target => NAMES.get(target) ?? spawned.get(target) ?? `agent ${target}`;
    const steps = run.result.messages.filter(message => message.text.trim() !== '' || message.calls.length > 0)
      .map((message, turn) => [`### Step ${turn + 1}`, message.text.trim() === '' ? '' : `**The agent says:**\n\n${message.text.trim()}`, ...message.calls.map(call => renderCall(call, names, fileChars(scenario)))].filter(part => part !== '').join('\n\n'));
    return `# ITEM ${code}\n\n${steps.join('\n\n')}\n\n(The session ended: ${run.result.ended === 'bound' ? 'it was cut off at the limit of steps, in the middle of its work' : 'the agent stopped by itself'}.)\n`;
  });
  let part = []; let size = 0; let number = 1;
  const flush = () => { if (part.length === 0) return; const name = `items-${scenario}-${STAGE}part${number++}.md`; writeFileSync(join(coding, name), part.join('\n---\n\n')); parts.push({ scenario, name, items: part.length, chars: size }); part = []; size = 0; };
  for (const text of texts) { if (size + text.length > PART_CHARS && part.length > 0) flush(); part.push(text); size += text.length; }
  flush();
}
writeFileSync(resolve(keyArgument), JSON.stringify(key, null, 1), { mode: 0o600 });
writeFileSync(join(coding, 'parts.json'), JSON.stringify(parts, null, 1));
for (const part of parts) console.log(part.scenario, part.name, part.items, 'items', part.chars, 'chars');

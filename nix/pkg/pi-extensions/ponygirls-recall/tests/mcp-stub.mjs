// A stand-in for an MCP server over the standard input and output, for a test session of Pi: it offers the tools a
// fixture names and answers a call with the answer that the real tool gave to that call when the fixture was
// recorded, a search or a read. A call that the fixture does not hold is an error result. Nothing else is served.
//   node mcp-stub.mjs <fixture.json> <server name>
import { readFileSync } from 'node:fs';
import { isDeepStrictEqual } from 'node:util';
import { createInterface } from 'node:readline';

const [, , fixturePath, server] = process.argv;
const prefix = `mcp__${server}__`;
const fixture = JSON.parse(readFileSync(fixturePath, 'utf8'));
/** Every recorded call of the server's tools with its outcome: the searches of the cases and the reads of their hits. */
const recorded = fixture.cases.flatMap(each => [{ call: each.call, outcome: each.outcome }, ...each.reads.filter(read => read !== null)]).filter(({ call }) => call.tool.startsWith(prefix));
const tools = [...new Set(recorded.map(({ call }) => call.tool.slice(prefix.length)))];

const send = message => { process.stdout.write(`${JSON.stringify(message)}\n`); };
/** The answer to one request, or null for a notification. */
function answer({ id, method, params }) {
  if (id === undefined) return null;
  const result = value => ({ jsonrpc: '2.0', id, result: value });
  if (method === 'initialize') return result({ protocolVersion: params.protocolVersion, capabilities: { tools: {} }, serverInfo: { name: `${server}-stub`, version: '0' } });
  if (method === 'ping') return result({});
  if (method === 'tools/list') return result({ tools: tools.map(name => ({ name, description: `The recorded answers of ${server}'s ${name}.`, inputSchema: { type: 'object', additionalProperties: true } })) });
  if (method === 'tools/call') {
    const found = recorded.find(({ call }) => call.tool === `${prefix}${params.name}` && isDeepStrictEqual(call.args, params.arguments));
    // A recorded outcome holds the server's whole answer as pi kept it; an error that pi made itself has none.
    if (found === undefined || found.outcome.structured === null) return result({ isError: true, content: [{ type: 'text', text: `the fixture holds no answer of ${params.name} to ${JSON.stringify(params.arguments)}` }] });
    return result(found.outcome.structured);
  }
  return { jsonrpc: '2.0', id, error: { code: -32601, message: `no method ${method}` } };
}
createInterface({ input: process.stdin }).on('line', line => {
  if (line.trim() === '') return;
  const reply = answer(JSON.parse(line));
  if (reply !== null) send(reply);
});

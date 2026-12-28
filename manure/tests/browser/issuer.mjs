// The e2e issuer of the account library (shared/account-web/tests/e2e/sso-issuer.mjs) as a process beside a browser
// case: it is started before the service, which names it in its configuration. Reads one line of JSON from stdin,
// { directory, host, address, client: { id, secret, redirect }, person: { subject, claims } }; prints one line,
// { origin, anchors }; signs that person in at its authorization page, whose link the browser follows; ends when
// stdin ends.
import { startIssuer } from '../../../shared/account-web/tests/e2e/sso-issuer.mjs';

async function start(setup) {
  const issuer = await startIssuer({ directory: setup.directory, host: setup.host, address: setup.address,
    clients: [{ ...setup.client, authentication: 'basic' }], authorization: 'page' });
  issuer.person(setup.person.subject, setup.person.claims);
  issuer.select(setup.person.subject);
  process.stdout.write(JSON.stringify({ origin: issuer.origin, anchors: issuer.anchors }) + '\n');
  return issuer;
}

let received = '';
let issuer = null;
process.stdin.setEncoding('utf8');
process.stdin.on('data', text => {
  received += text;
  if (issuer === null && received.includes('\n')) { issuer = start(JSON.parse(received.slice(0, received.indexOf('\n')))); }
});
process.stdin.on('end', async () => { if (issuer !== null) { await (await issuer).stop(); } process.exit(0); });

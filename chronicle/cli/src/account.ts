import { CliError, uncertain } from './errors.js';
import { Http } from './transport.js';
import { isObject, type Json } from './json.js';
import { SESSION_COOKIE_NAMES, SessionStore, type Session } from './files.js';
import { uuid } from './wire.js';
export function accountUser(value: unknown): Session['user'] {
  if (!isObject(value) || Object.keys(value).sort().join(',') !== 'actor,displayName,id,login') throw new CliError('protocol-error', 'Invalid account user.');
  for (const key of ['id', 'login', 'displayName', 'actor']) if (typeof value[key] !== 'string' || value[key].length === 0) throw new CliError('protocol-error', 'Invalid account user.');
  if (!/^[\x21-\x7e]+$/.test(value['actor'] as string)) throw new CliError('protocol-error', 'Invalid account owner binding.');
  return value as unknown as Session['user'];
}
/** OperateJobs is the account-plane scope of job operations for tokens; like Raw it requires Read. */
function accountScopes(value: unknown): void {
  if (!Array.isArray(value) || value.length === 0 || new Set(value).size !== value.length || value.some(v => !['Ingest', 'Read', 'Raw', 'OperateJobs'].includes(v as string)) || ((value.includes('Raw') || value.includes('OperateJobs')) && !value.includes('Read'))) throw new CliError('protocol-error', 'Invalid account scopes.');
}
function accountToken(value: unknown): void {
  if (!isObject(value) || Object.keys(value).sort().join(',') !== 'createdAt,id,name,revoked,scopes,source' || typeof value['id'] !== 'string' || typeof value['name'] !== 'string' || !['configured', 'issued'].includes(value['source'] as string) || typeof value['revoked'] !== 'boolean' || !(value['createdAt'] === null || typeof value['createdAt'] === 'string')) throw new CliError('protocol-error', 'Invalid account token metadata.');
  try { uuid(value['id']); } catch { throw new CliError('protocol-error', 'Invalid account token identifier.'); }
  accountScopes(value['scopes']);
}
export function accountIssued(value: unknown): void {
  if (!isObject(value) || Object.keys(value).sort().join(',') !== 'secret,token' || typeof value['secret'] !== 'string' || !/^[A-Za-z0-9_+/.=-]{43,1024}$/.test(value['secret'])) throw new CliError('protocol-error', 'Invalid issued account response.');
  accountToken(value['token']);
}
export function accountAcknowledgement(value: unknown): { ok: true } {
  if (!isObject(value) || Object.keys(value).join(',') !== 'ok' || value['ok'] !== true) throw uncertain(null);
  return { ok: true };
}
interface CookiePair { readonly name: string; readonly value: string }
/** A `Set-Cookie` as a browser reads it (RFC 6265 §5.2): split at `;`, each part at its first `=`, name and value trimmed of
  * space and horizontal tab (only those);
  * the first part is the cookie's own name and value, the others its attributes. */
interface SetCookie extends CookiePair { readonly attributes: readonly CookiePair[] }
function cookieTrim(text: string): string { return text.replace(/^[ \t]+|[ \t]+$/g, ''); }
function cookiePair(text: string): CookiePair {
  const at = text.indexOf('=');
  return at < 0 ? { name: cookieTrim(text), value: '' } : { name: cookieTrim(text.slice(0, at)), value: cookieTrim(text.slice(at + 1)) };
}
function parseSetCookie(header: string): SetCookie {
  const [first, ...attributes] = header.split(';');
  return { ...cookiePair(first!), attributes: attributes.map(cookiePair) };
}
export async function login(http: Http, store: SessionStore, name: string, password: string): Promise<unknown> {
  const { data, headers } = await http.request('/api/account/v1/login', 'POST', { login: name, password }, null, false, { secrets: [password] });
  if (!isObject(data) || Object.keys(data).join(',') !== 'user') throw new CliError('protocol-error', 'Invalid login response.'); const user = accountUser(data['user']);
  const named = headers.getSetCookie().map(parseSetCookie).flatMap(parsed => SESSION_COOKIE_NAMES.filter(cookieName => cookieName === parsed.name).map(cookieName => [cookieName, parsed] as const));
  if (named.length !== 1) throw new CliError('protocol-error', 'Login did not return exactly one independent session cookie.');
  const [cookieName, parsed] = named[0]!; const cookie = parsed.value;
  const values = (attribute: string): string[] => parsed.attributes.filter(a => a.name.toLowerCase() === attribute).map(a => a.value);
  const secure = values('secure').length > 0; const paths = values('path'); const sameSite = values('samesite');
  // A browser accepts a __Host- cookie only from a secure origin, with Secure, Path=/ and no Domain.
  const hostPrefixed = cookieName !== '__Host-chronicle' || (http.origin.startsWith('https:') && secure && paths.length > 0 && paths.every(path => path === '/'));
  if (!/^[A-Za-z0-9_-]{16,8192}$/.test(cookie) || values('httponly').length === 0 || sameSite.length === 0 || sameSite.some(value => value.toLowerCase() !== 'strict') || values('domain').length > 0 || (http.origin.startsWith('https:') && !secure) || !hostPrefixed) throw new CliError('protocol-error', 'Unsafe or malformed independent session cookie.');
  store.save({ origin: http.origin, cookieName, cookie, actor: user.actor, user }); return { user };
}
export async function settings(http: Http, session: Session): Promise<Json> {
  const { data } = await http.request('/api/account/v1', 'GET', null, { session, actor: false }, false);
  if (!isObject(data) || Object.keys(data).sort().join(',') !== 'scopes,tokens,user') throw new CliError('protocol-error', 'Invalid account settings response.'); const user = accountUser(data['user']);
  if (user.id !== session.user.id || user.actor !== session.actor || user.login !== session.user.login) throw new CliError('unauthorized', 'Account owner changed; login again.');
  if (!Array.isArray(data['tokens']) || !Array.isArray(data['scopes'])) throw new CliError('protocol-error', 'Invalid account token metadata.');
  accountScopes(data['scopes']); for (const token of data['tokens']) accountToken(token);
  return data;
}

// Source of shared/account-web/account-ueba.js. The generated JSON codecs project
// between typed Baboon objects and the account client's existing in-memory shapes.
import * as api from './generated/typescript/ponygirls/accounts/api/index.js';
import { BaboonCodecContext, decodeUeba, encodeUeba, type BaboonBinCodec, type BaboonJsonCodec } from './generated/typescript/BaboonSharedRuntime.js';
export { UEBA_MEDIA_TYPE } from './generated/typescript/BaboonSharedRuntime.js';

const ROOT = '/api/account/v1';
const REQUEST_LIMIT = 16 * 1024;
export const ACCOUNT_RESPONSE_LIMIT = 16 * 1024 * 1024;
const ctx = BaboonCodecContext.Compact;
type Message = { binCodec(): BaboonBinCodec<unknown>; jsonCodec(): BaboonJsonCodec<unknown> };
type Fields = Record<string, unknown>;

// A read has no request DTO. A mutation that requires {} has an EmptyRequest.
function route(method: string, path: string): [Message | null, Message] {
  if (path !== ROOT && !path.startsWith(ROOT + '/')) return invalid();
  const relative = path.slice(ROOT.length);
  if (method === 'GET') {
    switch (relative) {
      case '': return [null, api.Account];
      case '/policy': return [null, api.Policy];
      case '/profile': return [null, api.Profile];
      case '/admin/users': return [null, api.ManagedUsers];
      case '/admin/enrollments': return [null, api.OpenEnrollments];
      case '/admin/sign-in': return [null, api.SignInMethods];
      case '/indexing': return [null, api.IndexingProfile];
      case '/admin/indexing': return [null, api.IndexingUsers];
    }
  } else if (method === 'POST') {
    switch (relative) {
      case '/login': return [api.LoginRequest, api.SignedIn];
      case '/logout': return [api.EmptyRequest, api.Acknowledged];
      case '/tokens': return [api.IssueTokenRequest, api.IssuedToken];
      case '/signup': return [api.SignupRequest, api.SignupActive];
      case '/recover': return [api.RecoverRequest, api.SignedIn];
      case '/enrollments/inspect': return [api.InspectEnrollmentRequest, api.InspectedEnrollment];
      case '/enrollments/redeem': return [api.RedeemEnrollmentRequest, api.SignedIn];
      case '/profile/email': return [api.ChangeEmailRequest, api.Acknowledged];
      case '/profile/password': return [api.ChangePasswordRequest, api.Acknowledged];
      case '/profile/totp': return [api.ReplaceTotpRequest, api.Acknowledged];
      case '/profile/totp-required': return [api.RequireTotpRequest, api.Acknowledged];
      case '/admin/enrollments': return [api.InviteRequest, api.IssuedEnrollment];
      case '/indexing': return [api.SetIndexingRequest, api.IndexingProfile];
      case '/admin/indexing': return [api.SetOverrideRequest, api.Acknowledged];
    }
    if (/^\/(tokens|admin\/enrollments)\/[^/]+\/revoke$/.test(relative)) return [api.EmptyRequest, api.Acknowledged];
    if (/^\/sso\/[^/]+\/start$/.test(relative)) return [api.SignInStartRequest, api.SignInStarted];
    switch (/^\/admin\/users\/[^/]+\/([^/]+)$/.exec(relative)?.[1]) {
      case 'approve': case 'reject': return [api.EmptyRequest, api.Acknowledged];
      case 'enabled': return [api.SetEnabledRequest, api.Acknowledged];
      case 'admin': return [api.SetAdminRequest, api.Acknowledged];
      case 'reset': return [api.IssueResetRequest, api.IssuedEnrollment];
    }
  }
  return invalid();
}

function response(method: string, path: string, status: number): Message {
  if (path.startsWith('/api/account/') && Number.isInteger(status) && status >= 400 && status < 600) return api.Failure;
  if (status === 202 && method === 'POST' && path === ROOT + '/signup') return api.SignupPending;
  if (status !== 200) return invalid();
  return route(method, path)[1];
}

// Omit just the optional keys, not nullable keys (e.g. email, or an
// administrator's view of standing and credentials with sign-in enabled).
function omitNull(value: Fields, key: string): void {
  if (value[key] === null) delete value[key];
}
function project(message: Message, value: unknown): Fields {
  const body = message.jsonCodec().encode(ctx, value) as Fields;
  switch (message) {
    case api.LoginRequest: omitNull(body, 'totp'); break;
    case api.RedeemEnrollmentRequest: omitNull(body, 'email'); break;
    case api.ReplaceTotpRequest: omitNull(body, 'currentTotp'); break;
    case api.Policy: omitNull(body, 'providers'); omitNull(body, 'passwordForm'); break;
    case api.Profile: omitNull(body, 'identities'); break;
    case api.ManagedUsers:
      for (const user of body.users as Fields[]) {
        if (user.identities === null) {
          delete user.identities;
          omitNull(user, 'standing');
          omitNull(user, 'credentials');
        } else {
          for (const identity of user.identities as Fields[]) {
            if (identity.declaration === null) delete identity.declaration;
            else omitNull(identity.declaration as Fields, 'scope');
          }
        }
      }
      break;
    case api.SignInMethods:
      for (const rule of body.rules as Fields[]) {
        if (rule.identity !== null) omitNull(rule.identity as Fields, 'scope');
      }
      break;
  }
  return body;
}

// Do not let the generated projection silently discard a misspelled field or
// confuse an absent proof with an explicit null. The binary writer checks scalars.
function sameShape(left: unknown, right: unknown): boolean {
  if (left === right) return true;
  if (!left || !right || typeof left !== 'object' || typeof right !== 'object') return false;
  if (Array.isArray(left)) return Array.isArray(right) && left.length === right.length && left.every((v, i) => sameShape(v, right[i]));
  if (Array.isArray(right)) return false;
  const keys = Object.keys(left).filter(k => (left as Fields)[k] !== undefined);
  return keys.length === Object.keys(right).length && keys.every(k => Object.hasOwn(right, k) && sameShape((left as Fields)[k], (right as Fields)[k]));
}

function invalid(): never { throw new Error('Invalid account message'); }
function checkRequest(message: Message, body: Fields): void {
  // Manure has opaque UTF-8 owner IDs. Only the indexing target may contain NUL.
  for (const [key, value] of Object.entries(body)) {
    if (message === api.SetOverrideRequest && key === 'userId') continue;
    if ([value].flat().some(part => typeof part === 'string' && part.includes('\0'))) invalid();
  }
}
function encode(message: Message, body: unknown, request: boolean): Uint8Array<ArrayBuffer> {
  try {
    const value = message.jsonCodec().decode(ctx, body);
    const projected = project(message, value);
    if (!sameShape(body, projected)) return invalid();
    if (request) checkRequest(message, projected);
    const bytes = encodeUeba(message.binCodec(), value);
    if (bytes.length > (request ? REQUEST_LIMIT : ACCOUNT_RESPONSE_LIMIT)) return invalid();
    return bytes;
  } catch { return invalid(); } // Never include a field value or a generated exception in a diagnostic.
}
function decode(message: Message, bytes: Uint8Array, request: boolean): Fields {
  try {
    if (!(bytes instanceof Uint8Array) || bytes.length > (request ? REQUEST_LIMIT : ACCOUNT_RESPONSE_LIMIT)) return invalid();
    const body = project(message, decodeUeba(message.binCodec(), bytes));
    if (request) checkRequest(message, body);
    return body;
  } catch { return invalid(); }
}

export function encodeAccountRequest(method: string, path: string, value: unknown) {
  return encode(route(method, path)[0] ?? invalid(), value, true);
}
export function decodeAccountRequest(method: string, path: string, bytes: Uint8Array) {
  return decode(route(method, path)[0] ?? invalid(), bytes, true);
}
export function encodeAccountResponse(method: string, path: string, status: number, value: unknown) {
  return encode(response(method, path, status), value, false);
}
export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array) {
  return decode(response(method, path, status), bytes, false);
}

// The synthetic HTTP server and the native test client use plain fixture
// values internally. Only a generated compact Baboon value crosses HTTP.
import * as api from '../../target/browser/generated/typescript/rites/api/index.js';
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../../target/browser/generated/typescript/BaboonSharedRuntime.js';

export { UEBA_MEDIA_TYPE };

const routes = new Map([
  ['GET /api/version', [null, api.VersionInfo]],
  ['POST /api/login', [api.LoginRequest, api.LoginResponse]],
  ['GET /api/me', [null, api.UserInfo]],
  ['POST /api/logout', [null, api.Ack]],
  ['GET /api/credentials', [null, api.CredentialsResult]],
  ['PUT /api/credentials', [api.SaveCredentialRequest, api.CredentialResult]],
  ['POST /api/credentials/delete', [api.DeleteCredentialRequest, api.Ack]],
  ['GET /api/repositories', [null, api.RepositoriesResult]],
  ['PUT /api/repositories', [api.SaveRepositoryRequest, api.RepositoryResult]],
  ['POST /api/repositories/delete', [api.DeleteRepositoryRequest, api.Ack]],
  ['POST /api/grants', [api.SetGrantRequest, api.RepositoryResult]],
  ['PUT /api/rites', [api.SaveRiteRequest, api.RiteResult]],
  ['POST /api/rites/delete', [api.DeleteRiteRequest, api.Ack]],
  ['GET /api/models', [null, api.ModelsResult]],
  ['GET /api/oauth-clients', [null, api.OAuthClientsResult]],
  ['GET /api/users', [null, api.UsersResult]],
  ['GET /api/status', [null, api.StatusInfo]],
  ['POST /api/runs', [api.ManualRunRequest, api.RunResult]],
]);

function responseType(method, path, status) {
  if (status >= 400) return api.Failure;
  if (method === 'GET') {
    if (/^\/api\/repositories\/[^/]+\/rites$/.test(path)) return api.RitesResult;
    if (/^\/api\/repositories\/[^/]+\/rites\/[^/]+\/runs$/.test(path)) return api.RunsResult;
    if (/^\/api\/runs\/[^/]+$/.test(path)) return api.RunResult;
  }
  return routes.get(`${method} ${path}`)[1];
}

function encode(type, value) {
  return encodeUeba(type.binCodec(), type.jsonCodec().decode(BaboonCodecContext.Default, value));
}

function decode(type, bytes) {
  return type.jsonCodec().encode(BaboonCodecContext.Default, decodeUeba(type.binCodec(), bytes));
}

export function encodeRequest(method, path, value) {
  return encode(routes.get(`${method} ${path}`)[0], value);
}

export function decodeRequest(method, path, bytes) {
  return decode(routes.get(`${method} ${path}`)[0], bytes);
}

export function encodeResponse(method, path, status, value) {
  return encode(responseType(method, path, status), value);
}

export function decodeResponse(method, path, status, bytes) {
  return decode(responseType(method, path, status), bytes);
}

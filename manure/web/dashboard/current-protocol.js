/* Strict current boundary around the pinned generated Baboon codecs.
 * No storage, no secret logging, no alternate REST requests or DTO decoders.
 */
import * as p from './current/manure/api/index.js';
import { BaboonCodecContext } from './current/BaboonSharedRuntime.js';
import { schema } from './current-schema.js';
import { ACCOUNT_API_PATH } from './account-client.js';
const ctx = BaboonCodecContext.Default;
const version = p.ClientEnvelope.BaboonDomainVersion;
// randomUUID is secure-context-only; explicitly opted-in HTTP hosting still
// has getRandomValues. Never replace correlation UUID generation with Math.random.
export function requestId() {
  const bytes=crypto.getRandomValues(new Uint8Array(16));
  bytes[6]=(bytes[6]&15)|64;bytes[8]=(bytes[8]&63)|128;
  const hex=Array.from(bytes,b=>b.toString(16).padStart(2,'0')).join('');
  return hex.slice(0,8)+'-'+hex.slice(8,12)+'-'+hex.slice(12,16)+'-'+hex.slice(16,20)+'-'+hex.slice(20);
}
const bad = () => { throw new Error('bad-response'); };
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value);

export function validate(type, value) {
  if (type.endsWith(' | None')) { if (value === null) { return; } return validate(type.slice(0,-7),value); }
  if (type.startsWith('list[')) { if (!Array.isArray(value)) { bad(); } value.forEach(v=>validate(type.slice(5,-1),v)); return; }
  if (type === 'str') {
    if (typeof value !== 'string' || /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(value)) { bad(); }
    return;
  }
  if (type === 'UUID') { if (typeof value !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)) { bad(); } return; }
  if (type === 'Int64') {
    if (typeof value !== 'string' || !/^(0|-?[1-9][0-9]*)$/.test(value) || BigInt(value) < -(1n<<63n) || BigInt(value) >= (1n<<63n)) { bad(); }
    return;
  }
  if (type === 'Int32') { if (!Number.isInteger(value) || value < -(2**31) || value >= 2**31) { bad(); } return; }
  if (type === 'bool') { if (typeof value !== 'boolean') { bad(); } return; }
  if (type === 'float') { if (typeof value !== 'number' || !Number.isFinite(value)) { bad(); } return; }
  const spec = schema[type];
  if (!spec) { bad(); }
  if (spec.enum) { if (!spec.enum.includes(value)) { bad(); } return; }
  if (!object(value)) { bad(); }
  if (spec.variants) {
    const keys = Object.keys(value);
    if (keys.length !== 1 || !Object.hasOwn(spec.variants,keys[0])) { bad(); }
    return validate(spec.variants[keys[0]],value[keys[0]]);
  }
  const keys = Object.keys(spec.fields);
  if (Object.keys(value).length !== keys.length || keys.some(k=>!Object.hasOwn(value,k))) { bad(); }
  keys.forEach(k=>validate(spec.fields[k],value[k]));
}

// A complete JSON parser, not a duplicate-key regex. JSON.parse's reviver cannot
// see duplicate keys; reject those before generated decoding, including nested.
export function parseStrict(text) {
  let pos = 0;
  function whitespace() { while (pos < text.length && /[\x20\t\r\n]/.test(text[pos])) { pos++; } }
  function string() {
    const start = pos++;
    while (pos < text.length) {
      if (text[pos] === '\\') { pos += 2; }
      else if (text[pos++] === '"') { return JSON.parse(text.slice(start,pos)); }
    }
    bad();
  }
  function value(depth) {
    if (depth > 128) { bad(); }
    whitespace();
    if (text[pos] === '"') { return string(); }
    if (text[pos] === '{') {
      pos++; whitespace(); const result = Object.create(null);
      if (text[pos] === '}') { pos++; return result; }
      while (true) {
        whitespace(); if (text[pos] !== '"') { bad(); }
        const key = string(); if (Object.hasOwn(result,key)) { bad(); }
        whitespace(); if (text[pos++] !== ':') { bad(); }
        result[key] = value(depth+1); whitespace();
        const separator = text[pos++]; if (separator === '}') { return result; } if (separator !== ',') { bad(); }
      }
    }
    if (text[pos] === '[') {
      pos++; whitespace(); const result=[];
      if (text[pos] === ']') { pos++; return result; }
      while (true) {
        result.push(value(depth+1)); whitespace(); const separator=text[pos++];
        if (separator === ']') { return result; } if (separator !== ',') { bad(); }
      }
    }
    const token = /^(?:true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)/.exec(text.slice(pos));
    if (!token) { bad(); } pos+=token[0].length; return JSON.parse(token[0]);
  }
  try { const result=value(0); whitespace(); if (pos !== text.length) { bad(); } return result; }
  catch (_error) { bad(); }
}

function local(value) {
  if (Array.isArray(value)) { return value.map(local); }
  if (!object(value)) { return value; }
  const source = typeof value.toJSON === 'function' ? value.toJSON() : value;
  const output = {};
  Object.keys(source).forEach(key => {
    if (key === '$type') { return; }
    let field = source[key];
    if (['kind','visibility','state','principalType','mode','field','countScope','contentMode'].includes(key)) {
      field = field === 'Directory' ? 'dir' : field === 'ManifestPath' ? 'manifestpath' : field === 'CandidateWindow' ? 'candidatewindow' : field === 'ExactMatches' ? 'exactmatches' : field.toLowerCase();
    }
    output[key.replace(/[A-Z]/g,letter=>'_'+letter.toLowerCase())] = local(field);
  });
  if (value instanceof p.ManifestEntry_File) { output.kind='file'; }
  if (value instanceof p.ManifestEntry_Directory) { output.kind='dir'; }
  return output;
}

async function exchange(fetch, descriptor, init) {
  const [command, expected, project] = descriptor;
  const id = requestId();
  const envelope = new p.ClientEnvelope(id,version,command);
  const wire = p.ClientEnvelope_JsonCodec.instance.encode(ctx,envelope);
  validate('ClientEnvelope',wire);
  const res = await fetch('/api/current',{method:'POST',...init,
    headers:{Accept:'application/json','Content-Type':'application/json'},body:JSON.stringify(wire)});
  const text = await res.text();
  if (text.length > 4*1024*1024) { bad(); }
  const json=parseStrict(text);validate('ServerEnvelope',json);
  const result=p.ServerEnvelope_JsonCodec.instance.decode(ctx,json);
  if (result.requestId !== id && !(result.requestId === '00000000-0000-0000-0000-000000000000' && result.result instanceof p.Result_Error && !res.ok)) { bad(); }
  if (result.result instanceof p.Result_Error) {
    const code=result.result.failure.code.replace(/[A-Z]/g,(letter,index)=>(index?'-':'')+letter.toLowerCase());
    const error=new Error(code);error.status=res.status;
    if (code === SEARCH_UNAVAILABLE) { error.reason=SEARCH_UNAVAILABLE_REASONS.get(result.result.failure.message) ?? code; }
    throw error;
  }
  if (!res.ok || !(result.result instanceof expected)) { bad(); }
  return project(result.result);
}
export const request = (fetch, descriptor) => exchange(fetch, descriptor, {credentials:'same-origin'});

// ── Retrieval mode selection (shared with the CLI and MCP: manure/manure/client.py, docs/query.md) ──
const SEARCH_UNAVAILABLE = 'search-unavailable';
export const DEFAULT_RETRIEVAL_MODE = 'hybrid';
export const FALLBACK_RETRIEVAL_MODE = 'lexical';
const NOT_CONFIGURED_REASON = 'semantic retrieval is not configured';
// The server's fixed search-unavailable reasons (Failure.message, a closed set) and their client texts. Any other
// message is untrusted and never shown: the reason is the code.
const SEARCH_UNAVAILABLE_REASONS = new Map([
  ['semantic retrieval is not configured; lexical-only capability', NOT_CONFIGURED_REASON],
  ['query embedding failed', 'query embedding failed']]);
export const hybridUnavailable = reason => 'Hybrid search is not available on this server: '+reason;
export const fallbackNotice = reason => hybridUnavailable(reason)+'; showing lexical results';
// The note for a semantic or hybrid page with unindexed in-scope items (pending, an Int64), or null.
export function pendingNote(pending) {
  if (!(pending > 0)) return null;
  return (String(pending) === '1' ? '1 item is' : pending+' items are')+' not yet indexed for semantic search; results may be incomplete';
}
// The retrieval request for a parsed query, given the modes the server offers: {mode, reason}. An explicit mode is sent
// as written (mode null when it is not offered: refused, never substituted); search text without mode: uses hybrid,
// or lexical with the reason hybrid is not used.
export function retrievalRequest(plan, offered) {
  if (plan.modeExplicit) return {mode:offered.includes(plan.mode) ? plan.mode : null, reason:null};
  if (offered.includes(DEFAULT_RETRIEVAL_MODE)) return {mode:DEFAULT_RETRIEVAL_MODE, reason:null};
  return offered.includes(FALLBACK_RETRIEVAL_MODE) ? {mode:FALLBACK_RETRIEVAL_MODE, reason:NOT_CONFIGURED_REASON} : {mode:null, reason:null};
}
// A defaulted hybrid request answered search-unavailable is re-run once lexically.
export const fallsBack = (plan, mode, error) => !plan.modeExplicit && mode === DEFAULT_RETRIEVAL_MODE && error.message === SEARCH_UNAVAILABLE;
const versionCommand = () => [new p.Command_Version(),p.Result_Version,r=>({current:r.versions.current,supported:r.versions.supported})];
// Whether a response with a gateway status (502, 503, 504) was produced by Manure rather than by a gateway in front of
// it. Manure answers 503 only, as an error envelope for the request (its nil-id overload answer included) on the API
// path, as its `unavailable` body (or the overload envelope) on the account API, or as the nil-id envelope on the
// paths of the Models view, whose requests carry no id; a gateway's error page, JSON or not, is none of these.
const NIL_REQUEST_ID = '00000000-0000-0000-0000-000000000000';
const API_PATH = '/api/current';
const MODELS_API_PATH = '/api/models';
const MANURE_GATEWAY_STATUS = 503;
const under = (path, prefix) => path === prefix || path.startsWith(prefix + '/');
function requestIdOf(init) {
  try { return JSON.parse(init.body).requestId; } catch (_error) { return null; }
}
function errorEnvelopeFor(text, id) {
  try {
    const json = parseStrict(text); validate('ServerEnvelope',json);
    const envelope = p.ServerEnvelope_JsonCodec.instance.decode(ctx,json);
    return envelope.result instanceof p.Result_Error && (envelope.requestId === id || envelope.requestId === NIL_REQUEST_ID);
  } catch (_error) { return false; } // anything that does not decode is not Manure's envelope
}
function accountUnavailable(text) {
  try {
    const body = parseStrict(text);
    return object(body) && Object.keys(body).join() === 'error' && object(body.error) && Object.keys(body.error).sort().join() === 'code,message' &&
      body.error.code === 'unavailable' && typeof body.error.message === 'string';
  } catch (_error) { return false; }
}
export function answeredByManure(path, init, status, text) {
  if (status !== MANURE_GATEWAY_STATUS) { return false; }
  // The server's overload answer is the nil-id envelope on every path.
  if (under(path,ACCOUNT_API_PATH)) { return accountUnavailable(text) || errorEnvelopeFor(text,null); }
  if (under(path,MODELS_API_PATH)) { return errorEnvelopeFor(text,null); }
  return under(path,API_PATH) && errorEnvelopeFor(text,requestIdOf(init));
}
// The liveness heartbeat: the unauthenticated Version command, which the server answers from memory (no session lookup,
// no database access, none of the per-user or per-client request limits); `signal` bounds the wait.
export const probe = (fetch, signal) => exchange(fetch, versionCommand(), {credentials:'omit',signal});

export const whoami = () => [new p.Command_Whoami(),p.Result_Identity,r=>local(r.principal)];
export const login = token => [new p.Command_Login(token),p.Result_Identity,r=>local(r.principal)];
export const logout = () => [new p.Command_Logout(),p.Result_Ok,()=>({ok:true})];
export const search = (state,limit) => [new p.Command_Search(new p.SearchQuery(
  state.q,p.SearchMode[state.mode[0].toUpperCase()+state.mode.slice(1)],
  new p.SearchFilter(state.visibility ? p.Visibility[state.visibility[0].toUpperCase()+state.visibility.slice(1)] : null,
    state.kind ? p.ArtifactKind[state.kind === 'dir' ? 'Directory' : 'File'] : null,state.createdByUser || null,state.tags,state.hostname,state.projectPath),
  limit,null)),p.Result_SearchResults,r=>local(r.page)];
export const catalogue = (cursor,state,limit) => [new p.Command_ListArtifacts(new p.CatalogueQuery(
  state.q,state.includeExpired,state.visibility ? p.Visibility[state.visibility[0].toUpperCase()+state.visibility.slice(1)] : null,
  state.itemState ? p.ArtifactState[state.itemState[0].toUpperCase()+state.itemState.slice(1)] : null,
  p.CatalogueSort[state.sort.split('_').map(s=>s[0].toUpperCase()+s.slice(1)).join('')],
  state.direction === 'asc' ? p.SortDirection.Asc : p.SortDirection.Desc,limit,cursor,state.tags,state.hostname,state.projectPath)),p.Result_Catalogue,r=>local(r.page)];
export const artifact = id => [new p.Command_GetArtifact(id),p.Result_ArtifactInfo,r=>local(r.artifact)];
export const manifest = id => [new p.Command_GetManifest(id),p.Result_ArtifactManifest,r=>local(r.manifest)];
export const grant = id => [new p.Command_CreateGrant(id),p.Result_GrantCreated,r=>local(r)];
export const remove = id => [new p.Command_DeleteArtifact(id),p.Result_Ok,()=>({ok:true})];
export const access = (id,visibility) => [new p.Command_PatchArtifact(id,new p.ArtifactPatch(null,
  p.Visibility[visibility[0].toUpperCase()+visibility.slice(1)],new p.ExpiryChange_Keep())),p.Result_ArtifactPatched,r=>{
    const value=local(r.artifact);if(r.externalPassword !== null){value.external_password=r.externalPassword;}return value;
  }];
export const rename = (id,name) => [new p.Command_PatchArtifact(id,new p.ArtifactPatch(name,null,new p.ExpiryChange_Keep())),
  p.Result_ArtifactPatched,r=>local(r.artifact)];
// seconds: from now (the server bounds it); null removes the expiry.
export const expiry = (id,seconds) => [new p.Command_PatchArtifact(id,new p.ArtifactPatch(null,null,
  seconds === null ? new p.ExpiryChange_Clear() : new p.ExpiryChange_Set(seconds))),p.Result_ArtifactPatched,r=>local(r.artifact)];
export const uploadStatus = id => [new p.Command_GetUploadStatus(id),p.Result_UploadProgress,r=>local(r.status)];
export const rotate = id => [new p.Command_RotateExternalPassword(id),p.Result_PasswordRotated,r=>local(r)];
export const externalPassword = id => [new p.Command_GetExternalPassword(id),p.Result_ExternalPasswordRetrieved,
  r=>({external_password:r.externalPassword === undefined ? null : r.externalPassword})];

export const capabilities = () => [new p.Command_GetCapabilities(),p.Result_CapabilityInfo,r=>{
  const value=local(r.capabilities);
  value.search_modes=r.capabilities.searchModes.map(mode=>mode.toLowerCase());
  return value;
}];
export const initUpload = (file,visibility,sha256,expiresInSeconds,tags) => [new p.Command_InitUpload(file.name,p.ArtifactKind.File,
  p.Visibility[visibility[0].toUpperCase()+visibility.slice(1)],expiresInSeconds,
  [new p.ManifestEntry_File(file.name,BigInt(file.size),sha256)],tags,null,null),p.Result_UploadInitialized,r=>{
    const value=local(r);value.external_password=r.externalPassword === undefined ? null : r.externalPassword;return value;
  }];
export const finishUpload = id => [new p.Command_FinishUpload(id),p.Result_UploadFinished,r=>local(r)];
export async function putChunk(fetch,id,path,offset,data,sha256,signal) {
  const response=await fetch('/api/current/artifacts/'+id+'/chunks?'+new URLSearchParams({path,offset:String(offset)}),{
    method:'PUT',credentials:'same-origin',signal,
    headers:{Accept:'application/json','Content-Type':'application/octet-stream','X-Chunk-Sha256':sha256},body:data});
  const text=await response.text();
  if(text.length>4*1024*1024) bad();
  const json=parseStrict(text);
  if(!response.ok) {
    validate('ServerEnvelope',json);
    const decoded=p.ServerEnvelope_JsonCodec.instance.decode(ctx,json);
    if(!(decoded.result instanceof p.Result_Error)) bad();
    const error=new Error(decoded.result.failure.code.replace(/[A-Z]/g,(s,i)=>(i?'-':'')+s.toLowerCase()));
    error.status=response.status;throw error;
  }
  validate('ChunkReceipt',json);
  const receipt=p.ChunkReceipt_JsonCodec.instance.decode(ctx,json);
  if(receipt.path!==path || receipt.offset!==BigInt(offset) || receipt.length!==data.size ||
    receipt.receivedBytes<BigInt(offset+data.size)) bad();
}

export const QUERY_LIMIT = 131072;
export const SEARCH_TEXT_LIMIT = 4096;
export const SORTS = Object.freeze(['name', 'kind', 'visibility', 'state', 'total_bytes', 'file_count', 'created_at', 'expires_at', 'created_by_user']);
const FIELDS = Object.freeze({
  mode: {values:['catalogue','lexical','semantic','hybrid'], detail:'Search mode'},
  access: {values:['internal','external','public'], detail:'Artifact access'},
  state: {values:['ready','uploading','publishing'], scope:'catalogue', detail:'Publication state'},
  expired: {values:['true','false'], scope:'catalogue', detail:'Include expired artifacts'},
  kind: {values:['file','dir'], scope:'retrieval', detail:'Artifact kind'},
  owner: {scope:'retrieval', detail:'Exact creator · JSON quotes allowed'},
  tag: {repeatable:true, maxScalars:128, title:'Tag', detail:'Exact tag · repeat to require all tags'},
  hostname: {maxScalars:253, title:'Hostname', detail:'Exact explicit hostname · JSON quotes allowed'},
  project: {maxScalars:4096, title:'Project path', detail:'Exact explicit project path · JSON quotes allowed'},
  sort: {values:SORTS, scope:'catalogue', detail:'Global catalogue sort'},
  direction: {values:['asc','desc'], scope:'catalogue', detail:'Catalogue sort direction'},
  text: {detail:'Exact search text · JSON quotes allowed'}
});
export class ExpressionError extends Error {
  constructor(message, start, end) { super(message); this.name = 'ExpressionError'; this.start = start; this.end = end; }
}
export function scalarBoundary(text, offset) {
  return Number.isInteger(offset) && offset >= 0 && offset <= text.length &&
    !(offset > 0 && offset < text.length && /[\uD800-\uDBFF]/.test(text[offset - 1]) && /[\uDC00-\uDFFF]/.test(text[offset]));
}
function unicode(text, start, end) {
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = text.charCodeAt(++i);
      if (next >= 0xdc00 && next <= 0xdfff) continue;
    } else if (!(code >= 0xdc00 && code <= 0xdfff)) continue;
    throw new ExpressionError('Query must contain valid Unicode scalar values.', start, end);
  }
}
function scan(text, lenient) {
  const tokens = [];
  let i = 0;
  while (i < text.length) {
    if (/\s/u.test(text[i])) { i++; continue; }
    const start = i;
    let quoted = false, escaped = false;
    while (i < text.length) {
      const char = text[i];
      if (!quoted && /\s/u.test(char)) break;
      if (escaped) escaped = false;
      else if (quoted && char === '\\') escaped = true;
      else if (char === '"') quoted = !quoted;
      i++;
    }
    if (quoted && !lenient) throw new ExpressionError('Use a complete JSON string with valid escapes.', start, i);
    tokens.push({raw:text.slice(start,i), start, end:i, unfinished:quoted});
  }
  return tokens;
}
function valueOf(raw, start, end) {
  if (!raw) throw new ExpressionError('Expected a value immediately after the colon.', start, end);
  let value;
  if (raw.startsWith('"')) {
    try { value = JSON.parse(raw); } catch (_) { throw new ExpressionError('Use a complete JSON string with valid escapes.', start, end); }
  } else {
    if (/[":]/u.test(raw)) throw new ExpressionError('Separate tokens with whitespace; quote literal colons or quotes using a JSON string.', start, end);
    value = raw;
  }
  unicode(value,start,end);
  return value;
}
// Without mode:, nonblank search text selects hybrid unless a catalogue-only field (state, expired, sort, direction)
// or a continuation cursor asks for the catalogue; modeExplicit reports whether mode: was given.
export function parseExpression(expression, {continuation = false} = {}) {
  if (expression.length > QUERY_LIMIT) throw new ExpressionError('Query exceeds '+QUERY_LIMIT+' UTF-16 code units.', QUERY_LIMIT, expression.length);
  unicode(expression,0,expression.length);
  const values = new Map(), positions = new Map(), bare = [], tags = [];
  for (const token of scan(expression,false)) {
    const colon = token.raw.startsWith('"') ? -1 : token.raw.indexOf(':');
    if (colon < 0) { bare.push({raw:token.raw,value:valueOf(token.raw,token.start,token.end)}); continue; }
    const field = token.raw.slice(0,colon).toLowerCase();
    if (!Object.hasOwn(FIELDS,field)) throw new ExpressionError('Unknown field; use a supported query field.',token.start,token.start+colon);
    if (values.has(field) && !FIELDS[field].repeatable) throw new ExpressionError('Duplicate field; specify each field once.',token.start,token.end);
    const value = valueOf(token.raw.slice(colon+1),token.start+colon+1,token.end);
    const spec = FIELDS[field];
    if (spec.values && !spec.values.includes(value)) throw new ExpressionError('Invalid '+field+' value; use '+spec.values.join(', ')+'.',token.start+colon+1,token.end);
    if (spec.maxScalars && (!value.trim() || Array.from(value).length > spec.maxScalars)) throw new ExpressionError(spec.title+' must be nonblank and at most '+spec.maxScalars+' Unicode scalar values.',token.start+colon+1,token.end);
    if (field === 'tag') {
      if (tags.includes(value)) throw new ExpressionError('Duplicate tag; specify each tag once.',token.start,token.end);
      if (tags.length === 32) throw new ExpressionError('At most 32 tags are allowed.',token.start,token.end);
      tags.push(value);
    }
    if (field === 'owner' && !value.trim()) throw new ExpressionError('Owner must not be blank.',token.start+colon+1,token.end);
    values.set(field,value); positions.set(field,token);
  }
  const explicit = values.get('mode') ?? null;
  const nonblank = values.has('text') ? values.get('text').trim() !== '' : bare.some(token=>token.value.trim() !== '');
  const catalogueOnly = [...positions.keys()].some(field=>FIELDS[field].scope === 'catalogue');
  const mode = explicit ?? (nonblank && !continuation && !catalogueOnly ? DEFAULT_RETRIEVAL_MODE : 'catalogue');
  for (const [field,token] of positions) {
    const scope = FIELDS[field].scope;
    if (scope === 'catalogue' && mode !== 'catalogue') throw new ExpressionError('Catalogue-only fields cannot be used in retrieval mode.',token.start,token.end);
    if (scope === 'retrieval' && mode === 'catalogue') throw new ExpressionError('Retrieval-only fields require lexical, semantic or hybrid mode.',token.start,token.end);
  }
  if (values.has('text') && bare.length) throw new ExpressionError('text: cannot be combined with bare search terms.',0,expression.length);
  const decoded = values.has('text') ? values.get('text') : bare.map(token=>token.value).join(' ');
  if (mode !== 'catalogue' && !decoded.trim()) throw new ExpressionError('Retrieval mode requires nonblank search text.',expression.length,expression.length);
  const q = values.has('text') || mode === 'catalogue' ? decoded : bare.map(token=>token.raw).join(' ');
  if (q.length > SEARCH_TEXT_LIMIT) throw new ExpressionError('Search text exceeds 4096 UTF-16 code units.',0,expression.length);
  return {q, mode, modeExplicit:explicit !== null, visibility:values.get('access') ?? null, itemState:values.get('state') ?? null,
    includeExpired:values.get('expired') === 'true', kind:values.get('kind') ?? null,
    tags, hostname:values.get('hostname') ?? null, projectPath:values.get('project') ?? null,
    createdByUser:values.get('owner') ?? null, sort:values.get('sort') || 'created_at', direction:values.get('direction') || 'desc'};
}
// The shortest expression that parses back to the state. An explicit mode is written; a defaulted one only when the
// default rule would resolve the fields differently, which makes it explicit.
export function serializeExpression(state) {
  const parts = [];
  if (state.visibility) parts.push('access:'+state.visibility);
  if (state.mode === 'catalogue') {
    if (state.itemState) parts.push('state:'+state.itemState);
    if (state.includeExpired) parts.push('expired:true');
    if (state.sort !== 'created_at') parts.push('sort:'+state.sort);
    if (state.direction !== 'desc') parts.push('direction:'+state.direction);
  } else {
    if (state.kind) parts.push('kind:'+state.kind);
    if (state.createdByUser) parts.push('owner:'+(/^[^\s":]+$/u.test(state.createdByUser) ? state.createdByUser : JSON.stringify(state.createdByUser)));
  }
  const literal = value => /^[^\s":]+$/u.test(value) ? value : JSON.stringify(value);
  state.tags.forEach(tag=>parts.push('tag:'+literal(tag)));
  if (state.hostname !== null) parts.push('hostname:'+literal(state.hostname));
  if (state.projectPath !== null) parts.push('project:'+literal(state.projectPath));
  const candidates = state.q ? [state.q, JSON.stringify(state.q), 'text:'+JSON.stringify(state.q)].sort((a,b)=>a.length-b.length) : [''];
  const expected = {...state,visibility:state.visibility || null,itemState:state.itemState || null,kind:state.kind || null,createdByUser:state.createdByUser || null};
  const modes = state.modeExplicit ? ['mode:'+state.mode] : ['','mode:'+state.mode];
  for (const mode of modes) for (const text of candidates) {
    const expression = [...(mode ? [mode] : []),...parts,...(text ? [text] : [])].join(' ');
    try { if (Object.entries(parseExpression(expression)).every(([field,value])=>field === 'modeExplicit' || (field === 'tags' ? JSON.stringify(value) === JSON.stringify(expected[field]) : value === expected[field]))) return expression; } catch (_) { /* Try the next lossless literal encoding. */ }
  }
  throw new ExpressionError('Query cannot be represented within the expression limit.',0,0);
}
import { preselectedIndex } from './ui/query-combobox.js';
export function acceptCompletion(expression, hint) {
  if (!scalarBoundary(expression,hint.start) || !scalarBoundary(expression,hint.end) || hint.start > hint.end ||
      typeof hint.insertText !== 'string' || !scalarBoundary(hint.insertText,hint.caret)) throw new Error('Invalid completion edit.');
  const result = expression.slice(0,hint.start)+hint.insertText+expression.slice(hint.end);
  if (result.length > QUERY_LIMIT) throw new Error('Completion exceeds query limit.');
  unicode(result,0,result.length);
  return {expression:result,caret:hint.start+hint.caret};
}
export function completeExpression(expression, caret, options) {
  if (!scalarBoundary(expression,caret) || expression.length > QUERY_LIMIT) return [];
  try { unicode(expression,0,expression.length); } catch (_) { return []; }
  const offeredModes = Array.isArray(options?.offeredModes) ? new Set(options.offeredModes) : null;
  const tokens = scan(expression,true);
  const token = tokens.find(t=>caret >= t.start && caret <= t.end);
  if (token && (token.unfinished || token.raw.startsWith('"'))) return [];
  const start = token ? token.start : caret, end = token ? token.end : caret;
  const raw = token ? token.raw : '', colon = raw.indexOf(':');
  const otherTokens = tokens.filter(t=>t!==token);
  const modeToken = otherTokens.find(t=>/^mode:/i.test(t.raw));
  const rawMode = modeToken ? modeToken.raw.slice(5).replace(/^"|"$/g,'').toLowerCase() : null;
  const mode = rawMode && FIELDS.mode.values.includes(rawMode) ? rawMode : null;
  const used = new Set(otherTokens.filter(t=>t.raw.includes(':') && !t.raw.startsWith('"')).map(t=>t.raw.split(':')[0].toLowerCase()));
  const hasBareText = otherTokens.some(t=>t.raw.startsWith('"') || !t.raw.includes(':'));
  const hasCatOnly = [...used].some(f=>FIELDS[f]?.scope === 'catalogue');
  const hasRetOnly = [...used].some(f=>FIELDS[f]?.scope === 'retrieval');
  // Without mode:, a catalogue-only field selects the catalogue and a retrieval-only field the default retrieval:
  // offer a scoped field unless a used field has the other scope.
  const offers = scope => mode === null ? ![...used].some(field=>FIELDS[field]?.scope && FIELDS[field].scope !== scope) :
    (scope === 'catalogue') === (mode === 'catalogue');
  const hints = [];
  const add = (kind,label,detail,from,to,insertText,extra) => {
    const hint = Object.assign({kind,label,detail,start:from,end:to,insertText,caret:insertText.length}, extra || null);
    try { acceptCompletion(expression,hint); hints.push(hint); } catch (_) { /* Omit edits that exceed the query boundary. */ }
  };
  if (colon >= 0 && caret > start+colon) {
    const field = raw.slice(0,colon).toLowerCase(), spec = FIELDS[field];
    const prefix = expression.slice(start+colon+1,caret);
    if (!spec || !spec.values || prefix.includes('"') || used.has(field)) return [];
    for (const value of spec.values) {
      if (!value.startsWith(prefix) || raw.slice(colon+1) === value) continue;
      if (field === 'mode') {
        if (offeredModes !== null && !offeredModes.has(value)) continue;
        if (value === 'catalogue' && hasRetOnly) continue;
        if (value !== 'catalogue' && hasCatOnly) continue;
      }
      const separator = end === expression.length ? ' ' : '';
      add('value',value,spec.detail,start+colon+1,end,value+separator,{scope:field === 'mode' ? (value === 'catalogue' ? 'catalogue' : 'retrieval') : (spec.scope || null)});
    }
  } else {
    const prefix = expression.slice(start,caret).toLowerCase();
    for (const [field,spec] of Object.entries(FIELDS)) {
      if (!field.startsWith(prefix) || used.has(field) && !spec.repeatable || spec.scope && !offers(spec.scope)) continue;
      if (field === 'text' && hasBareText) continue;
      add('field',field+':',spec.detail,start,colon >= 0 ? start+colon+1 : end,field+':',{scope:spec.scope || null});
    }
  }
  return hints.slice(0,12);
}
// Uses the shared safe preselection contract (`./ui/query-combobox.js`): auto-preselects ONLY committed `field:` value
// completions at the end of the token. Never hijacks bare words (`release tag`, `build host`, `final text`) on Enter.
export function preselectedCompletion(caret, hints) {
  if (!Array.isArray(hints) || hints.length === 0) return null;
  const first = hints[0];
  if (caret !== first.end || first.kind !== 'value') return null;
  return preselectedIndex('value', hints);
}

"""manure MCP stdio server: real JSON-RPC 2.0 + MCP (contract v0.2 §10).

Stdlib only. Newline-delimited JSON-RPC on stdin/stdout, logs to stderr.
No module-level mutable state: versions are tuples, tool schemas are built
fresh per call and never shared-mutated.
"""
from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any

MCP_VERSION = "2025-11-25"
SUPPORTED_VERSIONS = ("2025-11-25",)
SERVER_NAME = "manure"
SERVER_VERSION = "0.2.0"


def _tool_defs() -> list[dict[str, Any]]:
    ro = {"readOnlyHint": True, "destructiveHint": False,
          "idempotentHint": True, "openWorldHint": False}
    rw = {"readOnlyHint": False, "destructiveHint": True,
          "idempotentHint": False, "openWorldHint": True}
    return [
        {"name": "whoami", "description": "Return authenticated identity (user_id, type, token_id).",
         "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "list_artifacts",
         "description": "List artifacts (paginated).",
         "inputSchema": {"type": "object",
                         "properties": {"limit": {"type": "integer", "minimum": 1},
                                        "cursor": {"type": "string"},
                                        "include_expired": {"type": "boolean"}},
                         "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "search",
         "description": "Search artifacts with the dashboard expression syntax (max 131072 UTF-16 units; underlying search text max 4096 UTF-16 units). Mode: without mode:, search text runs hybrid retrieval when the server offers it, else lexical with a notice; a hybrid search the server cannot run is re-run once lexically with a notice; no text, a catalogue-only field or a cursor lists the catalogue; an explicit mode is never substituted. Results add mode (effective), notice and pending_note (items not yet indexed for semantic search). Fields: mode:catalogue|lexical|semantic|hybrid, access:internal|external|public; catalogue-only state:ready|uploading|publishing, expired:true|false, sort:name|created_at|expires_at|total_bytes|file_count|visibility|state|kind|created_by_user, direction:asc|desc; retrieval-only kind:file|dir, owner:<exact user>; all modes tag:<exact tag> (repeatable AND), hostname:<exact host>, project:<exact path>. Bare text is search text; text:<JSON string> preserves exact text and literal colons. Metadata fields conjoin, with no duplicates except up to 32 distinct tag fields. Retrieval requires text and rejects cursor; quoted retrieval phrases/OR/NOT belong to the search engine, not metadata Boolean syntax. Defaults: expired:false sort:created_at direction:desc.",
         "inputSchema": {"type": "object",
                         "properties": {"query": {"type": "string", "maxLength": 131072},
                                        "limit": {"type": "integer", "minimum": 1},
                                        "cursor": {"type": "string"}},
                         "required": ["query"], "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "get_artifact", "description": "Inspect one artifact.",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "get_manifest", "description": "Authorized manifest with hashes and empty dirs.",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "upload_artifact", "description": "Upload a file or directory (chunk-resumed, atomic publish). Browser content URLs provide local viewers for Markdown, images/SVG, PDF, Mermaid (.mmd/.mermaid) and Graphviz (.dot/.gv) when enabled; upload source files directly. Downloads/fetch preserve original bytes; directories remain static sites. editable: true opens the artifact for editing: everyone who can read it can save values (Markdown: HTML form controls with a name and task-list items; HTML pages: the script __manure/editable.js), which get_values returns.",
         "inputSchema": {"type": "object",
                         "properties": {"local_path": {"type": "string"},
                                        "access": {"type": "string", "enum": ["internal", "external", "public"]},
                                        "expires_in_s": {"type": ["integer", "null"]},
                                        "name": {"type": "string"},
                                        "tags": {"type": "array", "items": {"type": "string", "minLength": 1, "maxLength": 128}, "maxItems": 32, "uniqueItems": True},
                                        "hostname": {"type": ["string", "null"], "minLength": 1, "maxLength": 253},
                                        "project_path": {"type": ["string", "null"], "minLength": 1, "maxLength": 4096},
                                        "editable": {"type": "boolean"}},
                         "required": ["local_path", "access"], "additionalProperties": False},
         "annotations": dict(rw)},
        {"name": "fetch_artifact", "description": "Fetch an artifact to a directory (resumed, verified).",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"},
                                        "dest_dir": {"type": "string"},
                                        "password": {"type": ["string", "null"]}},
                         "required": ["artifact_id", "dest_dir"], "additionalProperties": False},
         "annotations": dict(rw)},
        {"name": "delete_artifact", "description": "Delete an artifact (any state).",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(rw)},
        {"name": "rotate_external_password", "description": "Rotate an external password (returns once).",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(rw)},
        {"name": "get_values",
         "description": "Read what readers entered into an editable artifact: values (key to JSON value), revision (number of edits so far), updated_at and editable. A key exists once somebody changed that input; a missing key means it was left as the document declares it. edits: also return that many of the latest edits (revision, created_at, author, set, remove), newest first.",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"},
                                        "edits": {"type": "integer", "minimum": 1}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(ro)},
        {"name": "set_values",
         "description": "Write values of an editable artifact as one edit: every key of set gets its JSON value, every key of remove is removed, together; the later edit of a key holds. Fails with not-editable while the artifact is closed. A number is stored as an integer or a double; the CLI (manure set-values) stores any JSON text exactly.",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"},
                                        "set": {"type": "object"},
                                        "remove": {"type": "array", "items": {"type": "string"}}},
                         "required": ["artifact_id"], "additionalProperties": False},
         "annotations": dict(rw)},
        {"name": "set_editable",
         "description": "Open an artifact for editing by everyone who can read it, or close it (editable: false). Closing keeps the values and refuses further edits.",
         "inputSchema": {"type": "object",
                         "properties": {"artifact_id": {"type": "string"},
                                        "editable": {"type": "boolean"}},
                         "required": ["artifact_id", "editable"], "additionalProperties": False},
         "annotations": dict(rw)},
    ]


def _tool_schema(name: str) -> dict[str, Any] | None:
    for t in _tool_defs():
        if t["name"] == name:
            return t
    return None


def _client_from_env(client_module: Any | None = None):
    from manure.client import (ManureClient, MissingCredentials, _exact_credential,
        check_secret_pair_ambiguity, insecure_http_from_env, resolve_secret_pair,
        strip_secret_value, validate_url_before_network)
    MC = getattr(client_module, "ManureClient", None) if client_module is not None else None
    if MC is None:
        MC = ManureClient
    url_direct = os.environ.get("MANURE_URL")
    url_file = strip_secret_value(os.environ.get("MANURE_URL_FILE"))
    tok_direct = os.environ.get("MANURE_TOKEN")
    tok_file = strip_secret_value(os.environ.get("MANURE_TOKEN_FILE"))
    # Presence is checked across BOTH pairs before validating a direct value
    # or opening any configured file. A FIFO/missing file cannot mask ambiguity.
    check_secret_pair_ambiguity(url_direct, url_file, kind="url")
    check_secret_pair_ambiguity(tok_direct, tok_file, kind="token")
    allow_http = insecure_http_from_env(os.environ.get("MANURE_ALLOW_INSECURE_HTTP"))
    _exact_credential(tok_direct)
    api_base = resolve_secret_pair(url_direct, url_file, kind="url")
    if api_base is None:
        raise MissingCredentials("MANURE_URL is required")
    validate_url_before_network(api_base, allow_http)
    token = resolve_secret_pair(tok_direct, tok_file, kind="token")
    cache = strip_secret_value(os.environ.get("MANURE_CACHE_DIR"))
    cache_dir = Path(cache) if cache is not None else Path.home() / ".cache" / "manure"
    return MC(api_base, token=token, cache_dir=cache_dir, allow_insecure_http=allow_http)


def _validate_call_args(name: str, args: Any) -> str | None:
    """Return error string if invalid params, else None (enforces minima)."""
    schema = _tool_schema(name)
    if schema is None:
        return f"unknown tool: {name}"
    if not isinstance(args, dict):
        return "arguments must be an object"
    props = schema["inputSchema"].get("properties", {})
    required = schema["inputSchema"].get("required", [])
    for r in required:
        if r not in args:
            return f"missing required: {r}"
    for k in args:
        if k not in props:
            return f"unexpected argument: {k}"
    for k, v in args.items():
        spec = props.get(k, {})
        t = spec.get("type")
        allowed = [t] if isinstance(t, str) else list(t or [])
        if v is None and "null" in allowed:
            continue  # explicit null: contract-valid omitted value
        if t == "string" and not isinstance(v, str):
            return f"{k} must be string"
        if isinstance(t, list) and "string" in t and not isinstance(v, str):
            return f"{k} must be string"
        if t == "integer" and not (isinstance(v, int) and not isinstance(v, bool)):
            return f"{k} must be integer"
        if isinstance(t, list) and "integer" in t and not (isinstance(v, int) and not isinstance(v, bool)):
            return f"{k} must be integer"
        if t == "array" and (not isinstance(v, list) or any(not isinstance(item, str) for item in v)):
            return f"{k} must be a string array"
        if t == "boolean" and not isinstance(v, bool):
            return f"{k} must be boolean"
        if t == "object" and not isinstance(v, dict):
            return f"{k} must be an object"
        if "minimum" in spec and isinstance(v, int) and not isinstance(v, bool):
            if v < int(spec["minimum"]):
                return f"{k} below minimum"
        if k == "access" and v not in ("internal", "external", "public"):
            return "access must be internal|external|public"
    if name == "upload_artifact":
        from manure.metadata import validate_metadata
        try:
            validate_metadata(args.get("tags", []), args.get("hostname"), args.get("project_path"))
        except ValueError as error:
            return str(error)
    return None


def handle_tools_call(name: str, arguments: dict[str, Any], client_module: Any | None = None) -> dict[str, Any]:
    """Execute one tool call; domain faults -> isError envelope (never raise)."""
    from manure.client import ManureError, dumps_json
    try:
        client = _client_from_env(client_module)
    except ManureError as e:
        return {"content": [{"type": "text", "text": json.dumps({"code": e.code, "message": e.message})}],
                "isError": True}
    except Exception:
        return {"content": [{"type": "text", "text": json.dumps({"code": "missing-credentials", "message": "bad credentials"})}],
                "isError": True}
    try:
        if name == "whoami":
            res = client.whoami()
        elif name == "list_artifacts":
            res = client.list_artifacts(limit=arguments.get("limit"), cursor=arguments.get("cursor"),
                                        include_expired=bool(arguments.get("include_expired", False)))
        elif name == "search":
            return _search(client, arguments)
        elif name == "get_artifact":
            res = client.get_artifact(arguments["artifact_id"])
        elif name == "get_manifest":
            res = client.get_manifest(arguments["artifact_id"])
        elif name == "upload_artifact":
            res = client.upload_path(arguments["local_path"], access=arguments["access"],
                                     name=arguments.get("name"),
                                     expires_in_s=arguments.get("expires_in_s"), tags=arguments.get("tags"),
                                     hostname=arguments.get("hostname"), project_path=arguments.get("project_path"),
                                     editable=bool(arguments.get("editable", False)))
        elif name == "fetch_artifact":
            res = client.fetch_to_dest(arguments["artifact_id"], arguments["dest_dir"],
                                       password=arguments.get("password"))
        elif name == "delete_artifact":
            res = client.delete(arguments["artifact_id"])
        elif name == "rotate_external_password":
            res = client.rotate_password(arguments["artifact_id"])
        elif name == "get_values":
            res = client.get_values(arguments["artifact_id"])
            if arguments.get("edits") is not None:
                res["edits"] = client.list_edits(arguments["artifact_id"], limit=arguments["edits"])["edits"]
        elif name == "set_values":
            res = client.set_values(arguments["artifact_id"], arguments.get("set"), arguments.get("remove"))
        elif name == "set_editable":
            res = client.set_editable(arguments["artifact_id"], arguments["editable"])
        else:
            return {"content": [{"type": "text", "text": json.dumps({"code": "bad-envelope", "message": "unknown tool"})}],
                    "isError": True}
    except ManureError as e:
        return {"content": [{"type": "text", "text": json.dumps({"code": e.code, "message": e.message})}],
                "isError": True}
    except Exception:
        # Sanitized: never echo arguments (may contain password/paths).
        return {"content": [{"type": "text", "text": json.dumps({"code": "internal", "message": "tool failed"})}],
                "isError": True}
    # Stored values are written as they are stored (`JsonText`), not as Python would write them anew.
    return {"content": [{"type": "text", "text": dumps_json(res, sort_keys=True)}]}


def _search(client: Any, arguments: dict[str, Any]) -> dict[str, Any]:
    """Expression search; the page plus effective mode, notice and pending note."""
    from manure.client import ManureError
    notices: list[str] = []
    try:
        found = client.search_expression(arguments["query"], limit=arguments.get("limit"),
                                         cursor=arguments.get("cursor"), notify=notices.append)
    except ManureError as e:
        # A fallback notice precedes its lexical request; keep it when that request fails.
        failure = {"code": e.code, "message": e.message, **({"notice": notices[0]} if notices else {})}
        return {"content": [{"type": "text", "text": json.dumps(failure)}], "isError": True}
    result = {**found.page, "mode": found.mode, "notice": found.notice, "pending_note": found.pending_note}
    return {"content": [{"type": "text", "text": json.dumps(result, sort_keys=True)}], "structuredContent": result}


def _err(id_val: Any, code: int, message: str) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": id_val, "error": {"code": code, "message": message}}


def _valid_id(value: Any) -> bool:
    # Explicit null IDs are invalid (absent id = notification instead).
    if value is None:
        return False
    if isinstance(value, bool):
        return False
    return isinstance(value, (str, int))


def _validate_initialize_params(params: Any) -> str | None:
    # Official MCP initialize schema: protocolVersion (string, required),
    # capabilities (object, required), clientInfo (object with name/version).
    if not isinstance(params, dict):
        return "params must be an object"
    ver = params.get("protocolVersion")
    if not isinstance(ver, str):
        return "protocolVersion must be a string"
    caps = params.get("capabilities")
    if not isinstance(caps, dict):
        return "capabilities must be an object"
    # Typed standard capability members (MCP lifecycle schema): known members
    # must be objects; roots.listChanged, if present, must be boolean.
    for member in ("roots", "sampling", "elicitation", "experimental",
                   "tools", "resources", "prompts", "logging", "completions"):
        if member in caps and not isinstance(caps[member], dict):
            return f"capabilities.{member} must be an object"
    roots = caps.get("roots")
    if isinstance(roots, dict) and "listChanged" in roots \
            and not isinstance(roots["listChanged"], bool):
        return "capabilities.roots.listChanged must be a boolean"
    ci = params.get("clientInfo")
    if not isinstance(ci, dict):
        return "clientInfo must be an object"
    if not isinstance(ci.get("name"), str) or not isinstance(ci.get("version"), str):
        return "clientInfo.name/version must be strings"
    return None


def _validate_no_or_meta_params(params: Any) -> str | None:
    """ping accepts absent/empty or {_meta: {...}} only (B6)."""
    if params is None:
        # Distinguish absent (caller passes {}) from explicit null upstream;
        # direct None here means absent.
        return None
    if not isinstance(params, dict):
        return "params must be an object"
    if not params:
        return None
    if set(params.keys()) == {"_meta"} and isinstance(params["_meta"], dict):
        return None
    return "Invalid params"


def _validate_list_params(params: Any) -> str | None:
    """tools/list accepts absent/empty, {_meta}, and optional string cursor."""
    if params is None:
        return None
    if not isinstance(params, dict):
        return "params must be an object"
    allowed = {"_meta", "cursor"}
    for k in params:
        if k not in allowed:
            return f"unexpected param: {k}"
    if "_meta" in params and not isinstance(params["_meta"], dict):
        return "_meta must be an object"
    if "cursor" in params and not isinstance(params["cursor"], str):
        return "cursor must be a string"
    return None


def main() -> None:
    stdin = sys.stdin.buffer
    stdout = sys.stdout
    initialized = False
    notified = False
    for raw in stdin:
        try:
            try:
                line = raw.decode("utf-8")
            except Exception:
                stdout.write(json.dumps(_err(None, -32700, "Parse error")) + "\n")
                stdout.flush()
                continue
            if line.strip() == "":
                continue
            try:
                msg = json.loads(line)
            except Exception:
                stdout.write(json.dumps(_err(None, -32700, "Parse error")) + "\n")
                stdout.flush()
                continue
            if isinstance(msg, list):
                stdout.write(json.dumps(_err(None, -32600, "Invalid Request")) + "\n")
                stdout.flush()
                continue
            if not isinstance(msg, dict) or msg.get("jsonrpc") != "2.0":
                mid0 = msg.get("id") if isinstance(msg, dict) and "id" in msg else None
                mid0 = mid0 if _valid_id(mid0) else None
                stdout.write(json.dumps(_err(mid0, -32600, "Invalid Request")) + "\n")
                stdout.flush()
                continue
            method = msg.get("method")
            if not isinstance(method, str):
                mid1 = msg.get("id") if "id" in msg else None
                mid1 = mid1 if _valid_id(mid1) else None
                stdout.write(json.dumps(_err(mid1, -32600, "Invalid Request")) + "\n")
                stdout.flush()
                continue
            has_id = "id" in msg
            mid = msg.get("id")
            if has_id and not _valid_id(mid):
                stdout.write(json.dumps(_err(None, -32600, "Invalid Request")) + "\n")
                stdout.flush()
                continue
            if "params" in msg and msg["params"] is None:
                # Explicit null params are invalid for every MCP request/notification.
                if has_id:
                    stdout.write(json.dumps(_err(mid, -32602, "Invalid params")) + "\n")
                    stdout.flush()
                continue
            params = msg.get("params", {})
            # notifications/* never get a response (distinguished by absent id
            # for generic notifications, and by prefix for lifecycle).
            if method.startswith("notifications/"):
                if method == "notifications/initialized":
                    # B6: only a valid id-less notification advances lifecycle.
                    if has_id:
                        stdout.write(json.dumps(_err(None, -32600, "Invalid Request")) + "\n")
                        stdout.flush()
                        continue
                    if params is None or params == {}:
                        valid_notif = True
                    elif isinstance(params, dict) and set(params.keys()) == {"_meta"} and isinstance(params["_meta"], dict):
                        valid_notif = True
                    else:
                        valid_notif = False
                    if valid_notif and initialized:
                        notified = True
                continue
            if has_id is False:
                # Notification-form request (no id): no response per JSON-RPC.
                continue
            if method == "initialize":
                perr = _validate_initialize_params(params)
                if perr is not None:
                    stdout.write(json.dumps(_err(mid, -32602, perr)) + "\n")
                    stdout.flush()
                    continue
                asked = params.get("protocolVersion")
                chosen = asked if asked in SUPPORTED_VERSIONS else MCP_VERSION
                initialized = True
                stdout.write(json.dumps({"jsonrpc": "2.0", "id": mid,
                                         "result": {"protocolVersion": chosen,
                                                    "capabilities": {"tools": {}},
                                                    "serverInfo": {"name": SERVER_NAME,
                                                                   "version": SERVER_VERSION}}}) + "\n")
                stdout.flush()
                continue
            if method == "ping":
                perr = _validate_no_or_meta_params(params)
                if perr is not None:
                    stdout.write(json.dumps(_err(mid, -32602, perr)) + "\n")
                    stdout.flush()
                    continue
                stdout.write(json.dumps({"jsonrpc": "2.0", "id": mid, "result": {}}) + "\n")
                stdout.flush()
                continue
            if method == "tools/list":
                if not (initialized and notified):
                    stdout.write(json.dumps(_err(mid, -32002, "Server not initialized")) + "\n")
                    stdout.flush()
                    continue
                perr = _validate_list_params(params)
                if perr is not None:
                    stdout.write(json.dumps(_err(mid, -32602, perr)) + "\n")
                    stdout.flush()
                    continue
                stdout.write(json.dumps({"jsonrpc": "2.0", "id": mid,
                                         "result": {"tools": _tool_defs()}}) + "\n")
                stdout.flush()
                continue
            if method == "tools/call":
                if not (initialized and notified):
                    stdout.write(json.dumps(_err(mid, -32002, "Server not initialized")) + "\n")
                    stdout.flush()
                    continue
                if not isinstance(params, dict):
                    stdout.write(json.dumps(_err(mid, -32602, "Invalid params")) + "\n")
                    stdout.flush()
                    continue
                tname = params.get("name")
                targs = params.get("arguments", {})
                if not isinstance(tname, str) or not isinstance(targs, dict):
                    stdout.write(json.dumps(_err(mid, -32602, "Invalid params")) + "\n")
                    stdout.flush()
                    continue
                perr = _validate_call_args(tname, targs)
                if perr is not None:
                    stdout.write(json.dumps(_err(mid, -32602, perr)) + "\n")
                    stdout.flush()
                    continue
                try:
                    result = handle_tools_call(tname, targs, None)
                except Exception:
                    stdout.write(json.dumps(_err(mid, -32603, "Internal error")) + "\n")
                    stdout.flush()
                    continue
                stdout.write(json.dumps({"jsonrpc": "2.0", "id": mid, "result": result}) + "\n")
                stdout.flush()
                continue
            stdout.write(json.dumps(_err(mid, -32601, "Method not found")) + "\n")
            stdout.flush()
        except Exception:
            try:
                stdout.write(json.dumps(_err(None, -32603, "Internal error")) + "\n")
                stdout.flush()
            except Exception:
                pass


if __name__ == "__main__":
    main()

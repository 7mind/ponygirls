"""The embedding manifest a vLLM server reports of itself, and the stamp on its embedding answers.

Standard library only. Two users: vLLM loads the module as middleware (`--middleware embedding_manifest.Serving`),
and the launcher (`model-runtime.py`) reads a manifest with it before it starts vLLM.

The document is `embedding-manifest-v1`. Its members, its bounds and its id are those of the services' reader,
`shared/retrieval-core/src/main/scala/ponygirls/retrieval/EmbeddingManifest.scala`; both pass the cases of
`shared/retrieval-core/src/test/resources/embedding-manifest-cases.json`. Beyond the format this reader refuses a
document that names a member twice: what it serves is then what every reader takes it for.
"""
import hashlib
import hmac
import json
import os
import re

FORMAT = "embedding-manifest-v1"
SPACE_VERSION = "embedding-space-v2"
NORMALIZATION = "cosine"
# The most bytes of a manifest's document as UTF-8.
MAX_BYTES = 16384
MAX_NAME_LENGTH = 512
MAX_PREFIX_LENGTH = 1024
# The most dimensions of a vector a service indexes.
MAX_DIMENSIONS = 4000
MAX_NATIVE_DIMENSIONS = 65536
MAX_WIDTHS = 32
# The reader's whole numbers are 32-bit.
MAX_WHOLE = 2**31 - 1
# JSON writers differ in whether they escape U+007F to U+009F, so no text of a manifest holds one: an id and a
# document's length are then the same whoever writes them.
FIRST_UNSTABLE_CONTROL = 0x7F
LAST_UNSTABLE_CONTROL = 0x9F
IDENTITY_MEMBERS = ("format", "model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization")
DETAIL_MEMBERS = ("name", "weights", "runtime", "dtype", "pooling", "maxInputTokens", "nativeDimensions", "matryoshka")
WEIGHTS = re.compile("[0-9a-f]{64}")

# The variable that names the manifest file a server reports.
MANIFEST_ENVIRONMENT = "CHRONICLE_EMBEDDING_MANIFEST"
# The variable that states the SHA-256 (digest) of that file's bytes as they were checked before the start.
DIGEST_ENVIRONMENT = "CHRONICLE_EMBEDDING_MANIFEST_SHA256"
# The variable vLLM takes its API key from when no `--api-key` option is given.
KEY_ENVIRONMENT = "VLLM_API_KEY"
# The module attribute vLLM is given as its middleware.
SERVING = "Serving"
EMBEDDINGS_PATH = "/v1/embeddings"
MANIFEST_PATH = "/v1/embeddings/manifest"
SPACE_HEADER = b"x-embedding-space"


class ManifestError(Exception):
    """A refused manifest. The message is a fixed text: it never holds a text of the document."""


def _check(ok, detail):
    if not ok:
        raise ManifestError(detail)


def _units(text):
    """The length the services' reader measures: UTF-16 units."""
    return len(text.encode("utf-16-le")) // 2


def _members(value, required, optional):
    _check(all(name in value for name in required) and all(name in required or name in optional for name in value),
           "the manifest's members are not those of its format")


def _text(value, name):
    member = value[name]
    _check(isinstance(member, str), "a member of the manifest is no text")
    try:
        member.encode("utf-8")
    except UnicodeEncodeError:
        raise ManifestError("a text of the manifest is no Unicode text") from None
    return member


def _stable(texts):
    _check(not any(FIRST_UNSTABLE_CONTROL <= ord(character) <= LAST_UNSTABLE_CONTROL for text in texts for character in text),
           "a text of the manifest holds a control character of U+007F to U+009F")


def _whole(member, detail):
    _check(type(member) is int and -MAX_WHOLE - 1 <= member <= MAX_WHOLE, detail)
    return member


def space_id(model, revision, dimensions, send_dimensions, query_prefix, document_prefix, normalization):
    """The id of an embedding space: the SHA-256 of the UTF-8 bytes of its compact JSON array, written with only the
    escapes JSON requires."""
    descriptor = [SPACE_VERSION, model, revision, dimensions, send_dimensions, query_prefix, document_prefix, normalization]
    return hashlib.sha256(json.dumps(descriptor, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).hexdigest()


class Manifest:
    """A valid manifest: `document`, its members in the format's order (`details` absent when there are none); `id`,
    the id of its embedding space; `body`, the document in UTF-8 as it is served: the very bytes a reported manifest
    was read from, so that one digest names what was checked, what is read at the start and what is answered; else
    the document as compact JSON."""

    def __init__(self, document, body):
        self.document = document
        self.id = space_id(*(document[name] for name in IDENTITY_MEMBERS[1:]))
        self.body = body


def parse(document):
    """The valid manifest of a JSON value, else ManifestError. Details may be absent or null (a declared identity)."""
    _check(isinstance(document, dict), "the manifest is no JSON object")
    _members(document, IDENTITY_MEMBERS, ("details",))
    _check(_text(document, "format") == FORMAT, "the manifest is of another format")
    _check(isinstance(document["sendDimensions"], bool), "a member of the manifest is no truth value")
    model, revision = _text(document, "model"), _text(document, "revision")
    prefixes = (_text(document, "queryPrefix"), _text(document, "documentPrefix"))
    dimensions = _whole(document["dimensions"], "a member of the manifest is no whole number")
    _check(model != "" and revision != "" and 1 <= dimensions <= MAX_DIMENSIONS and _text(document, "normalization") == NORMALIZATION,
           "the manifest's embedding space is invalid")
    _check(_units(model) <= MAX_NAME_LENGTH and _units(revision) <= MAX_NAME_LENGTH, "the manifest's model or revision is too long")
    _check(all(_units(prefix) <= MAX_PREFIX_LENGTH for prefix in prefixes), "a prefix of the manifest is too long")
    _stable((model, revision, *prefixes))
    valid = {name: document[name] for name in IDENTITY_MEMBERS}
    details = document.get("details")
    if details is not None:
        _check(isinstance(details, dict), "the manifest's details are no JSON object")
        _members(details, DETAIL_MEMBERS, ())
        _check(isinstance(details["matryoshka"], list), "the manifest's Matryoshka widths are no list")
        widths = [_whole(width, "a Matryoshka width of the manifest is no whole number") for width in details["matryoshka"]]
        texts = [_text(details, name) for name in ("name", "runtime", "dtype", "pooling")]
        weights = _text(details, "weights")
        tokens, native = (_whole(details[name], "a member of the manifest is no whole number") for name in ("maxInputTokens", "nativeDimensions"))
        _stable((*texts, weights))
        _check(all(text != "" and _units(text) <= MAX_NAME_LENGTH for text in texts), "a text of the manifest's details is empty or too long")
        _check(WEIGHTS.fullmatch(weights) is not None, "the manifest's weights are not a SHA-256")
        _check(tokens >= 1, "the manifest names no input tokens")
        _check(1 <= native <= MAX_NATIVE_DIMENSIONS and dimensions <= native, "the manifest's native dimensions are outside their bounds")
        _check(len(widths) <= MAX_WIDTHS and len(set(widths)) == len(widths) and all(1 <= width <= native for width in widths),
               "the manifest's Matryoshka widths are invalid")
        _check(dimensions == native or dimensions in widths, "the manifest's dimensions are neither native nor a Matryoshka width")
        valid["details"] = {name: details[name] for name in DETAIL_MEMBERS}
    return Manifest(valid, json.dumps(valid, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))


def _object(pairs):
    members = dict(pairs)
    _check(len(members) == len(pairs), "the manifest names a member twice")
    return members


def reported(data):
    """The manifest a server reports, of the bytes of its document: at most MAX_BYTES of UTF-8, valid, with details.
    Its body is `data`."""
    _check(len(data) <= MAX_BYTES, "the manifest is larger than its bound")
    try:
        document = json.loads(data.decode("utf-8"), object_pairs_hook=_object)
    except UnicodeDecodeError:
        raise ManifestError("the manifest is no UTF-8 text") from None
    except (ValueError, RecursionError):
        raise ManifestError("the manifest is no JSON") from None
    manifest = parse(document)
    _check("details" in manifest.document, "the manifest has no details: a server states them")
    _check(len(manifest.body) <= MAX_BYTES, "the manifest is larger than its bound")
    return Manifest(manifest.document, data)


def read(path):
    """The bytes of the manifest file at `path`, no more than one beyond the bound (which `reported` then refuses)."""
    try:
        with open(path, "rb") as stream:
            return stream.read(MAX_BYTES + 1)
    except OSError:
        raise ManifestError("the manifest file cannot be read") from None


def digest(data):
    """What DIGEST_ENVIRONMENT states of a manifest file's bytes."""
    return hashlib.sha256(data).hexdigest()


class ManifestMiddleware:
    """ASGI middleware of a server that reports `manifest`.

    A GET of MANIFEST_PATH is answered with the manifest's body, and no other method is served there. Every answer of
    status 200 to a POST of EMBEDDINGS_PATH gets the header SPACE_HEADER with the manifest's id; no other answer
    does, and no body is read or changed.

    vLLM puts the middleware of its `--middleware` option outside its own, its authentication among them, so a request
    this class answers never reaches vLLM's check. The manifest is therefore guarded here, by vLLM's rule: with a
    `key`, a request for MANIFEST_PATH without `Authorization: Bearer <key>` is answered 401, whatever its method;
    without a key the manifest is open. The key must be the one vLLM guards the embedding operation with. `Serving`
    takes it from KEY_ENVIRONMENT as vLLM does, and the launcher gives vLLM no other; a vLLM given `--api-key` by
    hand guards with that key instead, which this class does not learn.
    """

    def __init__(self, app, manifest, key):
        self.app = app
        self.body = manifest.body
        self.stamp = (SPACE_HEADER, manifest.id.encode("ascii"))
        self.key = hashlib.sha256(key.encode("utf-8")).digest() if key else None

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        path = scope["path"].removeprefix(scope.get("root_path", ""))
        if path == MANIFEST_PATH:
            return await self.report(scope, send)
        if path == EMBEDDINGS_PATH and scope["method"] == "POST":
            return await self.app(scope, receive, self.stamping(send))
        return await self.app(scope, receive, send)

    def authorized(self, scope):
        if self.key is None:
            return True
        value = next((value for name, value in scope["headers"] if name.lower() == b"authorization"), b"").decode("latin-1")
        scheme, _, credential = value.partition(" ")
        return scheme.lower() == "bearer" and hmac.compare_digest(hashlib.sha256(credential.encode("utf-8")).digest(), self.key)

    async def report(self, scope, send):
        if not self.authorized(scope):
            return await answer(send, 401, b'{"error":"Unauthorized"}', [])
        if scope["method"] != "GET":
            return await answer(send, 405, b'{"error":"Method Not Allowed"}', [(b"allow", b"GET")])
        return await answer(send, 200, self.body, [])

    def stamping(self, send):
        async def stamped(message):
            if message["type"] == "http.response.start" and message["status"] == 200:
                headers = [pair for pair in message.get("headers", ()) if pair[0].lower() != SPACE_HEADER]
                message = {**message, "headers": [*headers, self.stamp]}
            await send(message)
        return stamped


async def answer(send, status, body, headers):
    await send({"type": "http.response.start", "status": status,
                "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode("ascii")), *headers]})
    await send({"type": "http.response.body", "body": body})


def __getattr__(name):
    """`Serving`, the middleware class of the manifest the environment names.

    vLLM takes this attribute while it builds its application: after the model is loaded, before it listens. The file
    MANIFEST_ENVIRONMENT names is read then, once, and must be the file that was checked before the start: its bytes
    have the digest DIGEST_ENVIRONMENT states (the launcher states it of the bytes it validated against the weights
    and the served model; who starts vLLM by hand states it of the file meant). A missing variable or file, bytes of
    another digest and an invalid manifest end the process there with one line, where a failure in the class's
    constructor would be taken by the server for an application without start-up protocol and leave it listening.
    The key is the one vLLM itself takes from KEY_ENVIRONMENT.
    """
    if name != SERVING:
        raise AttributeError(f"module {__name__!r} has no attribute {name!r}")
    try:
        _check(MANIFEST_ENVIRONMENT in os.environ, f"{MANIFEST_ENVIRONMENT} names no manifest file")
        _check(DIGEST_ENVIRONMENT in os.environ, f"{DIGEST_ENVIRONMENT} states no SHA-256 of the manifest file")
        data = read(os.environ[MANIFEST_ENVIRONMENT])
        _check(digest(data) == os.environ[DIGEST_ENVIRONMENT], "the manifest file is not the one that was checked (its SHA-256 is another)")
        manifest = reported(data)
    except ManifestError as error:
        raise SystemExit(f"Embedding manifest refused: {error}") from None
    key = os.environ.get(KEY_ENVIRONMENT)

    class Serving(ManifestMiddleware):
        def __init__(self, app):
            super().__init__(app, manifest, key)
    return Serving

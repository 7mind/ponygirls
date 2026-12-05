"""The embedding manifest module against the shared cases and a stub ASGI application; no vLLM, no network."""
import asyncio
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock

MODULE_PATH = Path(os.environ.get("CHRONICLE_EMBEDDING_MANIFEST_MODULE", Path(__file__).parents[1] / "pkg/chronicle/embedding_manifest.py"))
CASES_PATH = Path(os.environ.get("EMBEDDING_MANIFEST_CASES", Path(__file__).parents[2] / "shared/retrieval-core/src/test/resources/embedding-manifest-cases.json"))
spec = importlib.util.spec_from_file_location("embedding_manifest", MODULE_PATH)
manifests = importlib.util.module_from_spec(spec)
spec.loader.exec_module(manifests)
cases = json.loads(CASES_PATH.read_text())
# The first valid case: the space the services embed with today, as a server reports it.
TODAY = cases["valid"][0]
KEY = "local-key"


def texts(value):
    """Every text of a JSON value that is long enough to be recognised in a message."""
    if isinstance(value, dict):
        return [text for member in value.values() for text in texts(member)]
    if isinstance(value, list):
        return [text for member in value for text in texts(member)]
    return [value] if isinstance(value, str) and len(value) > 12 else []


class Application:
    """A stub ASGI application: it answers with the messages it was given and keeps the scopes that reached it."""

    def __init__(self, *messages):
        self.messages = messages
        self.scopes = []

    async def __call__(self, scope, receive, send):
        self.scopes.append(scope)
        for message in self.messages:
            await send(message)


def answer_of(status, *bodies, headers=((b"content-type", b"application/json"),)):
    start = {"type": "http.response.start", "status": status, "headers": list(headers)}
    return (start, *({"type": "http.response.body", "body": body, "more_body": index < len(bodies) - 1} for index, body in enumerate(bodies)))


def exchange(middleware, method, path, headers=(), root_path=""):
    sent = []

    async def receive():
        return {"type": "http.request", "body": b"", "more_body": False}

    async def send(message):
        sent.append(message)
    asyncio.run(middleware({"type": "http", "method": method, "path": path, "root_path": root_path, "headers": list(headers)}, receive, send))
    return sent


def bearer(key):
    return [(b"authorization", b"Bearer " + key.encode())]


def stamps(sent):
    return [value for name, value in sent[0]["headers"] if name == manifests.SPACE_HEADER]


class DocumentTests(unittest.TestCase):
    def test_every_valid_document_of_the_shared_cases_gives_its_id(self):
        self.assertTrue(cases["valid"])
        for case in cases["valid"]:
            with self.subTest(case["name"]):
                manifest = manifests.parse(case["document"])
                self.assertEqual(manifest.id, case["id"])
                self.assertEqual(manifests.parse(json.loads(manifest.body)).id, case["id"])

    def test_every_refused_document_of_the_shared_cases_is_refused_without_a_text_of_it(self):
        self.assertTrue(cases["refused"])
        for case in cases["refused"]:
            with self.subTest(case["name"]):
                with self.assertRaises(manifests.ManifestError) as refusal:
                    manifests.parse(case["document"])
                self.assertFalse([text for text in texts(case["document"]) if text in str(refusal.exception)])

    def test_a_document_is_written_compact_with_its_members_in_the_formats_order(self):
        shuffled = dict(reversed(TODAY["document"].items()), details=dict(reversed(TODAY["document"]["details"].items())))
        manifest = manifests.parse(shuffled)
        self.assertEqual(list(manifest.document), [*manifests.IDENTITY_MEMBERS, "details"])
        self.assertEqual(list(manifest.document["details"]), list(manifests.DETAIL_MEMBERS))
        self.assertEqual(manifest.body, json.dumps(manifest.document, ensure_ascii=False, separators=(",", ":")).encode())
        self.assertEqual(json.loads(manifest.body), TODAY["document"])
        self.assertNotIn("details", manifests.parse(dict(TODAY["document"], details=None)).document)

    def test_a_reported_manifest_has_details_and_is_bounded_json_in_utf8(self):
        document = TODAY["document"]
        written = json.dumps(dict(reversed(document.items())), indent=2).encode() + b"\n"
        manifest = manifests.reported(written)
        # The body of a reported manifest is the bytes it was read from, not a rewriting of them.
        self.assertEqual((manifest.id, manifest.body), (TODAY["id"], written))
        self.assertEqual(list(manifest.document), [*manifests.IDENTITY_MEMBERS, "details"])

        def refused(data, fault):
            with self.assertRaisesRegex(manifests.ManifestError, fault):
                manifests.reported(data)
        for declared in ({name: document[name] for name in manifests.IDENTITY_MEMBERS}, dict(document, details=None)):
            refused(json.dumps(declared).encode(), "no details")
        compact = json.dumps(document).encode()
        refused(compact + b" " * (manifests.MAX_BYTES + 1 - len(compact)), "larger than its bound")
        self.assertEqual(manifests.reported(compact + b" " * (manifests.MAX_BYTES - len(compact))).id, TODAY["id"])
        refused(b"{", "no JSON")
        refused(b"[" * 4000, "no JSON")
        refused(json.dumps(document).encode("utf-16"), "no UTF-8")
        refused(compact[:-1] + b',"format":"embedding-manifest-v1"}', "a member twice")

    def test_a_number_with_a_fraction_a_truth_value_for_a_number_and_a_broken_text_are_refused(self):
        document = TODAY["document"]
        for changed in (dict(document, dimensions=768.0), dict(document, dimensions=True), dict(document, dimensions=2**31),
                        dict(document, details=dict(document["details"], maxInputTokens=8192.0)),
                        dict(document, details=dict(document["details"], matryoshka=[768.0, 256])),
                        dict(document, details=dict(document["details"], matryoshka=[768, True])),
                        dict(document, sendDimensions=0), dict(document, queryPrefix="\ud800"),
                        *(dict(document, details=dict(document["details"], **{name: "a\u0085b"})) for name in ("name", "runtime", "dtype", "pooling")),
                        dict(document, details=dict(document["details"], name="\u007f")), dict(document, details=dict(document["details"], pooling="mean\u009f"))):
            with self.subTest(changed):
                with self.assertRaises(manifests.ManifestError):
                    manifests.parse(changed)

    def test_lengths_are_measured_as_the_services_reader_measures_them(self):
        document = TODAY["document"]
        # U+1F600 is two UTF-16 units: 256 of them are a model name of exactly the bound.
        self.assertTrue(manifests.parse(dict(document, model="\U0001F600" * (manifests.MAX_NAME_LENGTH // 2))).id)
        for changed in (dict(document, model="\U0001F600" * (manifests.MAX_NAME_LENGTH // 2) + "m"), dict(document, revision="r" * (manifests.MAX_NAME_LENGTH + 1)),
                        dict(document, documentPrefix="p" * (manifests.MAX_PREFIX_LENGTH + 1)), dict(document, dimensions=manifests.MAX_DIMENSIONS + 1),
                        dict(document, details=dict(document["details"], name="")), dict(document, details=dict(document["details"], maxInputTokens=0)),
                        dict(document, details=dict(document["details"], nativeDimensions=manifests.MAX_NATIVE_DIMENSIONS + 1, matryoshka=[768])),
                        dict(document, details=dict(document["details"], nativeDimensions=4000, matryoshka=list(range(1, manifests.MAX_WIDTHS + 2)), ), dimensions=1)):
            with self.subTest(changed):
                with self.assertRaises(manifests.ManifestError):
                    manifests.parse(changed)
        self.assertTrue(manifests.parse(dict(document, details=dict(document["details"], nativeDimensions=4000, matryoshka=list(range(1, manifests.MAX_WIDTHS + 1))), dimensions=1)).id)
        # The characters beside the refused ones stay: U+007E and U+00A0 in a text of the details.
        self.assertTrue(manifests.parse(dict(document, details=dict(document["details"], name="~\u00a0"))).id)


class MiddlewareTests(unittest.TestCase):
    def setUp(self):
        self.manifest = manifests.parse(TODAY["document"])
        self.inner = Application(*answer_of(200, b'{"data":[]}'))

    def middleware(self, key, inner=None):
        return manifests.ManifestMiddleware(self.inner if inner is None else inner, self.manifest, key)

    def test_get_of_the_manifest_path_is_the_document_and_reaches_no_application(self):
        sent = exchange(self.middleware(None), "GET", manifests.MANIFEST_PATH)
        self.assertEqual([message["type"] for message in sent], ["http.response.start", "http.response.body"])
        self.assertEqual(sent[0]["status"], 200)
        self.assertEqual(dict(sent[0]["headers"]), {b"content-type": b"application/json", b"content-length": str(len(sent[1]["body"])).encode()})
        self.assertEqual(json.loads(sent[1]["body"]), TODAY["document"])
        self.assertEqual(sent[1]["body"], self.manifest.body)
        self.assertEqual(self.inner.scopes, [])
        self.assertEqual(exchange(self.middleware(None), "GET", "/served" + manifests.MANIFEST_PATH, root_path="/served")[0]["status"], 200)

    def test_another_method_on_the_manifest_path_is_405_and_reaches_no_application(self):
        for method in ("POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"):
            with self.subTest(method):
                sent = exchange(self.middleware(None), method, manifests.MANIFEST_PATH)
                self.assertEqual(sent[0]["status"], 405)
                self.assertIn((b"allow", b"GET"), sent[0]["headers"])
                self.assertNotIn(self.manifest.body, [message.get("body") for message in sent])
        self.assertEqual(self.inner.scopes, [])

    def test_a_200_of_post_embeddings_is_stamped_with_the_id_and_its_headers_are_kept(self):
        sent = exchange(self.middleware(None), "POST", manifests.EMBEDDINGS_PATH)
        self.assertEqual(sent[0]["status"], 200)
        self.assertEqual(sent[0]["headers"], [(b"content-type", b"application/json"), (b"x-embedding-space", TODAY["id"].encode())])
        self.assertEqual(sent[1:], list(self.inner.messages[1:]))
        self.assertEqual(len(self.inner.scopes), 1)
        self.assertEqual(self.inner.messages[0]["headers"], [(b"content-type", b"application/json")])

    def test_an_answer_that_already_names_a_space_carries_only_the_manifests_id(self):
        inner = Application(*answer_of(200, b"{}", headers=((b"X-Embedding-Space", b"another"), (b"x-request-id", b"1"))))
        sent = exchange(self.middleware(None, inner), "POST", manifests.EMBEDDINGS_PATH)
        self.assertEqual(sent[0]["headers"], [(b"x-request-id", b"1"), (b"x-embedding-space", TODAY["id"].encode())])

    def test_no_other_answer_is_stamped(self):
        for status in (201, 204, 400, 401, 404, 422, 500, 503):
            with self.subTest(status):
                inner = Application(*answer_of(status, b'{"error":"refused"}'))
                sent = exchange(self.middleware(None, inner), "POST", manifests.EMBEDDINGS_PATH)
                self.assertEqual(sent, list(inner.messages))
        for method, path in (("GET", manifests.EMBEDDINGS_PATH), ("POST", "/v1/models"), ("GET", "/v1/models"), ("POST", manifests.EMBEDDINGS_PATH + "/"),
                             ("POST", "/v1/embeddingsx"), ("POST", "/embeddings"), ("POST", "/pooling"), ("POST", "/v2/embed"), ("GET", "/health")):
            with self.subTest(f"{method} {path}"):
                sent = exchange(self.middleware(None), method, path)
                self.assertEqual(sent, list(self.inner.messages))
                self.assertEqual(stamps(sent), [])

    def test_a_streamed_body_passes_through_unchanged(self):
        chunks = (b'{"data":[', b'{"embedding":[0.5,0.5]}', b"]}", b"")
        inner = Application(*answer_of(200, *chunks))
        sent = exchange(self.middleware(KEY, inner), "POST", manifests.EMBEDDINGS_PATH)
        self.assertEqual(stamps(sent), [TODAY["id"].encode()])
        self.assertEqual(len(sent), 1 + len(chunks))
        for passed, original in zip(sent[1:], inner.messages[1:], strict=True):
            self.assertIs(passed, original)
        self.assertEqual([message["more_body"] for message in sent[1:]], [True, True, True, False])

    def test_scopes_that_are_no_http_request_pass_through(self):
        for kind in ("lifespan", "websocket"):
            passed = []

            async def inner(scope, receive, send):
                passed.append((scope, receive, send))
            scope, receive, send = {"type": kind, "path": manifests.MANIFEST_PATH}, object(), object()
            asyncio.run(manifests.ManifestMiddleware(inner, self.manifest, KEY)(scope, receive, send))
            self.assertEqual(passed, [(scope, receive, send)])

    def test_with_a_key_the_manifest_is_refused_without_it_as_vllm_refuses_an_embedding_request(self):
        middleware = self.middleware(KEY)
        refused = ([], bearer("another-key"), bearer(""), bearer(KEY + " "), [(b"authorization", b"Basic " + KEY.encode())], [(b"authorization", KEY.encode())],
                   [(b"x-api-key", KEY.encode())], [(b"authorization", b"Bearer another-key"), (b"authorization", b"Bearer " + KEY.encode())])
        for headers in refused:
            for method in ("GET", "POST", "OPTIONS"):
                with self.subTest(f"{method} {headers}"):
                    sent = exchange(middleware, method, manifests.MANIFEST_PATH, headers)
                    self.assertEqual(sent[0]["status"], 401)
                    self.assertEqual(sent[1]["body"], b'{"error":"Unauthorized"}')
                    self.assertNotIn(self.manifest.body, [message.get("body") for message in sent])
        for headers in (bearer(KEY), [(b"authorization", b"bearer " + KEY.encode())], [(b"Authorization", b"BEARER " + KEY.encode())]):
            with self.subTest(headers):
                self.assertEqual(exchange(middleware, "GET", manifests.MANIFEST_PATH, headers)[1]["body"], self.manifest.body)
                self.assertEqual(exchange(middleware, "POST", manifests.MANIFEST_PATH, headers)[0]["status"], 405)
        self.assertEqual(self.inner.scopes, [])

    def test_without_a_key_the_manifest_is_open_as_the_embedding_operation_then_is(self):
        for key in (None, ""):
            with self.subTest(key):
                self.assertEqual(exchange(self.middleware(key), "GET", manifests.MANIFEST_PATH)[0]["status"], 200)
                self.assertEqual(exchange(self.middleware(key), "GET", manifests.MANIFEST_PATH, bearer("any"))[0]["status"], 200)

    def test_the_stamp_follows_the_applications_answer_not_the_key(self):
        # vLLM's own check is inside: what it refuses is no 200, what it accepts is stamped.
        self.assertEqual(stamps(exchange(self.middleware(KEY), "POST", manifests.EMBEDDINGS_PATH)), [TODAY["id"].encode()])
        inner = Application(*answer_of(401, b'{"error":"Unauthorized"}'))
        self.assertEqual(stamps(exchange(self.middleware(KEY, inner), "POST", manifests.EMBEDDINGS_PATH)), [])


class StartTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.file = Path(self.temp.name) / "manifest.json"
        self.file.write_text(json.dumps(TODAY["document"], indent=1))

    def checked(self):
        """The variables of a start whose manifest file was checked as it is now."""
        return {manifests.MANIFEST_ENVIRONMENT: str(self.file), manifests.DIGEST_ENVIRONMENT: hashlib.sha256(self.file.read_bytes()).hexdigest()}

    def serving(self, environment):
        with mock.patch.dict(os.environ, environment, clear=True):
            return getattr(manifests, manifests.SERVING)

    def refused(self, environment):
        with self.assertRaises(SystemExit) as stopped:
            self.serving(environment)
        line = stopped.exception.code
        self.assertIsInstance(line, str)
        self.assertEqual(len(line.splitlines()), 1)
        self.assertTrue(line.startswith("Embedding manifest refused: "))
        self.assertFalse([text for text in texts(TODAY["document"]) if text in line])
        return line

    def test_the_middleware_vllm_takes_serves_the_manifest_of_the_file_under_vllms_key(self):
        serving = self.serving({**self.checked(), manifests.KEY_ENVIRONMENT: KEY})
        self.assertTrue(isinstance(serving, type))
        inner = Application(*answer_of(200, b"{}"))
        middleware = serving(inner)
        checked = self.file.read_bytes()
        sent = exchange(middleware, "GET", manifests.MANIFEST_PATH, bearer(KEY))
        # What is answered is the file's bytes, those of the stated digest.
        self.assertEqual((sent[1]["body"], dict(sent[0]["headers"])[b"content-length"]), (checked, str(len(checked)).encode()))
        self.assertEqual(manifests.digest(sent[1]["body"]), self.checked()[manifests.DIGEST_ENVIRONMENT])
        self.assertEqual(exchange(middleware, "GET", manifests.MANIFEST_PATH)[0]["status"], 401)
        self.assertEqual(stamps(exchange(middleware, "POST", manifests.EMBEDDINGS_PATH)), [TODAY["id"].encode()])
        # The file is read at the start only: a later change of it changes nothing of a running server.
        self.file.write_text("{}")
        self.assertEqual(exchange(middleware, "GET", manifests.MANIFEST_PATH, bearer(KEY))[1]["body"], checked)

    def test_without_vllms_key_the_manifest_is_open(self):
        for environment in ({}, {manifests.KEY_ENVIRONMENT: ""}):
            serving = self.serving({**self.checked(), **environment})
            self.assertEqual(exchange(serving(Application()), "GET", manifests.MANIFEST_PATH)[0]["status"], 200)

    def test_only_the_bytes_that_were_checked_are_served(self):
        checked = self.checked()
        self.assertEqual(checked[manifests.DIGEST_ENVIRONMENT], manifests.digest(self.file.read_bytes()))
        self.assertTrue(isinstance(self.serving(checked), type))
        another = dict(TODAY["document"], model="another/model", details=dict(TODAY["document"]["details"], weights="b" * 64))
        for replacement in (json.dumps(another, indent=1), json.dumps(TODAY["document"]), json.dumps(TODAY["document"], indent=1) + "\n"):
            with self.subTest(replacement[:40]):
                # A valid manifest, even the same document written otherwise: not the bytes that were checked.
                self.file.write_text(replacement)
                self.assertTrue(manifests.reported(self.file.read_bytes()).id)
                self.assertIn("not the one that was checked", self.refused(checked))
        self.file.write_text(json.dumps(TODAY["document"], indent=1))
        self.assertTrue(isinstance(self.serving(checked), type))
        right = checked[manifests.DIGEST_ENVIRONMENT]
        for wrong in ("0" * 64, right.upper(), right[:-1], right + "0", "sha256:" + right, ""):
            with self.subTest(wrong):
                self.assertIn("not the one that was checked", self.refused({**checked, manifests.DIGEST_ENVIRONMENT: wrong}))

    def test_a_start_that_states_no_digest_or_names_no_file_is_refused(self):
        checked = self.checked()
        self.assertIn(manifests.DIGEST_ENVIRONMENT, self.refused({manifests.MANIFEST_ENVIRONMENT: checked[manifests.MANIFEST_ENVIRONMENT]}))
        self.assertIn(manifests.MANIFEST_ENVIRONMENT, self.refused({manifests.DIGEST_ENVIRONMENT: checked[manifests.DIGEST_ENVIRONMENT]}))
        self.assertIn(manifests.MANIFEST_ENVIRONMENT, self.refused({}))
        self.assertIn("cannot be read", self.refused({**checked, manifests.MANIFEST_ENVIRONMENT: str(self.file) + ".absent"}))
        self.assertIn("cannot be read", self.refused({**checked, manifests.MANIFEST_ENVIRONMENT: self.temp.name}))

    def test_an_invalid_manifest_stops_the_start_with_one_line_that_holds_none_of_its_text(self):
        # Who starts vLLM by hand states the digest of the file meant: a file that is no manifest is refused all the same.
        for name, document in ((case["name"], case["document"]) for case in cases["refused"]):
            with self.subTest(name):
                self.file.write_text(json.dumps(document))
                self.refused(self.checked())
        self.file.write_text(json.dumps({name: TODAY["document"][name] for name in manifests.IDENTITY_MEMBERS}))
        self.assertIn("no details", self.refused(self.checked()))
        self.file.write_text(json.dumps(TODAY["document"])[:-1])
        self.assertIn("no JSON", self.refused(self.checked()))
        self.file.write_bytes(b"")
        self.assertIn("no JSON", self.refused(self.checked()))
        self.file.write_bytes(json.dumps(TODAY["document"]).encode() + b" " * manifests.MAX_BYTES)
        self.assertIn("larger than its bound", self.refused({**self.checked(), manifests.DIGEST_ENVIRONMENT: manifests.digest(manifests.read(self.file))}))

    def test_the_module_has_no_other_attribute_that_reads_the_environment(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            with self.assertRaises(AttributeError):
                manifests.Reporting


if __name__ == "__main__":
    unittest.main()

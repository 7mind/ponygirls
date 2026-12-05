"""Behavioral effectual/local-filesystem tests; no hub, GPU, or credentials required."""
import hashlib
import importlib.util
import inspect
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock
from types import SimpleNamespace
from http.server import BaseHTTPRequestHandler, HTTPServer

spec = importlib.util.spec_from_file_location("runtime", sys.argv.pop(1))
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)
emitted_config = json.loads(Path(sys.argv.pop(1)).read_text()) if len(sys.argv) > 1 else None
emitted_embedding_config = json.loads(Path(sys.argv.pop(1)).read_text()) if len(sys.argv) > 1 else None
emitted_manifest_id = sys.argv.pop(1) if len(sys.argv) > 1 else None
# Embedding roles of the native backend: of the package `vllm` (no version), then of `chronicle-embedding-runtime-0.34.0`.
emitted_native_embedding_configs = [json.loads(Path(sys.argv.pop(1)).read_text()) for _ in sys.argv[1:]]
middleware_path = Path(emitted_embedding_config["manifest"]["middleware"]) if emitted_embedding_config is not None else Path(runtime.__file__).with_name("embedding_manifest.py")


class WeightsTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.inputs = self.root / "inputs"
        self.inputs.mkdir()
        contents = {"config.json": b"{}", "tokenizer_config.json": b"{}", "tokenizer.json": b"{}", "model.safetensors": b"synthetic weights"}
        self.spec = {"repository": "test/public", "revision": "a" * 40, "files": {name: hashlib.sha256(data).hexdigest() for name, data in contents.items()}}
        for name, data in contents.items():
            (self.inputs / name).write_bytes(data)
        self.downloads = []

    def fetch(self, name):
        self.downloads.append(name)
        return self.inputs / name

    def test_verified_atomic_publication_and_idempotent_restart(self):
        target = runtime.provision(self.root / "weights", self.spec, self.fetch)
        runtime.verify(target, self.spec)
        self.assertEqual(target.name, runtime.identity(self.spec))
        self.assertEqual(len(self.downloads), 4)
        self.assertEqual(target, runtime.provision(self.root / "weights", self.spec, lambda _: self.fail("unexpected download")))

    def test_failed_fetch_never_publishes_and_resumes_verified_files(self):
        def fail(name):
            if name == "tokenizer.json":
                raise ConnectionError("interrupted")
            return self.fetch(name)
        root = self.root / "weights"
        with self.assertRaises(ConnectionError):
            runtime.provision(root, self.spec, fail)
        self.assertFalse((root / runtime.identity(self.spec)).exists())
        self.assertFalse((root / (runtime.identity(self.spec) + ".partial") / ".complete.json").exists())
        target = runtime.provision(root, self.spec, self.fetch)
        self.assertEqual(self.downloads.count("config.json"), 1)
        runtime.verify(target, self.spec)

    def test_corrupt_download_cannot_publish(self):
        (self.inputs / "model.safetensors").write_bytes(b"bad")
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            runtime.provision(self.root / "weights", self.spec, self.fetch)
        self.assertFalse((self.root / "weights" / runtime.identity(self.spec)).exists())

    def test_published_corruption_fails_closed_without_mutation(self):
        target = runtime.provision(self.root / "weights", self.spec, self.fetch)
        (target / "model.safetensors").write_bytes(b"bad")
        with self.assertRaisesRegex(ValueError, "corrupt"):
            runtime.provision(self.root / "weights", self.spec, lambda _: self.fail("must not repair published artifacts"))
        self.assertEqual((target / "model.safetensors").read_bytes(), b"bad")

    def test_changed_source_identity_gets_distinct_artifact(self):
        first = runtime.provision(self.root / "weights", self.spec, self.fetch)
        changed = dict(self.spec, revision="b" * 40)
        second = runtime.provision(self.root / "weights", changed, self.fetch)
        self.assertNotEqual(first, second)
        runtime.verify(first, self.spec)
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            runtime.verify(first, changed)

    def test_incomplete_weight_index_is_rejected(self):
        name = "model.safetensors.index.json"
        data = json.dumps({"weight_map": {"weight": "missing-shard.safetensors"}}).encode()
        (self.inputs / name).write_bytes(data)
        self.spec["files"][name] = hashlib.sha256(data).hexdigest()
        with self.assertRaisesRegex(ValueError, "shards absent"):
            runtime.provision(self.root / "weights", self.spec, self.fetch)

    def test_shard_without_index_and_symlink_staging_fail_before_fetch(self):
        files = dict(self.spec["files"])
        files["model-00001-of-00002.safetensors"] = files.pop("model.safetensors")
        with self.assertRaisesRegex(ValueError, "complete weight index"):
            runtime.provision(self.root / "weights", dict(self.spec, files=files), lambda _: self.fail("must validate first"))
        root = self.root / "weights"
        root.mkdir(exist_ok=True)
        (root / (runtime.identity(self.spec) + ".partial")).symlink_to(self.inputs, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "Unsafe symlink"):
            runtime.provision(root, self.spec, lambda _: self.fail("must reject unsafe staging"))

    def test_unsafe_or_incomplete_manifest_is_rejected_before_fetch(self):
        for name in ("../secret", "/absolute", "a/../secret", ".complete.json"):
            changed = dict(self.spec, files=dict(self.spec["files"], **{name: "a" * 64}))
            with self.assertRaises(ValueError):
                runtime.provision(self.root / "weights", changed, lambda _: self.fail("must validate first"))
        for name in ("config.json", "model.safetensors", "tokenizer.json"):
            files = dict(self.spec["files"])
            del files[name]
            with self.assertRaises(ValueError):
                runtime.provision(self.root / "weights", dict(self.spec, files=files), lambda _: self.fail("must validate first"))

    def test_symlink_and_extra_files_are_rejected(self):
        target = runtime.provision(self.root / "weights", self.spec, self.fetch)
        (target / "unexpected.py").write_text("unsafe")
        with self.assertRaisesRegex(ValueError, "Unexpected"):
            runtime.verify(target, self.spec)
        (target / "unexpected.py").unlink()
        (target / "linked-directory").symlink_to(self.inputs, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "Symlinks"):
            runtime.verify(target, self.spec)

    def test_launch_credentials_are_environment_only_and_empty_key_is_explicit(self):
        target = runtime.provision(self.root / "weights", self.spec, self.fetch)
        credentials = self.root / "credentials"
        credentials.mkdir()
        (credentials / "api-key").write_text("sensitive-runtime-key")
        launcher = self.root / "vllm"
        launcher.write_text(f"#!{sys.executable}\n" + "import json,os,sys\nprint(json.dumps({'args':sys.argv[1:], 'key':os.environ.get('VLLM_API_KEY')}))\n")
        launcher.chmod(0o700)
        configuration = self.root / "runtime.json"
        configuration.write_text(json.dumps({"weights": self.spec, "root": str(target.parent), "executable": str(launcher), "vllmConfig": "/nonsecret/config.yaml", "manifest": None}))
        environment = dict(os.environ, CREDENTIALS_DIRECTORY=str(credentials), VLLM_API_KEY="untrusted-ambient")
        def launch():
            result = subprocess.run([sys.executable, runtime.__file__, "serve", str(configuration)], env=environment, check=True, capture_output=True, text=True)
            return json.loads(result.stdout)
        result = launch()
        self.assertEqual(result["args"], ["serve", str(target), "--config", "/nonsecret/config.yaml"])
        self.assertEqual(result["key"], "sensitive-runtime-key")
        (credentials / "api-key").write_text("")
        self.assertIsNone(launch()["key"])


class ManifestLaunchTests(unittest.TestCase):
    """`serve` with a manifest named. vLLM is a stub that takes its middleware as vLLM does, the attribute of the module
    its option names, and prints what it was started with."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        contents = {"config.json": b"{}", "tokenizer_config.json": b"{}", "tokenizer.json": b"{}", "model.safetensors": b"synthetic weights"}
        self.spec = {"repository": "test/public", "revision": "a" * 40, "files": {name: hashlib.sha256(data).hexdigest() for name, data in contents.items()}}
        (self.root / "inputs").mkdir()
        for name, data in contents.items():
            (self.root / "inputs" / name).write_bytes(data)
        self.target = runtime.provision(self.root / "weights", self.spec, lambda name: self.root / "inputs" / name)
        self.credentials = self.root / "credentials"
        self.credentials.mkdir()
        (self.credentials / "api-key").write_text("sensitive-runtime-key")
        self.launcher = self.root / "vllm"
        # REPLACED_MANIFEST: a file the stub copies over the manifest before it takes the middleware, as a file
        # replaced after the launcher's check and before vLLM's read would be.
        self.launcher.write_text(f"#!{sys.executable}\n" + "import importlib,json,os,shutil,sys\n"
                                 "if 'REPLACED_MANIFEST' in os.environ:\n"
                                 "    shutil.copyfile(os.environ['REPLACED_MANIFEST'], os.environ['CHRONICLE_EMBEDDING_MANIFEST'])\n"
                                 "module, name = sys.argv[sys.argv.index('--middleware') + 1].rsplit('.', 1)\n"
                                 "serving = getattr(importlib.import_module(module), name)(None)\n"
                                 "print(json.dumps({'args': sys.argv[1:], 'key': os.environ.get('VLLM_API_KEY'), 'manifest': os.environ['CHRONICLE_EMBEDDING_MANIFEST'],\n"
                                 "                  'digest': os.environ['CHRONICLE_EMBEDDING_MANIFEST_SHA256'], 'path': os.environ['PYTHONPATH'],\n"
                                 "                  'stamp': serving.stamp[1].decode(), 'guarded': serving.key is not None}))\n")
        self.launcher.chmod(0o700)
        self.manifest = self.root / "manifest.json"
        self.vllm = self.root / "vllm.yaml"
        self.served = {"served-model-name": "served-model"}
        # What the launcher's configuration names beside the manifest's two files, and the stub's further environment.
        self.overrides = {}
        self.environment = {}

    def document(self, **changes):
        details = {"name": "Synthetic model", "weights": runtime.identity(self.spec), "runtime": "stub", "dtype": "bfloat16", "pooling": "mean",
                   "maxInputTokens": 8192, "nativeDimensions": 768, "matryoshka": [768, 512, 256, 128]}
        document = {"format": "embedding-manifest-v1", "model": "served-model", "revision": "revision-of-the-launch-test", "dimensions": 768, "sendDimensions": False,
                    "queryPrefix": "query prefix of the launch test: ", "documentPrefix": "document prefix of the launch test: ", "normalization": "cosine", "details": details}
        return {**document, **changes}

    def launch(self, document, vllm):
        if document is not None:
            self.manifest.write_text(document if isinstance(document, str) else json.dumps(document))
        self.vllm.write_text(vllm if isinstance(vllm, str) else json.dumps(vllm))
        configuration = self.root / "runtime.json"
        configuration.write_text(json.dumps({"weights": self.spec, "root": str(self.target.parent), "executable": str(self.launcher), "vllmConfig": str(self.vllm),
                                             "manifest": {"document": str(self.manifest), "middleware": str(middleware_path), "hfOverrides": self.overrides}}))
        environment = dict(os.environ, CREDENTIALS_DIRECTORY=str(self.credentials), VLLM_API_KEY="untrusted-ambient", CHRONICLE_EMBEDDING_MANIFEST="/untrusted/ambient.json",
                           CHRONICLE_EMBEDDING_MANIFEST_SHA256="0" * 64)
        environment.pop("PYTHONPATH", None)
        return subprocess.run([sys.executable, runtime.__file__, "serve", str(configuration)], env={**environment, **self.environment}, capture_output=True, text=True)

    def started(self, document, vllm):
        result = self.launch(document, vllm)
        self.assertEqual((result.returncode, result.stderr), (0, ""))
        return json.loads(result.stdout)

    def refused(self, fault, document, vllm):
        result = self.launch(document, vllm)
        self.assertEqual((result.returncode, result.stdout), (1, ""), "vLLM must not be started")
        self.assertEqual(len(result.stderr.splitlines()), 1)
        self.assertRegex(result.stderr, "^Chronicle model runtime failed: .*" + fault)
        for text in ("revision-of-the-launch-test", "prefix of the launch test", "sensitive-runtime-key", "smuggled"):
            self.assertNotIn(text, result.stderr)

    def options(self, started, option):
        arguments = started["args"]
        self.assertLessEqual(arguments.count(option), 1)
        return json.loads(arguments[arguments.index(option) + 1]) if option in arguments else None

    def test_a_manifest_of_the_native_dimensions_adds_the_middleware_its_environment_and_the_declaration_of_its_one_width(self):
        started = self.started(self.document(), self.served)
        # The width is declared for this manifest too: vLLM 0.34 gives EmbeddingGemma 2 four widths when none is declared.
        self.assertEqual(started["args"], ["serve", str(self.target), "--config", str(self.vllm), "--middleware", "embedding_manifest.Serving",
                                           "--hf-overrides", '{"embedding_size": 768, "matryoshka_dimensions": [768]}'])
        self.assertEqual(started["manifest"], str(self.manifest))
        self.assertEqual(started["digest"], hashlib.sha256(self.manifest.read_bytes()).hexdigest())
        # The digest is of the file's bytes, whatever way the document is written in them.
        written = json.dumps(dict(reversed(self.document().items())), indent=2) + "\n"
        self.assertEqual(self.started(written, self.served)["digest"], hashlib.sha256(written.encode()).hexdigest())
        self.assertEqual(started["path"], str(middleware_path.parent))
        descriptor = ["embedding-space-v2", "served-model", "revision-of-the-launch-test", 768, False, "query prefix of the launch test: ", "document prefix of the launch test: ", "cosine"]
        self.assertEqual(started["stamp"], hashlib.sha256(json.dumps(descriptor, separators=(",", ":")).encode()).hexdigest())
        self.assertEqual((started["key"], started["guarded"]), ("sensitive-runtime-key", True))
        self.environment = {"PYTHONPATH": "/inherited/modules"}
        self.assertEqual(self.started(self.document(), self.served)["path"], str(middleware_path.parent) + os.pathsep + "/inherited/modules")
        self.environment = {}
        self.assertEqual(self.started(self.document(), {"served_model_name": ["an-alias", "served-model"]})["args"][4:6], ["--middleware", "embedding_manifest.Serving"])
        (self.credentials / "api-key").write_text("")
        started = self.started(self.document(), self.served)
        self.assertEqual((started["key"], started["guarded"]), (None, False))

    def test_the_one_width_of_every_manifest_is_declared_to_vllm_with_the_overrides_the_launchers_configuration_names(self):
        cases = [(768, False, [768], None), (768, True, [768], None), (512, True, [512], 512), (256, True, [256], 256), (256, False, [256], 256), (128, False, [128], 128)]
        for own in ({}, {"vision_config": None, "audio_config": None}):
            self.overrides = own
            for dimensions, sent, declared, cut in cases:
                with self.subTest(f"{dimensions} sent={sent} overrides={sorted(own)}"):
                    document = self.document(dimensions=dimensions, sendDimensions=sent)
                    derived = {"matryoshka_dimensions": declared, "embedding_size": 768}
                    self.assertEqual(runtime.dimension_settings(document), (derived, {} if cut is None else {"dimensions": cut}))
                    started = self.started(document, self.served)
                    self.assertEqual(self.options(started, "--hf-overrides"), {**own, **derived})
                    self.assertEqual(self.options(started, "--pooler-config"), None if cut is None else {"dimensions": cut})
                    self.assertEqual(started["args"][:6], ["serve", str(self.target), "--config", str(self.vllm), "--middleware", "embedding_manifest.Serving"])
        # A model trained for no other width: its native one is declared as the one width all the same.
        native = self.document(dimensions=256, details=dict(self.document()["details"], nativeDimensions=256, matryoshka=[]))
        self.assertEqual(runtime.dimension_settings(native), ({"matryoshka_dimensions": [256], "embedding_size": 256}, {}))

    def test_the_overrides_of_the_recorded_gpu_runs_reach_vllm_as_the_arguments_it_received_then(self):
        # The run of 2026-12-05 under vLLM 0.32 had vision_config and audio_config as null in the vLLM file. For the
        # three manifests that declared a width then, the launcher's arguments were these to the letter. For the first
        # the launcher declared nothing then; it now gives the arguments of the second, which under vLLM 0.32 and 0.34
        # refused every width but 768 (the run of the same day under 0.34: u2-model-server-vllm-0.34.0.md).
        self.overrides = {"vision_config": None, "audio_config": None}
        prefix = ["serve", str(self.target), "--config", str(self.vllm), "--middleware", "embedding_manifest.Serving", "--hf-overrides"]
        recorded = [(768, False, ['{"audio_config": null, "embedding_size": 768, "matryoshka_dimensions": [768], "vision_config": null}']),
                    (768, True, ['{"audio_config": null, "embedding_size": 768, "matryoshka_dimensions": [768], "vision_config": null}']),
                    (256, True, ['{"audio_config": null, "embedding_size": 768, "matryoshka_dimensions": [256], "vision_config": null}', "--pooler-config", '{"dimensions": 256}']),
                    (128, False, ['{"audio_config": null, "embedding_size": 768, "matryoshka_dimensions": [128], "vision_config": null}', "--pooler-config", '{"dimensions": 128}'])]
        for dimensions, sent, arguments in recorded:
            with self.subTest(f"{dimensions} sent={sent}"):
                self.assertEqual(self.started(self.document(dimensions=dimensions, sendDimensions=sent), self.served)["args"], prefix + arguments)

    def test_a_manifest_that_is_not_one_a_server_reports_of_these_weights_and_this_model_is_refused(self):
        declared = self.document()
        del declared["details"]
        self.refused("no details", declared, self.served)
        self.refused("no JSON", json.dumps(self.document())[:-1], self.served)
        self.refused("neither native nor a Matryoshka width", self.document(dimensions=300), self.served)
        self.manifest.unlink()
        self.refused("cannot be read", None, self.served)
        self.refused("other weights", self.document(details=dict(self.document()["details"], weights="b" * 64)), self.served)
        for other in ({"served-model-name": "another-model"}, {"served-model-name": ["another-model"]}, {"host": "127.0.0.1"}):
            self.refused("another model", self.document(), other)
        self.refused("must be JSON", self.document(), "served-model-name: served-model\n")
        self.refused("must be a JSON object", self.document(), [self.served])
        self.refused("names an option twice", self.document(), {**self.served, "max-model-len": 8192, "max_model_len": 4096})

    def test_the_file_replaced_after_the_launchers_check_is_not_served(self):
        replaced = self.root / "replaced.json"
        replaced.write_text(json.dumps(self.document(model="another-model", details=dict(self.document()["details"], weights="b" * 64))))
        self.environment = {"REPLACED_MANIFEST": str(replaced)}
        result = self.launch(self.document(), self.served)
        self.assertEqual((result.returncode, result.stdout), (1, ""))
        self.assertEqual(result.stderr, "Embedding manifest refused: the manifest file is not the one that was checked (its SHA-256 is another)\n")
        self.assertEqual(json.loads(self.manifest.read_text())["model"], "another-model")
        replaced.write_text(json.dumps(self.document()))
        self.assertEqual(self.started(self.document(), self.served)["digest"], hashlib.sha256(self.manifest.read_bytes()).hexdigest())

    def test_a_vllm_configuration_is_no_second_source_of_the_four_options_in_any_spelling(self):
        spellings = {
            "hf-overrides": [{"hf-overrides": {"matryoshka_dimensions": [128]}}, {"hf_overrides": {"is_matryoshka": True}}, {"hf-overrides": {}},
                             {"hf-overrides.matryoshka_dimensions": "[128]"}, {"hf_overrides.matryoshka_dimensions": "[128]"}, {"hf-over.matryoshka_dimensions": "[128]"},
                             {"hf-overrides.matryoshka_dimensions+": "128"}, {"hf-o": {"is_matryoshka": True}}, {"h": {"embedding_size": 128}}],
            "pooler-config": [{"pooler-config": {"dimensions": 128}}, {"pooler_config": {"use_activation": False}}, {"pooler-config.dimensions": 128},
                              {"pooler_config.use_activation": False}, {"pooler_c": {"use_activation": False}}, {"pool": {"dimensions": 128}}, {"p": {"dimensions": 128}}],
            "api-key": [{"api-key": "smuggled-key"}, {"api_key": ["smuggled-key"]}, {"api-key": None}, {"api-key": False}, {"api-ke": "smuggled-key"},
                        {"api_k": "smuggled-key"}, {"api": "smuggled-key"}, {"a": "smuggled-key"}],
            "middleware": [{"middleware": ["smuggled.Middleware"]}, {"middle": ["smuggled.Middleware"]}, {"m": ["smuggled.Middleware"]}],
        }
        self.assertEqual(sorted(spellings), sorted(runtime.OWNED_OPTIONS))
        for option, configurations in spellings.items():
            for configuration in configurations:
                for document in (self.document(), self.document(dimensions=256, sendDimensions=True)):
                    with self.subTest(f"{configuration} dimensions={document['dimensions']}"):
                        (key,) = configuration
                        self.refused(f"the launcher alone sets {option}, .*: key {re.escape(repr(key))}$", document, {**self.served, **configuration})

    def test_an_option_of_the_vllm_configuration_is_a_key_and_nothing_else(self):
        with_a_value = [({"api-key=smuggled-key": True}, "api-key"), ({"api_ke=smuggled-key": True}, "api_ke"), ({"hf-overrides.matryoshka_dimensions=[128]": True}, "hf-overrides.matryoshka_dimensions"),
                        ({"host=smuggled-host": True}, "host"), ({"port=47999": 1}, "port")]
        for configuration, shown in with_a_value:
            with self.subTest(configuration):
                self.refused(f"carries no value after '=': key {re.escape(repr(shown))}$", self.document(), {**self.served, **configuration})
        as_options = [{"allowed-origins": ["[]", "--api-key", "smuggled-key"]}, {"enforce-eager": "--api-key=smuggled-key"}, {"host": "--api-key=smuggled-key"},
                      {"enforce-eager": "--pooler_config.dimensions=128"}, {"trust-remote-code": "-api-key=smuggled-key"}, {"allowed-methods": ["-tp", 2]},
                      {"max-model-len": "-1e3"},
                      # vLLM's parser takes a dash and a `.` for a member of an option and gives it the next argument:
                      # after the file's last value that is the launcher's --middleware, and the server starts without it.
                      {"ignore-patterns": [-0.5]}, {"ignore-patterns": ["-.5"]}, {"seed": -0.5}, {"ignore-patterns": [1, "-1.0"]},
                      # vLLM would take these two for values (a lone dash; a text with a space that begins no option of
                      # vLLM's); the launcher does not know vLLM's options and takes no dash in front but a whole number's.
                      {"ignore-patterns": ["-"]}, {"chat-template": "- smuggled text"}]
        for configuration in as_options:
            with self.subTest(configuration):
                (key,) = configuration
                self.refused(f"no value of the vLLM configuration may read as an option: key {re.escape(repr(key))}$", self.document(), {**self.served, **configuration})
        self.refused("may read as an option: key 'served-model-name'$", self.document(), {"served-model-name": ["served-model", "--hf-overrides.matryoshka_dimensions=[128]"]})
        self.refused("may read as an option: key 'served-model-name'$", self.document(), {"served-model-name": ["served-model", "-0.5"]})
        # The last key's `true` would have vLLM take the launcher's --middleware for the member's value and start without it.
        for configuration in ({"served-model-name": ["served-model"], "default-chat-template-kwargs.enable_thinking": True}, {**self.served, "compilation_config.mode": True}):
            with self.subTest(configuration):
                self.refused(f"has a value of its own, not true: key {re.escape(repr(list(configuration)[-1]))}$", self.document(), configuration)
        # A file that the parsers of vLLM 0.32 and 0.34 take whole and after which the launcher's arguments are still
        # options (run by hand, debug/…-u2-owned-options-probe.py; no check has vLLM). The values with a dash are whole
        # numbers.
        allowed = {"served-model-name": ["served-model", "-7"], "host": "127.0.0.1", "port": 47332, "runner": "pooling", "dtype": "bfloat16", "max-model-len": -1,
                   "gpu_memory_utilization": 0.1, "seed": "-7", "enforce-eager": True, "trust-remote-code": False, "allowed-origins": "[\"https://example.org\"]",
                   "compilation-config.mode": "none", "default-chat-template-kwargs.enable_thinking": False, "default-chat-template-kwargs.names": [True],
                   "api-server-count": 1, "model-impl": "vllm", "chat-template": "name - of a template"}
        self.assertEqual(self.started(self.document(), allowed)["args"][4:], ["--middleware", "embedding_manifest.Serving", "--hf-overrides",
                                                                              '{"embedding_size": 768, "matryoshka_dimensions": [768]}'])

    def test_the_launchers_configuration_names_the_manifest_or_none_and_its_overrides_are_not_what_it_derives(self):
        for name in runtime.DIMENSION_OVERRIDES:
            self.overrides = {"vision_config": None, name: "smuggled"}
            for document in (self.document(), self.document(dimensions=256)):
                self.refused(f"must not set what the launcher derives from it: {name}$", document, self.served)
        # A member's other name: with it vLLM would read the widths from a member the launcher does not set.
        self.overrides = {"vision_config": None, "attribute_map": {"matryoshka_dimensions": "smuggled_widths"}, "smuggled_widths": [768, 256]}
        for document in (self.document(), self.document(dimensions=256, sendDimensions=True)):
            self.refused("must not set attribute_map, which gives a member of the model's configuration another name$", document, self.served)
        for other in (["vision_config"], "vision_config", None):
            self.overrides = other
            self.refused("must be a JSON object", self.document(), self.served)
        configuration = self.root / "runtime.json"
        launched = [sys.executable, runtime.__file__, "serve", str(configuration)]
        environment = dict(os.environ, CREDENTIALS_DIRECTORY=str(self.credentials))
        self.vllm.write_text(json.dumps(self.served))
        self.manifest.write_text(json.dumps(self.document()))
        base = {"weights": self.spec, "root": str(self.target.parent), "executable": str(self.launcher), "vllmConfig": str(self.vllm)}
        for incomplete in (base, {**base, "manifest": {"document": str(self.manifest), "middleware": str(middleware_path)}}):
            configuration.write_text(json.dumps(incomplete))
            result = subprocess.run(launched, env=environment, capture_output=True, text=True)
            self.assertEqual((result.returncode, result.stdout, result.stderr), (1, "", "Chronicle model runtime failed (KeyError)\n"))


class ContainerTests(unittest.TestCase):
    def configuration(self):
        return {"podman": "/bin/podman", "unit": "chronicle-model-annotation", "root": "/var/lib/model", "weights": {"repository": "test/public", "revision": "a" * 40, "files": {}}, "cache": "/var/cache/model", "helper": "/store/helper.py", "vllmConfig": "/store/vllm.yaml", "devices": ["2", "3"], "environment": {"HF_HUB_OFFLINE": "1"}, "image": "docker.io/vllm/vllm-openai@sha256:" + "a" * 64, "manifest": None}

    def test_container_nonroot_cdi_and_readonly_mount_contract(self):
        config = self.configuration()
        command = runtime.container_command(config, "/store/runtime.json", 12345, 12346, [44, 303], "/run/model/credentials")
        self.assertEqual(command[:2], ["/bin/podman", "run"])
        self.assertEqual(command[command.index("--user") + 1], "12345:12346")
        self.assertIn("--cap-drop=ALL", command)
        self.assertIn("--security-opt=no-new-privileges", command)
        self.assertIn("--read-only", command)
        self.assertIn("--network=host", command)
        self.assertIn("nvidia.com/gpu=2", command)
        self.assertIn("nvidia.com/gpu=3", command)
        self.assertIn("/run/model/credentials:/run/model/credentials:ro", command)
        self.assertIn("/var/cache/model:/var/cache/model:rw", command)
        self.assertIn("/store/vllm.yaml:/store/vllm.yaml:ro", command)
        self.assertNotIn("VLLM_API_KEY", " ".join(command))
        self.assertNotIn("--privileged", command)
        self.assertEqual(command[-4:], [config["image"], config["helper"], "serve", "/store/runtime.json"])
        self.assertEqual(command.count("--volume"), 6)
        config["manifest"] = {"document": "/store/manifest.json", "middleware": "/store/manifest-middleware/embedding_manifest.py", "hfOverrides": {"vision_config": None}}
        reporting = runtime.container_command(config, "/store/runtime.json", 12345, 12346, [44, 303], "/run/model/credentials")
        self.assertEqual([argument for argument in reporting if argument not in command],
                         ["/store/manifest.json:/store/manifest.json:ro", "/store/manifest-middleware/embedding_manifest.py:/store/manifest-middleware/embedding_manifest.py:ro"])
        self.assertEqual(reporting.count("--volume"), 8)

    def test_runtime_credential_staging_is_owned_readable_by_model_identity_only(self):
        with tempfile.TemporaryDirectory() as temporary:
            credentials = Path(runtime.stage_credential(temporary, os.getuid(), os.getgid(), "runtime-key"))
            target = credentials / "api-key"
            self.assertEqual(credentials.stat().st_mode & 0o777, 0o700)
            self.assertEqual(target.stat().st_mode & 0o777, 0o400)
            self.assertEqual(target.stat().st_uid, os.getuid())
            self.assertEqual(target.stat().st_gid, os.getgid())
            self.assertEqual(target.read_text(), "runtime-key")
            runtime.stage_credential(temporary, os.getuid(), os.getgid(), "rotated-key")
            self.assertEqual(target.read_text(), "rotated-key")

    def test_container_launcher_never_changes_cache_ownership(self):
        class Launched(Exception):
            pass
        with tempfile.TemporaryDirectory() as temporary:
            config = self.configuration()
            config["cache"] = temporary
            config["runtime"] = temporary
            user = SimpleNamespace(pw_uid=os.getuid(), pw_gid=os.getgid())
            with (
                mock.patch.object(runtime, "verify"),
                mock.patch.object(runtime.pwd, "getpwnam", return_value=user),
                mock.patch.object(runtime, "credential", return_value="key"),
                mock.patch.object(runtime, "stage_credential", return_value="/run/model/credentials"),
                mock.patch.object(runtime.grp, "getgrnam", return_value=SimpleNamespace(gr_gid=os.getgid())),
                mock.patch.object(runtime.os, "chown", side_effect=AssertionError("root launcher must not chown the model cache")),
                mock.patch.object(runtime.os, "execv", side_effect=Launched),
            ):
                with self.assertRaises(Launched):
                    runtime.launch_container(config, "/store/runtime.json")
                user.pw_uid = os.getuid() + 1
                with self.assertRaisesRegex(ValueError, "cache.*owned"):
                    runtime.launch_container(config, "/store/runtime.json")
                user.pw_uid = os.getuid()
                link = Path(temporary) / "cache-link"
                link.symlink_to(temporary, target_is_directory=True)
                config["cache"] = str(link)
                with self.assertRaisesRegex(ValueError, "cache.*owned"):
                    runtime.launch_container(config, "/store/runtime.json")

    @unittest.skipIf(emitted_config is None, "Nix-emitted configuration only available in Nix check")
    def test_nix_configuration_is_actual_vllm_029_positional_yaml_contract(self):
        for emitted in (emitted_config, emitted_embedding_config):
            helper = Path(emitted["helper"])
            self.assertTrue(helper.is_file(), "Container helper must exist in the isolated runtime closure")
            self.assertEqual(runtime.digest(helper), runtime.digest(Path(runtime.__file__)))
        config = emitted_config
        self.assertEqual(config["executable"], "vllm")
        self.assertTrue(config["vllmConfig"].endswith(".yaml"))
        vllm = json.loads(Path(config["vllmConfig"]).read_text())
        self.assertNotIn("model", vllm)
        self.assertEqual(vllm["runner"], "generate")
        self.assertEqual(vllm["host"], "127.0.0.1")
        self.assertEqual(vllm["default-chat-template-kwargs"], {"enable_thinking": False})
        self.assertFalse(vllm["trust-remote-code"])
        embedding = json.loads(Path(emitted_embedding_config["vllmConfig"]).read_text())
        self.assertNotIn("model", embedding)
        self.assertEqual(embedding["runner"], "pooling")
        self.assertNotIn("default-chat-template-kwargs", embedding)
        self.assertEqual(embedding["dtype"], "bfloat16")
        command = runtime.container_command(config, "/store/runtime.json", 12345, 12346, [44, 303], "/run/model/credentials")
        self.assertIn("nvidia.com/gpu=0", command)
        self.assertFalse(any("secret" in arg for arg in command))

    @unittest.skipIf(emitted_config is None, "Nix-emitted configuration only available in Nix check")
    def test_nix_embedding_role_serves_the_manifest_of_its_options_and_the_annotation_role_none(self):
        self.assertIsNone(emitted_config["manifest"])
        named = emitted_embedding_config["manifest"]
        loader = importlib.util.spec_from_file_location("embedding_manifest", named["middleware"])
        module = importlib.util.module_from_spec(loader)
        loader.loader.exec_module(module)
        self.assertEqual(sorted(named), ["document", "hfOverrides", "middleware"])
        self.assertEqual(named["hfOverrides"], {})
        manifest = module.reported(module.read(named["document"]))
        self.assertEqual(manifest.id, emitted_manifest_id)
        document = manifest.document
        vllm = json.loads(Path(emitted_embedding_config["vllmConfig"]).read_text())
        self.assertEqual((document["model"], document["details"]["dtype"], document["details"]["maxInputTokens"]), (vllm["served-model-name"], vllm["dtype"], vllm["max-model-len"]))
        self.assertEqual(document["details"]["weights"], runtime.identity(emitted_embedding_config["weights"]))
        self.assertTrue(document["revision"].startswith(emitted_embedding_config["weights"]["revision"] + ":chronicle-vllm-profile-v1:"))
        self.assertEqual((document["details"]["name"], document["details"]["pooling"], document["details"]["nativeDimensions"], document["details"]["matryoshka"]),
                         ("Example embedding model", "mean", 2048, [2048, 1024]))
        self.assertEqual(document["details"]["runtime"], emitted_embedding_config["image"])
        arguments, environment = runtime.manifest_launch(emitted_embedding_config, emitted_embedding_config["weights"])
        self.assertEqual(arguments, ["--middleware", "embedding_manifest.Serving", "--hf-overrides", '{"embedding_size": 2048, "matryoshka_dimensions": [2048]}'])
        self.assertEqual(environment["CHRONICLE_EMBEDDING_MANIFEST"], named["document"])
        self.assertEqual(environment["CHRONICLE_EMBEDDING_MANIFEST_SHA256"], runtime.digest(Path(named["document"])))
        # `ready` is given this same file: it finds there the server to ask and the manifest to require of it.
        module, checked = runtime.checked_manifest(emitted_embedding_config, emitted_embedding_config["weights"])
        self.assertEqual((checked.id, checked.body), (emitted_manifest_id, Path(named["document"]).read_bytes()))
        self.assertEqual((emitted_embedding_config["url"], emitted_embedding_config["model"]), ("http://127.0.0.1:47332", document["model"]))
        self.assertGreater(emitted_embedding_config["readyTimeout"], 0)
        command = runtime.container_command(emitted_embedding_config, "/store/runtime.json", 12345, 12346, [44, 303], "/run/model/credentials")
        for path in (named["document"], named["middleware"]):
            self.assertIn(f"{path}:{path}:ro", command)

    @unittest.skipIf(emitted_config is None, "Nix-emitted configuration only available in Nix check")
    def test_nix_manifest_states_its_runtime_as_a_text_for_people_and_no_details_text_holds_a_store_path(self):
        stated = []
        for emitted in (emitted_embedding_config, *emitted_native_embedding_configs):
            details = runtime.checked_manifest(emitted, emitted["weights"])[1].document["details"]
            for name, text in details.items():
                self.assertNotIn("/nix/store", str(text), name)
            stated.append((emitted["image"], emitted["executable"].endswith("/bin/vllm"), details["runtime"]))
        image = emitted_embedding_config["image"]
        self.assertRegex(image, "^docker[.]io/vllm/vllm-openai@sha256:[0-9a-f]{64}$")
        self.assertEqual(stated, [(image, False, image), (None, True, "vllm"), (None, True, "chronicle-embedding-runtime 0.34.0")])


class ServedManifestReadinessTests(unittest.TestCase):
    """The operation `ready` against a stub of the server it started: what it asks, and what it takes for not ready."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.spec = {"repository": "test/public", "revision": "a" * 40, "files": {}}
        (self.root / "credentials").mkdir()
        (self.root / "credentials" / "api-key").write_text("local-key")
        self.manifest = self.root / "manifest.json"
        self.write(dimensions=4, sendDimensions=False)
        # What the stub serves: the manifest path's bytes (None: no such path), and the answer to an embedding request.
        self.served = self.manifest.read_bytes()
        self.status = 200
        self.stamps = [self.id]
        self.vectors = [[0.5, 0.5, 0.5, 0.5]]
        # The stub's answer to a request that names other dimensions than the manifest's (`other`) and to one that names
        # none where the manifest sends them (`unsaid`): (status, vectors) or (status, vectors, further headers); "close":
        # the connection is closed without an answer; "hold": nothing is answered until the test releases the stub; None:
        # the answer above, that of a server which takes no notice of the parameter.
        self.other = None
        self.unsaid = None
        self.release = threading.Event()
        self.requests = []
        test = self

        class Handler(BaseHTTPRequestHandler):
            def answer(self, status, body, headers):
                self.send_response(status)
                for name, value in headers:
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                test.requests.append(("GET", self.path, None))
                if self.headers.get("Authorization") != "Bearer local-key":
                    self.answer(401, b'{"error":"Unauthorized"}', [])
                elif self.path == "/health":
                    self.answer(200, b"{}", [])
                elif self.path == "/v1/models":
                    self.answer(200, b'{"data":[{"id":"served-model"}]}', [])
                elif self.path == "/v1/embeddings/manifest" and test.served is not None:
                    self.answer(200, test.served, [("Content-Type", "application/json")])
                else:
                    self.answer(404, b'{"detail":"answer-marker"}', [])

            def do_POST(self):
                asked = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                test.requests.append(("POST", self.path, asked))
                if self.headers.get("Authorization") != "Bearer local-key":
                    self.answer(401, b'{"error":"Unauthorized"}', [])
                else:
                    named = asked.get("dimensions")
                    special = test.unsaid if named is None and test.sent else test.other if named not in (None, test.dimensions) else None
                    if special in ("close", "hold"):
                        if special == "hold":
                            test.release.wait(60)
                        self.close_connection = True
                        return
                    status, vectors, *further = (test.status, test.vectors) if special is None else special
                    data = [{"index": index, "object": "embedding", "embedding": vector} for index, vector in enumerate(vectors)]
                    body = vectors if isinstance(vectors, bytes) else json.dumps({"object": "list", "data": data, "model": "answer-marker"}).encode()
                    self.answer(status, body, [("Content-Type", "application/json"), *(("X-Embedding-Space", stamp) for stamp in test.stamps), *(further[0] if further else [])])

            def log_message(self, *args):
                pass
        server = HTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(server.shutdown)
        self.addCleanup(lambda: self.release.set())
        self.url = f"http://127.0.0.1:{server.server_port}"

    def write(self, native=8, matryoshka=(8, 4), **space):
        self.dimensions, self.sent = space["dimensions"], space["sendDimensions"]
        details = {"name": "Synthetic model", "weights": runtime.identity(self.spec), "runtime": "stub", "dtype": "bfloat16", "pooling": "mean",
                   "maxInputTokens": 8192, "nativeDimensions": native, "matryoshka": list(matryoshka)}
        document = {"format": "embedding-manifest-v1", "model": "served-model", "revision": "revision-of-the-readiness-test", **space,
                    "queryPrefix": "query prefix of the readiness test: ", "documentPrefix": "document prefix of the readiness test: ", "normalization": "cosine", "details": details}
        self.manifest.write_text(json.dumps(document, indent=1))
        descriptor = ["embedding-space-v2", "served-model", "revision-of-the-readiness-test", space["dimensions"], space["sendDimensions"],
                      "query prefix of the readiness test: ", "document prefix of the readiness test: ", "cosine"]
        self.id = hashlib.sha256(json.dumps(descriptor, separators=(",", ":")).encode()).hexdigest()
        return document

    def ready(self, named):
        configuration = self.root / "runtime.json"
        configuration.write_text(json.dumps({"weights": self.spec, "root": str(self.root / "weights"), "url": self.url, "model": "served-model", "readyTimeout": 5, "manifest": named}))
        self.requests.clear()
        return subprocess.run([sys.executable, runtime.__file__, "ready", str(configuration)], env=dict(os.environ, CREDENTIALS_DIRECTORY=str(self.root / "credentials")),
                              capture_output=True, text=True)

    def with_manifest(self):
        return self.ready({"document": str(self.manifest), "middleware": str(middleware_path), "hfOverrides": {}})

    def not_ready(self, fault):
        result = self.with_manifest()
        self.assertEqual((result.returncode, result.stdout), (1, ""))
        self.assertEqual(result.stderr, f"Chronicle model runtime failed: Model readiness failed: {fault}\n")
        for text in ("answer-marker", "revision-of-the-readiness-test", "prefix of the readiness test", "local-key"):
            self.assertNotIn(text, result.stderr)

    def test_ready_asks_the_manifest_and_one_embedding_as_a_service_asks_them_and_then_for_another_width(self):
        probe = {"model": "served-model", "input": ["document prefix of the readiness test: " + runtime.PROBE_TEXT], "encoding_format": "float"}
        result = self.with_manifest()
        self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))
        self.assertEqual(self.requests, [("GET", "/health", None), ("GET", "/v1/models", None), ("GET", "/v1/embeddings/manifest", None), ("POST", "/v1/embeddings", probe),
                                         ("POST", "/v1/embeddings", {**probe, "dimensions": 8})])
        # A manifest whose dimensions are sent: the probe names them, as the services' client does; then the same text is
        # asked for without them, which for a manifest that sends none the probe itself was; then for another width.
        self.write(dimensions=4, sendDimensions=True)
        self.served, self.stamps = self.manifest.read_bytes(), [self.id]
        self.assertEqual(self.with_manifest().returncode, 0)
        self.assertEqual(self.requests[3:], [("POST", "/v1/embeddings", {**probe, "dimensions": 4}), ("POST", "/v1/embeddings", probe), ("POST", "/v1/embeddings", {**probe, "dimensions": 8})])

    def test_the_other_width_ready_asks_for_is_a_matryoshka_width_or_half_the_manifests(self):
        def asked(dimensions, native, matryoshka):
            return runtime.other_width(self.write(native=native, matryoshka=matryoshka, dimensions=dimensions, sendDimensions=False))
        self.assertEqual([asked(8, 8, [8, 4]), asked(4, 8, [8, 4]), asked(2, 8, [8, 4, 2]), asked(8, 8, [4, 2])], [4, 8, 8, 4])
        # A model trained for no other width: half the manifest's, and 1 for a manifest of one dimension.
        self.assertEqual([asked(8, 8, []), asked(8, 8, [8]), asked(5, 5, []), asked(1, 1, [])], [4, 4, 2, 1])
        self.write(native=6, matryoshka=[], dimensions=6, sendDimensions=False)
        self.served, self.stamps, self.vectors = self.manifest.read_bytes(), [self.id], [[0.5, 0.5, 0.5, 0.5, 0.0, 0.0]]
        self.assertEqual(self.with_manifest().returncode, 0)
        self.assertEqual(self.requests[-1][2]["dimensions"], 3)

    def test_a_server_that_answers_a_request_for_another_width_with_a_vector_of_another_width_is_not_ready(self):
        # What vLLM 0.34 does for EmbeddingGemma 2 when no width is declared to it: the asked width, under the stamp.
        self.other = (200, [[0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0]])
        self.not_ready("the server answered a request for 8 dimensions with a vector of 8 components, under a manifest of 4 dimensions")
        self.assertEqual(len(self.requests), 5)
        for vectors, came in (([[1.0, 0.0, 0.0]], 3), ([[]], 0), ([[0.5, 0.5, 0.5, 0.5], [1.0, 0.0]], 2)):
            with self.subTest(vectors):
                self.other = (200, vectors)
                self.not_ready(f"the server answered a request for 8 dimensions with a vector of {came} components, under a manifest of 4 dimensions")
        # The same of a manifest whose dimensions are sent, and of one of the native dimensions.
        self.write(dimensions=4, sendDimensions=True)
        self.served, self.stamps, self.other = self.manifest.read_bytes(), [self.id], (200, [[0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0]])
        self.not_ready("the server answered a request for 8 dimensions with a vector of 8 components, under a manifest of 4 dimensions")
        self.write(dimensions=8, sendDimensions=False)
        self.served, self.stamps, self.vectors, self.other = self.manifest.read_bytes(), [self.id], [[0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0]], (200, [[0.5, 0.5, 0.5, 0.5]])
        self.not_ready("the server answered a request for 4 dimensions with a vector of 4 components, under a manifest of 8 dimensions")

    def test_a_server_that_refuses_another_width_or_answers_it_with_the_manifests_width_is_ready(self):
        # A refusal is any answer that is not 200, whatever its body.
        for status in (400, 401, 404, 422, 500, 503, 201):
            with self.subTest(status):
                self.other = (status, [[0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0]])
                result = self.with_manifest()
                self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))
                self.assertEqual(len(self.requests), 5)
        # 200 with the manifest's width (the parameter was not heeded), and 200 with no vector at all: no vector of another width.
        for vectors in ([[0.5, 0.5, 0.5, 0.5]], [[2.0, 0.0, 0.0, 0.0]], [], b"answer-marker", b'{"data":{"embedding":[0.5]}}', b'{"data":[{"embedding":"AAAA"},7]}', b"[]"):
            with self.subTest(vectors):
                self.other = (200, vectors)
                result = self.with_manifest()
                self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))

    def test_a_server_that_answers_a_request_without_dimensions_with_another_width_than_a_sent_manifests_is_not_ready(self):
        # A manifest that states the native width wrongly: 4 called native and sent, of a model whose vectors have 8. The
        # launcher cuts nothing for it, the probe that names 4 gets 4, and a request that names none gets 8 under the stamp.
        wide = [0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 0.0]
        self.write(native=4, matryoshka=[4], dimensions=4, sendDimensions=True)
        self.served, self.stamps, self.unsaid, self.other = self.manifest.read_bytes(), [self.id], (200, [wide]), (400, b"{}")
        self.not_ready("the server answered a request without dimensions with a vector of 8 components, under a manifest of 4 dimensions")
        self.assertEqual([body for _, _, body in self.requests[3:]], [{**self.requests[3][2], "dimensions": 4}, {name: value for name, value in self.requests[3][2].items() if name != "dimensions"}])
        self.unsaid = (200, [[0.5, 0.5, 0.5, 0.5], [1.0, 0.0, 0.0]])
        self.not_ready("the server answered a request without dimensions with a vector of 3 components, under a manifest of 4 dimensions")
        # Judged as the request for another width is: a refusal, the manifest's width and an answer without a vector pass.
        for unsaid in ((400, [wide]), (404, b"answer-marker"), (503, b""), (200, [[0.5, 0.5, 0.5, 0.5]]), (200, []), (200, b"answer-marker"), None):
            with self.subTest(unsaid):
                self.unsaid = unsaid
                result = self.with_manifest()
                self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))
                self.assertEqual([body.get("dimensions") for _, _, body in self.requests[3:]], [4, None, 2])
        # A manifest that sends no dimensions is not asked a second time without them: `unsaid` is never answered.
        self.write(dimensions=4, sendDimensions=False)
        self.served, self.stamps, self.unsaid, self.other = self.manifest.read_bytes(), [self.id], (200, [wide]), None
        self.assertEqual(self.with_manifest().returncode, 0)
        self.assertEqual([body.get("dimensions") for _, _, body in self.requests[3:]], [None, 8])

    NO_ANSWER = {"other": "the server did not answer a request for 8 dimensions within the probe's bound",
                 "unsaid": "the server did not answer a request without dimensions within the probe's bound"}

    def test_a_connection_closed_without_an_answer_to_a_request_for_another_width_or_without_dimensions_is_not_ready(self):
        self.other = "close"
        self.not_ready(self.NO_ANSWER["other"])
        self.write(dimensions=4, sendDimensions=True)
        self.served, self.stamps, self.other, self.unsaid = self.manifest.read_bytes(), [self.id], None, "close"
        self.not_ready(self.NO_ANSWER["unsaid"])

    def test_the_bound_of_a_wait_is_sixty_seconds(self):
        self.assertEqual(runtime.PROBE_SECONDS, 60)
        self.assertEqual(inspect.signature(runtime.confirm_served).parameters["wait"].default, runtime.PROBE_SECONDS)

    def test_no_answer_in_time_to_a_request_for_another_width_or_without_dimensions_is_not_ready(self):
        # The production bound of a wait is PROBE_SECONDS (the test above); the same code is run here with a bound of one
        # second, after which and not before it gives the server up.
        self.write(dimensions=4, sendDimensions=True)
        self.served, self.stamps = self.manifest.read_bytes(), [self.id]
        configuration = {"manifest": {"document": str(self.manifest), "middleware": str(middleware_path), "hfOverrides": {}}}
        for held, fault in self.NO_ANSWER.items():
            with self.subTest(held):
                self.other, self.unsaid = None, None
                setattr(self, held, "hold")
                self.release = threading.Event()
                started = time.monotonic()
                with self.assertRaises(runtime.ModelError) as raised:
                    runtime.confirm_served(self.url, "local-key", *runtime.checked_manifest(configuration, self.spec), wait=1)
                waited = time.monotonic() - started
                self.release.set()
                self.assertEqual(str(raised.exception), "Model readiness failed: " + fault)
                self.assertGreaterEqual(waited, 1)

    def test_a_redirect_of_a_request_for_another_width_or_without_dimensions_is_refused_as_every_redirect_is(self):
        # A redirect is no refusal: `ready` follows none, for these requests as for every other, with or without a target.
        self.write(dimensions=4, sendDimensions=True)
        self.served, self.stamps = self.manifest.read_bytes(), [self.id]
        for held in ("unsaid", "other"):
            for headers in ([("Location", self.url + "/v1/embeddings")], []):
                with self.subTest(f"{held} {headers}"):
                    self.other, self.unsaid = None, None
                    setattr(self, held, (307, b"", headers))
                    result = self.with_manifest()
                    self.assertEqual((result.returncode, result.stdout, result.stderr), (1, "", "Chronicle model runtime failed: Loopback model readiness endpoint unexpectedly redirected\n"))

    def test_without_a_manifest_ready_asks_neither(self):
        self.served, self.stamps, self.vectors = None, [], []
        result = self.ready(None)
        self.assertEqual((result.returncode, result.stdout, result.stderr), (0, "", ""))
        self.assertEqual(self.requests, [("GET", "/health", None), ("GET", "/v1/models", None)])

    def test_a_server_without_the_middleware_or_with_another_manifest_is_not_ready(self):
        self.served = None
        self.not_ready("the server does not serve the embedding manifest (its manifest path does not answer 200)")
        self.assertEqual([path for _, path, _ in self.requests], ["/health", "/v1/models", "/v1/embeddings/manifest"])
        for other in (json.dumps(json.loads(self.manifest.read_text())).encode(), self.manifest.read_bytes() + b"\n", b"{}", b""):
            with self.subTest(other[:20]):
                self.served = other
                self.not_ready("the server serves another embedding manifest than the one that was checked")

    def test_a_probe_answer_without_the_manifests_id_as_its_one_stamp_is_not_ready(self):
        for stamps in ([], ["0" * 64], [self.id.upper()], [self.id, self.id], [self.id, "0" * 64]):
            with self.subTest(stamps):
                self.stamps = stamps
                self.not_ready("the probe embedding's answer does not carry the manifest's id as its one stamp")
        self.stamps, self.status = [self.id], 400
        self.not_ready("the probe embedding is not answered 200")
        self.status = 201
        self.not_ready("the probe embedding is not answered 200")

    def test_a_probe_vector_of_another_width_or_norm_or_with_a_number_that_is_not_finite_is_not_ready(self):
        half = [0.5, 0.5, 0.5, 0.5]
        for vectors in ([half + [0.0]], [half[:3]], [[0.25] * 8], [half, half], [], [half[0]], b"answer-marker", b'{"data":{"embedding":[0.5,0.5,0.5,0.5]}}', b'[[0.5,0.5,0.5,0.5]]'):
            with self.subTest(vectors):
                self.vectors = vectors
                self.not_ready("the probe embedding's answer is not one vector of the manifest's dimensions")
        for vectors in ([[0.5, 0.5, 0.5, float("nan")]], [[0.5, 0.5, 0.5, float("inf")]], [[0.5, 0.5, 0.5, "0.5"]], [[0.5, 0.5, 0.5, None]], [[0.5, 0.5, 0.5, True]]):
            with self.subTest(vectors):
                self.vectors = vectors
                self.not_ready("the probe's vector holds a component that is no finite number")
        self.assertEqual(runtime.NORM_TOLERANCE, 1e-3)
        for vectors in ([[1.0, 1.0, 1.0, 1.0]], [[0.0, 0.0, 0.0, 0.0]], [[1e200, 0.0, 0.0, 0.0]], [[10 ** 400, 0, 0, 0]], [[value * (1 + 2 * runtime.NORM_TOLERANCE) for value in half]],
                        [[value * (1 - 2 * runtime.NORM_TOLERANCE) for value in half]]):
            with self.subTest(vectors):
                self.vectors = vectors
                self.not_ready("the probe's vector is not of norm 1")
        for vectors in ([[value * (1 + runtime.NORM_TOLERANCE / 2) for value in half]], [[1, 0, 0, 0]], [[0.0, -1.0, 0.0, 0.0]]):
            with self.subTest(vectors):
                self.vectors = vectors
                self.assertEqual(self.with_manifest().returncode, 0)

    def test_a_manifest_file_that_is_no_longer_valid_fails_before_the_server_is_asked(self):
        self.manifest.write_text(self.manifest.read_text()[:-1])
        result = self.with_manifest()
        self.assertEqual((result.returncode, result.stdout, result.stderr), (1, "", "Chronicle model runtime failed: Embedding manifest refused: the manifest is no JSON\n"))
        self.assertEqual(self.requests, [])


class ReadinessTests(unittest.TestCase):
    def test_authenticated_health_and_exact_served_identity(self):
        class Handler(BaseHTTPRequestHandler):
            redirect = False
            paths = []
            def do_GET(self):
                self.paths.append(self.path)
                if self.redirect and self.path == "/health":
                    self.send_response(302)
                    self.send_header("Location", "/redirected")
                    self.end_headers()
                    return
                if self.headers.get("Authorization") != "Bearer local-key":
                    self.send_error(401)
                    return
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b'{"data":[{"id":"expected-model"}]}' if self.path == "/v1/models" else b"{}")
            def log_message(self, *args):
                pass
        server = HTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(server.shutdown)
        url = f"http://127.0.0.1:{server.server_port}"
        runtime.ready(url, "expected-model", "local-key", 2)
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            runtime.ready(url, "wrong-model", "local-key", 2)
        with self.assertRaisesRegex(RuntimeError, "Timed out"):
            runtime.ready(url, "expected-model", "wrong-key", 0)
        Handler.redirect = True
        with self.assertRaisesRegex(ValueError, "unexpectedly redirected"):
            runtime.ready(url, "expected-model", "local-key", 2)
        self.assertNotIn("/redirected", Handler.paths)


unittest.main()

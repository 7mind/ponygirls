"""Behavioral effectual/local-filesystem tests; no hub, GPU, or credentials required."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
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
        self.launcher.write_text(f"#!{sys.executable}\n" + "import importlib,json,os,sys\n"
                                 "module, name = sys.argv[sys.argv.index('--middleware') + 1].rsplit('.', 1)\n"
                                 "serving = getattr(importlib.import_module(module), name)(None)\n"
                                 "print(json.dumps({'args': sys.argv[1:], 'key': os.environ.get('VLLM_API_KEY'), 'manifest': os.environ['CHRONICLE_EMBEDDING_MANIFEST'],\n"
                                 "                  'path': os.environ['PYTHONPATH'], 'stamp': serving.stamp[1].decode(), 'guarded': serving.key is not None}))\n")
        self.launcher.chmod(0o700)
        self.manifest = self.root / "manifest.json"
        self.vllm = self.root / "vllm.yaml"

    def document(self, **changes):
        details = {"name": "Synthetic model", "weights": runtime.identity(self.spec), "runtime": "stub", "dtype": "bfloat16", "pooling": "mean",
                   "maxInputTokens": 8192, "nativeDimensions": 768, "matryoshka": [768, 512, 256, 128]}
        document = {"format": "embedding-manifest-v1", "model": "served-model", "revision": "revision-of-the-launch-test", "dimensions": 768, "sendDimensions": False,
                    "queryPrefix": "query prefix of the launch test: ", "documentPrefix": "document prefix of the launch test: ", "normalization": "cosine", "details": details}
        return {**document, **changes}

    def launch(self, document, vllm, python_path=None):
        if document is not None:
            self.manifest.write_text(document if isinstance(document, str) else json.dumps(document))
        self.vllm.write_text(vllm if isinstance(vllm, str) else json.dumps(vllm))
        configuration = self.root / "runtime.json"
        configuration.write_text(json.dumps({"weights": self.spec, "root": str(self.target.parent), "executable": str(self.launcher), "vllmConfig": str(self.vllm),
                                             "manifest": {"document": str(self.manifest), "middleware": str(middleware_path)}}))
        environment = dict(os.environ, CREDENTIALS_DIRECTORY=str(self.credentials), VLLM_API_KEY="untrusted-ambient", CHRONICLE_EMBEDDING_MANIFEST="/untrusted/ambient.json")
        environment.pop("PYTHONPATH", None)
        if python_path is not None:
            environment["PYTHONPATH"] = python_path
        return subprocess.run([sys.executable, runtime.__file__, "serve", str(configuration)], env=environment, capture_output=True, text=True)

    def started(self, document, vllm, python_path=None):
        result = self.launch(document, vllm, python_path)
        self.assertEqual((result.returncode, result.stderr), (0, ""))
        return json.loads(result.stdout)

    def refused(self, fault, document, vllm):
        result = self.launch(document, vllm)
        self.assertEqual((result.returncode, result.stdout), (1, ""), "vLLM must not be started")
        self.assertEqual(len(result.stderr.splitlines()), 1)
        self.assertRegex(result.stderr, "^Chronicle model runtime failed: .*" + fault)
        for text in ("revision-of-the-launch-test", "prefix of the launch test", "sensitive-runtime-key"):
            self.assertNotIn(text, result.stderr)

    def options(self, started, option):
        arguments = started["args"]
        self.assertLessEqual(arguments.count(option), 1)
        return json.loads(arguments[arguments.index(option) + 1]) if option in arguments else None

    def test_a_manifest_of_the_native_dimensions_adds_the_middleware_its_environment_and_nothing_else(self):
        served = {"served-model-name": "served-model", "hf-overrides": {"vision_config": None}}
        started = self.started(self.document(), served)
        self.assertEqual(started["args"], ["serve", str(self.target), "--config", str(self.vllm), "--middleware", "embedding_manifest.Serving"])
        self.assertEqual(started["manifest"], str(self.manifest))
        self.assertEqual(started["path"], str(middleware_path.parent))
        descriptor = ["embedding-space-v2", "served-model", "revision-of-the-launch-test", 768, False, "query prefix of the launch test: ", "document prefix of the launch test: ", "cosine"]
        self.assertEqual(started["stamp"], hashlib.sha256(json.dumps(descriptor, separators=(",", ":")).encode()).hexdigest())
        self.assertEqual((started["key"], started["guarded"]), ("sensitive-runtime-key", True))
        self.assertEqual(self.started(self.document(), served, "/inherited/modules")["path"], str(middleware_path.parent) + os.pathsep + "/inherited/modules")
        self.assertEqual(self.started(self.document(), {"served_model_name": ["an-alias", "served-model"]})["args"][-2:], ["--middleware", "embedding_manifest.Serving"])
        (self.credentials / "api-key").write_text("")
        started = self.started(self.document(), served)
        self.assertEqual((started["key"], started["guarded"]), (None, False))

    def test_sent_and_fewer_dimensions_are_declared_to_vllm_beside_the_configurations_own_settings(self):
        own = {"served-model-name": "served-model", "hf_overrides": {"vision_config": None, "audio_config": None}, "pooler-config": {"pooling_type": "MEAN"}}
        cases = [(768, False, None, None), (768, True, [768], None), (512, True, [512], 512), (256, True, [256], 256), (256, False, [256], 256), (128, False, [128], 128)]
        for dimensions, sent, declared, cut in cases:
            with self.subTest(f"{dimensions} sent={sent}"):
                document = self.document(dimensions=dimensions, sendDimensions=sent)
                self.assertEqual(runtime.dimension_settings(document), ({} if declared is None else {"matryoshka_dimensions": declared, "embedding_size": 768}, {} if cut is None else {"dimensions": cut}))
                started = self.started(document, own)
                self.assertEqual(self.options(started, "--hf-overrides"), None if declared is None else {"vision_config": None, "audio_config": None, "matryoshka_dimensions": declared, "embedding_size": 768})
                self.assertEqual(self.options(started, "--pooler-config"), None if cut is None else {"pooling_type": "MEAN", "dimensions": cut})
                self.assertEqual(started["args"][:6], ["serve", str(self.target), "--config", str(self.vllm), "--middleware", "embedding_manifest.Serving"])
        started = self.started(self.document(dimensions=256), {"served-model-name": "served-model"})
        self.assertEqual((self.options(started, "--hf-overrides"), self.options(started, "--pooler-config")), ({"matryoshka_dimensions": [256], "embedding_size": 768}, {"dimensions": 256}))
        native = self.document(dimensions=256, details=dict(self.document()["details"], nativeDimensions=256, matryoshka=[]))
        self.assertEqual(runtime.dimension_settings(native), ({}, {}))

    def test_a_manifest_that_is_not_one_a_server_reports_of_these_weights_and_this_model_is_refused(self):
        served = {"served-model-name": "served-model"}
        declared = self.document()
        del declared["details"]
        self.refused("no details", declared, served)
        self.refused("no JSON", json.dumps(self.document())[:-1], served)
        self.refused("neither native nor a Matryoshka width", self.document(dimensions=300), served)
        self.manifest.unlink()
        self.refused("cannot be read", None, served)
        self.refused("other weights", self.document(details=dict(self.document()["details"], weights="b" * 64)), served)
        for other in ({"served-model-name": "another-model"}, {"served-model-name": ["another-model"]}, {"host": "127.0.0.1"}):
            self.refused("another model", self.document(), other)

    def test_a_vllm_configuration_that_could_make_the_server_disagree_with_the_manifest_is_refused(self):
        served = {"served-model-name": "served-model"}
        self.refused("must be JSON", self.document(), "served-model-name: served-model\n")
        self.refused("must be a JSON object", self.document(), [served])
        for key in ({"api-key": "second-key"}, {"api_key": ["second-key"]}, {"api-key": None}):
            self.refused("the credential alone", self.document(), {**served, **key})
        for dimensions in ({"hf-overrides": {"matryoshka_dimensions": [256]}}, {"hf_overrides": {"is_matryoshka": True}}, {"hf-overrides": {"embedding_size": 768}},
                           {"pooler-config": {"dimensions": 256}}, {"pooler_config": {"dimensions": 768}}):
            for document in (self.document(), self.document(dimensions=256, sendDimensions=True)):
                self.refused("must not set Matryoshka dimensions, an embedding size or pooler dimensions", document, {**served, **dimensions})
        self.refused("names an option twice", self.document(), {**served, "hf-overrides": {}, "hf_overrides": {}})
        self.refused("must be JSON objects", self.document(), {**served, "hf-overrides": "vision_config"})
        self.refused("must be JSON objects", self.document(), {**served, "pooler-config": None})

    def test_the_configuration_must_say_whether_a_manifest_is_served(self):
        self.vllm.write_text(json.dumps({"served-model-name": "served-model"}))
        configuration = self.root / "runtime.json"
        configuration.write_text(json.dumps({"weights": self.spec, "root": str(self.target.parent), "executable": str(self.launcher), "vllmConfig": str(self.vllm)}))
        result = subprocess.run([sys.executable, runtime.__file__, "serve", str(configuration)], env=dict(os.environ, CREDENTIALS_DIRECTORY=str(self.credentials)), capture_output=True, text=True)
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
        config["manifest"] = {"document": "/store/manifest.json", "middleware": "/store/manifest-middleware/embedding_manifest.py"}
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
        manifest = module.load(named["document"])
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
        self.assertEqual(arguments, ["--middleware", "embedding_manifest.Serving"])
        self.assertEqual(environment["CHRONICLE_EMBEDDING_MANIFEST"], named["document"])
        command = runtime.container_command(emitted_embedding_config, "/store/runtime.json", 12345, 12346, [44, 303], "/run/model/credentials")
        for path in named.values():
            self.assertIn(f"{path}:{path}:ro", command)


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

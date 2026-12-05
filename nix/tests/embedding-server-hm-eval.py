"""What the user units of nix/hm/embedding-server.nix hand the launcher, read as the launcher reads it.

Run by the interpreter the units start. Arguments: the launcher (model-runtime.py), the configuration the units give
it, the sample's values with what the check expects of them, the shared manifest cases, and the configuration of the
same sample with a package that declares its main program. No server is started and nothing is fetched."""
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import unittest

launcher_path, configuration_path, sample_path, cases_path, declaring_path = sys.argv[1:6]
del sys.argv[1:6]
spec = importlib.util.spec_from_file_location("runtime", launcher_path)
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)
config = json.loads(Path(configuration_path).read_text())
sample = json.loads(Path(sample_path).read_text())
cases = json.loads(Path(cases_path).read_text())
declaring = json.loads(Path(declaring_path).read_text())
SPACE_MEMBERS = ("model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization")


def space_id(document):
    """The id of a document's embedding space, formed as the comment of the shared cases states it."""
    descriptor = ["embedding-space-v2", *(document[name] for name in SPACE_MEMBERS)]
    return hashlib.sha256(json.dumps(descriptor, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).hexdigest()


def written(value):
    """A JSON value as compact text with the members of every object sorted by name: the form in which Nix writes a
    file, and one in which a whole number, a number with a fraction and a truth value differ."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


class LauncherConfigurationTests(unittest.TestCase):
    def setUp(self):
        self.weights = {name: sample[name] for name in ("repository", "revision", "files")}
        self.url = f"http://127.0.0.1:{sample['port']}"
        self.space = {"model": sample["servedModelName"], "revision": sample["generatedRevision"], **sample["identity"], "normalization": "cosine"}
        # The manifest of the sample, from the sample's values alone.
        self.document = {"format": "embedding-manifest-v1", **self.space, "details": {
            **sample["manifest"], "weights": runtime.identity(self.weights),
            "dtype": sample["dtype"], "maxInputTokens": sample["maxModelLength"]}}

    def test_the_units_interpreter_has_the_library_the_download_imports(self):
        self.assertIsNotNone(importlib.util.find_spec("huggingface_hub"))

    def test_the_weights_are_the_configured_list_and_go_to_the_users_state_directory(self):
        self.assertEqual(written(config["weights"]), written(self.weights))
        runtime.validate_spec(config["weights"])
        self.assertEqual(config["root"], sample["stateDirectory"])
        self.assertIs(config["hfToken"], True)

    def test_vllm_is_given_the_configured_values_and_the_loopback_address(self):
        self.assertEqual(written(json.loads(Path(config["vllmConfig"]).read_text())), written({
            "served-model-name": sample["servedModelName"], "host": "127.0.0.1", "port": sample["port"],
            "dtype": sample["dtype"], "enforce-eager": sample["enforceEager"], "runner": "pooling",
            "tensor-parallel-size": 1, "gpu-memory-utilization": sample["gpuMemoryUtilization"],
            "max-model-len": sample["maxModelLength"], "trust-remote-code": False}))
        self.assertIs(type(sample["port"]), int)

    def test_a_package_is_started_by_its_declared_main_program_and_else_as_vllm(self):
        self.assertEqual(config["executable"], sample["executable"])
        self.assertEqual(declaring["executable"], sample["declaredExecutable"])

    def test_readiness_asks_the_configured_port_on_loopback_for_the_served_name(self):
        self.assertEqual(written([config["url"], config["model"], config["readyTimeout"]]),
                         written([self.url, sample["servedModelName"], sample["readinessTimeoutSeconds"]]))

    def test_the_manifest_is_the_one_of_the_configured_values_byte_for_byte(self):
        module, manifest = runtime.checked_manifest(config, config["weights"])
        expected = written(self.document).encode("utf-8")
        self.assertEqual(Path(config["manifest"]["document"]).read_bytes(), expected)
        self.assertEqual(manifest.body, expected)

    def test_the_manifests_id_is_the_one_the_shared_cases_give_for_the_configured_values(self):
        self.assertTrue(cases["valid"])
        for case in cases["valid"]:
            self.assertEqual(space_id(case["document"]), case["id"], case["name"])
        module, manifest = runtime.checked_manifest(config, config["weights"])
        self.assertEqual(manifest.id, space_id(self.space))

    def test_the_launcher_starts_vllm_with_the_manifest_middleware_and_the_manifests_one_width(self):
        module, manifest = runtime.checked_manifest(config, config["weights"])
        arguments, environment = runtime.manifest_launch(config, config["weights"])
        native, dimensions = sample["manifest"]["nativeDimensions"], sample["identity"]["dimensions"]
        self.assertLess(dimensions, native)
        self.assertEqual(arguments[:3], ["--middleware", "embedding_manifest.Serving", "--hf-overrides"])
        self.assertEqual(json.loads(arguments[3]), {"matryoshka_dimensions": [dimensions], "embedding_size": native})
        self.assertEqual((arguments[4], json.loads(arguments[5]), arguments[6:]), ("--pooler-config", {"dimensions": dimensions}, []))
        self.assertEqual(environment[module.MANIFEST_ENVIRONMENT], config["manifest"]["document"])
        self.assertEqual(environment[module.DIGEST_ENVIRONMENT], module.digest(Path(config["manifest"]["document"]).read_bytes()))
        self.assertEqual(environment["PYTHONPATH"].split(":")[0], str(Path(config["manifest"]["middleware"]).parent))

    def test_another_package_of_the_runtime_leaves_the_generated_revision_and_the_manifest(self):
        ours, theirs = (json.loads(Path(c["manifest"]["document"]).read_text()) for c in (config, declaring))
        self.assertNotEqual(declaring["executable"], config["executable"])
        self.assertEqual(theirs["revision"], ours["revision"])
        self.assertEqual(written(theirs), written(ours))

    def test_a_client_is_given_the_addresses_the_middleware_answers_on(self):
        module, _ = runtime.checked_manifest(config, config["weights"])
        self.assertEqual(sample["client"]["operationUrl"], self.url + module.EMBEDDINGS_PATH)
        self.assertEqual(sample["client"]["manifestUrl"], self.url + module.MANIFEST_PATH)


if __name__ == "__main__":
    result = unittest.main(exit=False).result
    sys.exit(0 if result.wasSuccessful() and result.testsRun > 0 and not result.skipped and not result.expectedFailures else 1)

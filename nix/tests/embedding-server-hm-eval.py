"""What the user units of nix/hm/embedding-server.nix hand the launcher, read as the launcher reads it.

Arguments: the launcher (model-runtime.py) the units start, the configuration they give it, the sample's values as
the check configured them, and the shared manifest cases. No server is started and nothing is fetched."""
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import unittest

launcher_path, configuration_path, sample_path, cases_path = sys.argv[1:5]
del sys.argv[1:5]
spec = importlib.util.spec_from_file_location("runtime", launcher_path)
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)
config = json.loads(Path(configuration_path).read_text())
sample = json.loads(Path(sample_path).read_text())
cases = json.loads(Path(cases_path).read_text())
SPACE_MEMBERS = ("model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization")
PROFILE = "chronicle-vllm-profile-v1"


def space_id(document):
    """The id of a document's embedding space, formed as the comment of the shared cases states it."""
    descriptor = ["embedding-space-v2", *(document[name] for name in SPACE_MEMBERS)]
    return hashlib.sha256(json.dumps(descriptor, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).hexdigest()


class LauncherConfigurationTests(unittest.TestCase):
    def setUp(self):
        self.weights = {name: sample[name] for name in ("repository", "revision", "files")}
        self.module, self.manifest = runtime.checked_manifest(config, config["weights"])
        self.url = f"http://127.0.0.1:{sample['port']}"

    def test_the_weights_are_the_configured_list_and_go_to_the_users_state_directory(self):
        self.assertEqual(config["weights"], self.weights)
        runtime.validate_spec(config["weights"])
        self.assertEqual(config["root"], sample["stateDirectory"])
        self.assertIs(config["hfToken"], True)

    def test_vllm_is_given_the_configured_values_and_the_loopback_address(self):
        self.assertEqual(json.loads(Path(config["vllmConfig"]).read_text()), {
            "served-model-name": sample["servedModelName"], "host": "127.0.0.1", "port": sample["port"],
            "dtype": sample["dtype"], "enforce-eager": sample["enforceEager"], "runner": "pooling",
            "tensor-parallel-size": 1, "gpu-memory-utilization": sample["gpuMemoryUtilization"],
            "max-model-len": sample["maxModelLength"], "trust-remote-code": False})
        self.assertEqual(config["executable"], sample["executable"])

    def test_readiness_asks_the_configured_port_on_loopback_for_the_served_name(self):
        self.assertEqual((config["url"], config["model"], config["readyTimeout"]),
                         (self.url, sample["servedModelName"], sample["readinessTimeoutSeconds"]))

    def test_the_manifest_holds_the_configured_identity_and_details(self):
        document = dict(self.manifest.document)
        revision = document.pop("revision")
        self.assertTrue(revision.startswith(f"{sample['revision']}:{PROFILE}:"))
        self.assertRegex(revision.removeprefix(f"{sample['revision']}:{PROFILE}:"), "^[0-9a-f]{64}$")
        self.assertEqual(document, {
            "format": "embedding-manifest-v1", "model": sample["servedModelName"], **sample["identity"], "normalization": "cosine",
            "details": {**sample["manifest"], "weights": runtime.identity(self.weights), "runtime": sample["runtime"],
                        "dtype": sample["dtype"], "maxInputTokens": sample["maxModelLength"]}})

    def test_the_manifests_id_is_the_one_the_shared_cases_give_for_the_configured_values(self):
        self.assertTrue(cases["valid"])
        for case in cases["valid"]:
            self.assertEqual(space_id(case["document"]), case["id"], case["name"])
        configured = {"model": sample["servedModelName"], "revision": self.manifest.document["revision"], **sample["identity"], "normalization": "cosine"}
        self.assertEqual(self.manifest.id, space_id(configured))

    def test_the_launcher_starts_vllm_with_the_manifest_middleware_and_the_manifests_one_width(self):
        arguments, environment = runtime.manifest_launch(config, config["weights"])
        native, dimensions = sample["manifest"]["nativeDimensions"], sample["identity"]["dimensions"]
        self.assertLess(dimensions, native)
        self.assertEqual(arguments[:3], ["--middleware", "embedding_manifest.Serving", "--hf-overrides"])
        self.assertEqual(json.loads(arguments[3]), {"matryoshka_dimensions": [dimensions], "embedding_size": native})
        self.assertEqual((arguments[4], json.loads(arguments[5]), arguments[6:]), ("--pooler-config", {"dimensions": dimensions}, []))
        self.assertEqual(environment[self.module.MANIFEST_ENVIRONMENT], config["manifest"]["document"])
        self.assertEqual(environment[self.module.DIGEST_ENVIRONMENT], self.module.digest(Path(config["manifest"]["document"]).read_bytes()))
        self.assertEqual(environment["PYTHONPATH"].split(":")[0], str(Path(config["manifest"]["middleware"]).parent))

    def test_a_client_is_given_the_addresses_the_middleware_answers_on(self):
        self.assertEqual(sample["client"]["operationUrl"], self.url + self.module.EMBEDDINGS_PATH)
        self.assertEqual(sample["client"]["manifestUrl"], self.url + self.module.MANIFEST_PATH)


if __name__ == "__main__":
    unittest.main()

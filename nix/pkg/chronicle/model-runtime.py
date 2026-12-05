"""Runtime-only Chronicle weights, credential loading and vLLM readiness."""
import argparse
import fcntl
import hashlib
import http.client
import importlib.util
import json
import math
import os
import grp
import pwd
import re
from pathlib import Path, PurePosixPath
import shutil
import stat
import sys
import time
import urllib.error
import urllib.request


class ModelError(ValueError):
    pass


class ReadinessError(RuntimeError):
    pass


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def identity(spec):
    return hashlib.sha256(json.dumps(spec, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def validate_spec(spec):
    if set(spec) != {"repository", "revision", "files"}:
        raise ModelError("Invalid weights specification")
    if len(spec["revision"]) != 40 or any(c not in "0123456789abcdef" for c in spec["revision"]):
        raise ModelError("Model revision must be a full lowercase commit SHA")
    names = spec["files"]
    if "config.json" not in names or "tokenizer_config.json" not in names:
        raise ModelError("Manifest requires model and tokenizer configuration")
    if not any(name in names for name in ("tokenizer.json", "tokenizer.model", "spiece.model", "vocab.json")):
        raise ModelError("Manifest requires tokenizer data")
    if not any(name.endswith((".safetensors", ".bin")) for name in names):
        raise ModelError("Manifest requires model weights")
    for name, checksum in spec["files"].items():
        shard = re.fullmatch(r"(.*)-[0-9]{5}-of-[0-9]{5}(\.safetensors|\.bin)", name)
        if shard is not None and shard[1] + shard[2] + ".index.json" not in names:
            raise ModelError("Sharded weights require their complete weight index in the manifest")
        path = PurePosixPath(name)
        if path.is_absolute() or ".." in path.parts or name != str(path) or name == ".complete.json":
            raise ModelError("Unsafe manifest path")
        if len(checksum) != 64 or any(c not in "0123456789abcdef" for c in checksum):
            raise ModelError("Manifest requires lowercase SHA256 checksums")


def check_files(directory, spec):
    if any(path.is_symlink() for path in directory.rglob("*")):
        raise ModelError("Symlinks are not permitted in model artifacts")
    for name, checksum in spec["files"].items():
        path = directory / name
        if not path.is_file() or path.is_symlink() or digest(path) != checksum:
            raise ModelError(f"Missing or corrupt model file: {name}")
    for name in spec["files"]:
        if name.endswith((".safetensors.index.json", ".bin.index.json")):
            index = json.loads((directory / name).read_text())
            if not index["weight_map"] or not set(index["weight_map"].values()) <= set(spec["files"]):
                raise ModelError("Weight index references shards absent from the manifest")
    expected = set(spec["files"]) | {".complete.json"}
    actual = {str(p.relative_to(directory)) for p in directory.rglob("*") if not p.is_dir()}
    if actual - expected:
        raise ModelError("Unexpected files in model artifact")


def verify(directory, spec):
    validate_spec(spec)
    if directory.is_symlink():
        raise ModelError("Model artifact must not be a symlink")
    marker = json.loads((directory / ".complete.json").read_text())
    if marker != spec:
        raise ModelError("Model artifact identity mismatch")
    check_files(directory, spec)


def provision(root, spec, fetch):
    validate_spec(spec)
    root.mkdir(parents=True, exist_ok=True)
    with (root / ".download.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        final = root / identity(spec)
        if final.exists():
            verify(final, spec)
            return final
        staging = root / (identity(spec) + ".partial")
        staging.mkdir(exist_ok=True)
        if staging.is_symlink() or any(path.is_symlink() for path in staging.rglob("*")):
            raise ModelError("Unsafe symlink in model staging directory")
        for name, checksum in spec["files"].items():
            target = staging / name
            if target.is_file() and not target.is_symlink() and digest(target) == checksum:
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            source = Path(fetch(name))
            if digest(source) != checksum:
                raise ModelError(f"Downloaded checksum mismatch: {name}")
            temporary = target.with_name(target.name + ".chronicle-download")
            shutil.copyfile(source, temporary)
            os.replace(temporary, target)
        check_files(staging, spec)
        marker = staging / ".complete.json"
        marker.write_text(json.dumps(spec, sort_keys=True))
        verify(staging, spec)
        os.rename(staging, final)
        return final


def credential(name):
    value = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / name).read_text().strip()
    if "\n" in value or "\r" in value:
        raise ModelError("Credential must be a single line")
    return value


class NoReadinessRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        raise ModelError("Loopback model readiness endpoint unexpectedly redirected")


def ready(url, model, key, timeout):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoReadinessRedirect())
    deadline = time.monotonic() + timeout
    headers = {"Authorization": "Bearer " + key} if key else {}
    while True:
        try:
            request = urllib.request.Request(url + "/health", headers=headers)
            with opener.open(request, timeout=5) as response:
                if response.status != 200:
                    raise ModelError("Model health check did not return 200")
            request = urllib.request.Request(url + "/v1/models", headers=headers)
            with opener.open(request, timeout=5) as response:
                data = json.loads(response.read(1048576))
            if model not in [entry["id"] for entry in data["data"]]:
                raise ModelError("vLLM served model identity mismatch")
            return
        except (urllib.error.URLError, TimeoutError) as error:
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            if time.monotonic() >= deadline:
                raise ReadinessError("Timed out waiting for vLLM readiness") from None
            time.sleep(1)


# The options of vLLM that the launcher alone sets when its server reports a manifest.
OWNED_OPTIONS = ("hf-overrides", "pooler-config", "api-key", "middleware")
# The members of a model's configuration by which vLLM decides what `dimensions` a request may name.
DIMENSION_OVERRIDES = ("matryoshka_dimensions", "is_matryoshka", "embedding_size")
# The member by which a Transformers configuration reads one member under another's name: with it vLLM would take its
# widths from a member the launcher does not set.
REMAPPING_OVERRIDE = "attribute_map"
# The one kind of value beginning with a dash that vLLM's parser takes for a value: a whole number below zero.
NEGATIVE_WHOLE_NUMBER = re.compile(r"-\d+")
# The text `ready` embeds to see what the server it started gives, and how far that vector's norm may be from 1.
PROBE_TEXT = "readiness probe of the embedding server"
NORM_TOLERANCE = 1e-3
# How long `ready` waits in one blocking socket operation of a request it makes of a server with a manifest (the
# connection, the answer's head, each read of its body: not the request as a whole), and the most bytes it reads of
# one answer.
PROBE_SECONDS = 60
PROBE_ANSWER_BYTES = 1048576


def dimension_settings(document):
    """What vLLM is told so that it gives vectors of a manifest's dimensions and of no others: (members of
    `--hf-overrides`, members of `--pooler-config`).

    vLLM accepts a `dimensions` request for exactly the Matryoshka widths the model's configuration declares that
    are within the size it takes the model's vectors to have. Every manifest therefore declares its one width, and
    the native dimensions as that size. What vLLM does when nothing is declared depends on its version and on the
    model, and the launcher does not rest on it: for EmbeddingGemma 2, vLLM 0.32 refused every `dimensions` request
    and took the hidden size, 512, for the size of vectors that have 768, and vLLM 0.34 declares the widths 128, 256,
    512 and 768 by itself and answers a request for any of them. A manifest of fewer dimensions than the native ones
    also sets the pooler's `dimensions`, which vLLM gives every request that names none: every answer is cut to them
    and normalised. Measured for EmbeddingGemma 2 under vLLM 0.32 and 0.34, with a manifest of the native dimensions
    and 303 texts: the vectors of requests that name no `dimensions` differ between a server with this declaration
    and one with none in no component by more than between two starts of one server
    (docs/drafts/20261205-0030-embedding-models/u2-model-server-vllm-0.34.0.md, section 4). The declaration is what
    makes a server refuse other widths; `ready` then asks the started server, by sample (confirm_served)."""
    dimensions, native = document["dimensions"], document["details"]["nativeDimensions"]
    declared = {"matryoshka_dimensions": [dimensions], "embedding_size": native}
    pooler = {"dimensions": dimensions} if dimensions < native else {}
    return declared, pooler


def other_width(document):
    """The `dimensions` by which `ready` asks a server for another width than its manifest's: the first Matryoshka
    width of the manifest's details that is not its dimensions, the one a server left to a default would most likely
    give; without one, half the dimensions, and 1 for a manifest of one dimension (which is then its own width)."""
    dimensions = document["dimensions"]
    return next((width for width in document["details"]["matryoshka"] if width != dimensions), max(1, dimensions // 2))


def refuse_second_sources(vllm):
    """Refuses a vLLM configuration (a JSON object) that could set an option of OWNED_OPTIONS, set any option by
    something else than a key, or take an argument of the launcher for a value of its own.

    vLLM makes arguments of the file (vllm/utils/argparse_utils.py, load_config_file): `--key` for every key, then
    its value as one argument, or every item of a list as one argument each; nothing follows the key of a `true`.
    Its parser reads every argument that begins with a dash as an option, whichever of the two it came from
    (parse_args there, then argparse): the part before `=` names the option and the rest is its value; underscores
    before the first `.` count as dashes; `--name.member` sets a member of the option `name` to the argument after
    it, whatever that is; and any beginning of an option's name that no other option shares is that option. So four
    things are refused. A key with `=`: it carries a value. A value that begins with a dash and is no whole number:
    the parser would read an option in it, and in one with a `.` (`-0.5` too) a member that takes the next argument.
    A key with `.` whose value is `true`: its value would be the next argument. After the file's last key that next
    argument is the launcher's `--middleware`. A key whose name, up to its first `.` and with dashes for
    underscores, is the beginning of an owned option's name: no option of vLLM 0.32 or 0.34 is itself such a
    beginning, so this refuses only what the parser would take for the owned option or refuse as ambiguous. A
    refusal names the key up to its `=` and never a value. What the parser makes of a file that passes is not known
    here beyond this: `ready` checks the server that was started (confirm_served)."""
    for key, value in vllm.items():
        shown = repr(key.split("=", 1)[0])
        if "=" in key:
            raise ModelError(f"With an embedding manifest a key of the vLLM configuration carries no value after '=': key {shown}")
        name = key.split(".", 1)[0].replace("_", "-")
        owned = next((option for option in OWNED_OPTIONS if name and option.startswith(name)), None)
        if owned is not None:
            raise ModelError(f"With an embedding manifest the launcher alone sets {owned}, which a key of the vLLM configuration names: key {shown}")
        if "." in key and value is True:
            raise ModelError(f"With an embedding manifest a key of the vLLM configuration that names a member has a value of its own, not true: key {shown}")
        values = value if isinstance(value, list) else [] if isinstance(value, (bool, dict)) else [value]
        if any(text.startswith("-") and NEGATIVE_WHOLE_NUMBER.fullmatch(text) is None for text in map(str, values)):
            raise ModelError(f"With an embedding manifest no value of the vLLM configuration may read as an option: key {shown}")


def checked_manifest(config, spec):
    """The manifest the launcher's configuration names, as `serve` and `ready` both take it: (the middleware's module,
    the manifest of the file, whose body is the file's bytes). Refused unless it is one a server reports and its
    weights are the identity of the verified list `spec`."""
    named = config["manifest"]
    middleware = Path(named["middleware"])
    loader = importlib.util.spec_from_file_location(middleware.stem, middleware)
    module = importlib.util.module_from_spec(loader)
    loader.loader.exec_module(module)
    try:
        manifest = module.reported(module.read(named["document"]))
    except module.ManifestError as error:
        raise ModelError(f"Embedding manifest refused: {error}") from None
    if manifest.document["details"]["weights"] != identity(spec):
        raise ModelError("Embedding manifest names other weights than the verified ones")
    return module, manifest


def manifest_launch(config, spec):
    """What `serve` adds for the manifest its configuration names: (arguments of vLLM, environment). None named: none.

    A manifest is named by an object of `document` (the file), `middleware` (the module vLLM loads) and `hfOverrides`
    (the members of vLLM's `--hf-overrides` the operator needs, an object that may be empty).

    Refused unless the manifest is one a server reports, its weights are the identity of the verified list `spec`,
    and its model is the name the vLLM configuration serves. That configuration is read as JSON, which it must then
    be, and is no second source of what the launcher sets (refuse_second_sources): `--middleware`; `--hf-overrides`,
    the operator's members with those dimension_settings derives, which the operator's may not name, nor give
    another name (REMAPPING_OVERRIDE); and `--pooler-config`, the derived member alone. What else the operator's
    members make of the model's configuration is the operator's: the launcher looks no further into them, and
    `ready` checks the started server by sample. The API key is the credential's and no option at all. The
    middleware is told the digest of the bytes that were checked here, and serves no others."""
    named = config["manifest"]
    if named is None:
        return [], {}
    module, manifest = checked_manifest(config, spec)
    document = manifest.document
    try:
        vllm = json.loads(Path(config["vllmConfig"]).read_text())
    except ValueError:
        raise ModelError("With an embedding manifest the vLLM configuration must be JSON") from None
    if not isinstance(vllm, dict):
        raise ModelError("With an embedding manifest the vLLM configuration must be a JSON object")
    refuse_second_sources(vllm)
    # vLLM reads an option's name with underscores as the one with dashes.
    options = {name.replace("_", "-"): value for name, value in vllm.items()}
    if len(options) != len(vllm):
        raise ModelError("The vLLM configuration names an option twice")
    served = options.get("served-model-name")
    if document["model"] not in (served if isinstance(served, list) else [served]):
        raise ModelError("Embedding manifest names another model than the vLLM configuration serves")
    operator = named["hfOverrides"]
    if not isinstance(operator, dict):
        raise ModelError("The overrides named with an embedding manifest must be a JSON object")
    derived = next((name for name in DIMENSION_OVERRIDES if name in operator), None)
    if derived is not None:
        raise ModelError(f"The overrides named with an embedding manifest must not set what the launcher derives from it: {derived}")
    if REMAPPING_OVERRIDE in operator:
        raise ModelError(f"The overrides named with an embedding manifest must not set {REMAPPING_OVERRIDE}, which gives a member of the model's configuration another name")
    declared, cut = dimension_settings(document)
    middleware = Path(named["middleware"])
    arguments = ["--middleware", f"{middleware.stem}.{module.SERVING}", "--hf-overrides", json.dumps({**operator, **declared}, sort_keys=True)]
    if cut:
        arguments.extend(["--pooler-config", json.dumps(cut, sort_keys=True)])
    inherited = os.environ.get("PYTHONPATH")
    path = str(middleware.parent) + (os.pathsep + inherited if inherited else "")
    return arguments, {module.MANIFEST_ENVIRONMENT: named["document"], module.DIGEST_ENVIRONMENT: module.digest(manifest.body), "PYTHONPATH": path}


def confirm_served(url, key, module, manifest, wait=PROBE_SECONDS):
    """What `ready` requires, beyond health and name, of a server that was started with `manifest`: that it is the
    server the manifest describes, whatever vLLM made of its configuration and whatever its version does by default.
    Else ModelError, with a text that says which requirement failed and nothing of an answer but, for the last
    requirements, a number of components.

    The manifest path, asked with the key, answers 200 with the bytes that were validated (by their digest, the one
    the middleware was told). One text, embedded as a service embeds (the document prefix, `dimensions` in the
    request exactly when the manifest sends them), is answered 200 with the manifest's id as its one stamp and one
    vector of the manifest's dimensions, of finite numbers and of norm 1 within NORM_TOLERANCE. Then the same text is
    asked for in the ways a service does not ask: without `dimensions` where the manifest sends them (for a manifest
    that sends none the probe was that request), and with the `dimensions` of other_width. Neither may be answered
    200 with a vector of another number of components than the manifest's dimensions. So a server without the
    middleware, one that gives another width than the manifest states, one whose vectors are not normalised, and one
    that gives another width to a request that leaves the dimensions out or asks for another are not ready.

    Each of the two last requests is judged so (keeps_width). Not ready: an answer 200 that holds a vector of another
    width; no answer (none within the bound of a wait, a connection that ends without one); a redirect, which `ready`
    follows for no request. Passing: an answer of any other status, which is what vLLM gives under the launcher's
    declaration (dimension_settings); an answer 200 whose vectors all have the manifest's dimensions (the server
    took no notice of the parameter); an answer 200 that holds no vector, of which the probe before has required
    that the server answers with vectors. A manifest of one dimension with no other Matryoshka width is asked for
    its own width, which shows nothing.

    These requests are a check by sample of the server that was started: one other width, and the request without
    `dimensions`. They do not show that every other width is refused; the launcher's declaration is what makes vLLM
    refuse them. `wait` (PROBE_SECONDS) bounds each blocking socket operation of a request, not the request, and an
    answer is read to PROBE_ANSWER_BYTES at most. `ready` has no deadline of its own for these requests: what bounds
    the whole is its caller's (the unit's start timeout)."""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoReadinessRedirect())
    document = manifest.document

    def answered(request, limit):
        """Headers and body of an answer 200; None for any other answer and for none in time."""
        if key:
            request.add_header("Authorization", "Bearer " + key)
        try:
            with opener.open(request, timeout=wait) as response:
                return (response.headers, response.read(limit)) if response.status == 200 else None
        except (urllib.error.URLError, TimeoutError) as error:
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            return None

    def answer(request, limit, failure):
        found = answered(request, limit)
        if found is None:
            raise ModelError(failure)
        return found

    _, served = answer(urllib.request.Request(url + module.MANIFEST_PATH), module.MAX_BYTES + 1,
                       "Model readiness failed: the server does not serve the embedding manifest (its manifest path does not answer 200)")
    if module.digest(served) != module.digest(manifest.body):
        raise ModelError("Model readiness failed: the server serves another embedding manifest than the one that was checked")
    probe = {"model": document["model"], "input": [document["documentPrefix"] + PROBE_TEXT], "encoding_format": "float"}
    if document["sendDimensions"]:
        probe["dimensions"] = document["dimensions"]
    request = urllib.request.Request(url + module.EMBEDDINGS_PATH, data=json.dumps(probe).encode(), headers={"Content-Type": "application/json"})
    headers, body = answer(request, PROBE_ANSWER_BYTES, "Model readiness failed: the probe embedding is not answered 200")
    if headers.get_all(module.SPACE_HEADER.decode()) != [manifest.id]:
        raise ModelError("Model readiness failed: the probe embedding's answer does not carry the manifest's id as its one stamp")
    try:
        (entry,) = json.loads(body)["data"]
        vector = entry["embedding"]
    except (ValueError, KeyError, TypeError, RecursionError):
        vector = None
    if not isinstance(vector, list) or len(vector) != document["dimensions"]:
        raise ModelError("Model readiness failed: the probe embedding's answer is not one vector of the manifest's dimensions")
    if not all(type(value) is int or type(value) is float and math.isfinite(value) for value in vector):
        raise ModelError("Model readiness failed: the probe's vector holds a component that is no finite number")
    try:
        norm = math.sqrt(math.fsum(value * value for value in vector))
    except OverflowError:
        norm = math.inf
    if not abs(norm - 1) <= NORM_TOLERANCE:
        raise ModelError("Model readiness failed: the probe's vector is not of norm 1")

    def keeps_width(named, asked):
        """Asks for the probe text with `named` as its `dimensions` (None: without them); `asked` says which request
        this is in a failure's text. ModelError unless the answer is one that passes (confirm_served)."""
        body = {name: value for name, value in probe.items() if name != "dimensions"}
        if named is not None:
            body["dimensions"] = named
        request = urllib.request.Request(url + module.EMBEDDINGS_PATH, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
        if key:
            request.add_header("Authorization", "Bearer " + key)
        try:
            with opener.open(request, timeout=wait) as response:
                status, answer_body = response.status, response.read(PROBE_ANSWER_BYTES)
        except urllib.error.HTTPError as error:
            error.close()
            if 300 <= error.code < 400:
                raise ModelError("Loopback model readiness endpoint unexpectedly redirected") from None
            return
        except (OSError, http.client.HTTPException):
            raise ModelError(f"Model readiness failed: the server did not answer {asked} within the probe's bound") from None
        try:
            entries = json.loads(answer_body)["data"] if status == 200 else None
        except (ValueError, KeyError, TypeError, RecursionError):
            entries = None
        vectors = [entry.get("embedding") for entry in entries if isinstance(entry, dict)] if isinstance(entries, list) else []
        came = next((len(vector) for vector in vectors if isinstance(vector, list) and len(vector) != document["dimensions"]), None)
        if came is not None:
            raise ModelError(f"Model readiness failed: the server answered {asked} with a vector of {came} components, "
                             f"under a manifest of {document['dimensions']} dimensions")

    if document["sendDimensions"]:
        keeps_width(None, "a request without dimensions")
    other = other_width(document)
    keeps_width(other, f"a request for {other} dimensions")

def container_command(config, config_path, uid, gid, groups, credentials):
    directory = str(Path(config["root"]) / identity(config["weights"]))
    command = [config["podman"], "run", "--rm", "--replace", "--name", config["unit"],
               "--pull=missing", "--network=host", "--read-only", "--cap-drop=ALL",
               "--security-opt=no-new-privileges", "--user", f"{uid}:{gid}",
               "--ipc=private", "--shm-size=1g", "--tmpfs", "/tmp:rw,nosuid,nodev,mode=1777",
               "--entrypoint", "python3"]
    for group in groups:
        command.extend(["--group-add", str(group)])
    for device in config["devices"]:
        command.extend(["--device", "nvidia.com/gpu=" + device])
    mounts = [(directory, directory, "ro"), (config["cache"], config["cache"], "rw"),
              (config["helper"], config["helper"], "ro"), (config_path, config_path, "ro"),
              (config["vllmConfig"], config["vllmConfig"], "ro"), (credentials, credentials, "ro")]
    if config["manifest"] is not None:
        mounts.extend((path, path, "ro") for path in (config["manifest"]["document"], config["manifest"]["middleware"]))
    for source, target, mode in mounts:
        command.extend(["--volume", f"{source}:{target}:{mode}"])
    for name, value in config["environment"].items():
        command.extend(["--env", name + "=" + value])
    command.extend(["--env", "CREDENTIALS_DIRECTORY=" + credentials,
                    config["image"], config["helper"], "serve", config_path])
    return command


def stage_credential(runtime_directory, uid, gid, key):
    credentials = Path(runtime_directory) / "credentials"
    credentials.mkdir(mode=0o700, exist_ok=True)
    os.chown(credentials, uid, gid)
    target = credentials / "api-key"
    if target.exists():
        target.unlink()
    target.write_text(key)
    target.chmod(0o400)
    os.chown(target, uid, gid)
    return str(credentials)


def launch_container(config, config_path):
    verify(Path(config["root"]) / identity(config["weights"]), config["weights"])
    user = pwd.getpwnam(config["unit"])
    cache = Path(config["cache"]).lstat()
    if not stat.S_ISDIR(cache.st_mode) or cache.st_uid != user.pw_uid or cache.st_gid != user.pw_gid:
        raise ModelError("Model cache must already be a directory owned by the dedicated model user and group")
    credentials = stage_credential(config["runtime"], user.pw_uid, user.pw_gid, credential("api-key"))
    groups = [grp.getgrnam(name).gr_gid for name in ("video", "render")]
    command = container_command(config, config_path, user.pw_uid, user.pw_gid, groups, str(credentials))
    os.execv(command[0], command)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("operation", choices=["fetch", "serve", "ready", "container"])
    parser.add_argument("config")
    args = parser.parse_args()
    config = json.loads(Path(args.config).read_text())
    spec = config["weights"]
    directory = Path(config["root"]) / identity(spec)
    if args.operation == "fetch":
        from huggingface_hub import hf_hub_download
        token = credential("hf-token") if config["hfToken"] else False
        if config["hfToken"] and not token:
            raise ModelError("Configured HF token credential is empty; remove hfTokenFile for public unauthenticated downloads")
        provision(Path(config["root"]), spec, lambda name: hf_hub_download(
            repo_id=spec["repository"], revision=spec["revision"], filename=name,
            cache_dir=str(Path(config["root"]) / "download-cache"), token=token,
        ))
    elif args.operation == "container":
        launch_container(config, args.config)
    elif args.operation == "serve":
        verify(directory, spec)
        arguments, environment = manifest_launch(config, spec)
        key = credential("api-key")
        os.environ.pop("VLLM_API_KEY", None)
        if key:
            os.environ["VLLM_API_KEY"] = key
        os.environ.update(environment)
        os.execvp(config["executable"], [config["executable"], "serve", str(directory), "--config", config["vllmConfig"], *arguments])
    else:
        reported = None if config["manifest"] is None else checked_manifest(config, spec)
        ready(config["url"], config["model"], credential("api-key"), config["readyTimeout"])
        if reported is not None:
            confirm_served(config["url"], credential("api-key"), *reported)


if __name__ == "__main__":
    try:
        main()
    except (ModelError, ReadinessError) as error:
        print(f"Chronicle model runtime failed: {error}", file=sys.stderr)
        sys.exit(1)
    except Exception as error:
        # Do not echo HTTP exceptions, URLs or credentials from provider failures.
        print(f"Chronicle model runtime failed ({type(error).__name__})", file=sys.stderr)
        sys.exit(1)

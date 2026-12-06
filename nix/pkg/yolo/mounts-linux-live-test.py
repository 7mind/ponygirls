#!/usr/bin/env python3
"""Opt-in launch against a real Linux mount namespace; no model/network calls."""
import json
import os
import pathlib
import shlex
import shutil
import subprocess
import tempfile


SCRIPTS = pathlib.Path(__file__).resolve().parent
BASH = os.path.realpath(shutil.which("bash"))


def sandbox_tool(name):
    path = pathlib.Path(shutil.which(name))
    # Keep the executable name: coreutils may dispatch on argv[0].
    return str(path.parent.resolve() / path.name)


def executable(path, lines):
    path.write_text(f"#!{BASH}\n{lines}\n")
    path.chmod(0o755)


with tempfile.TemporaryDirectory(prefix="yolo-mounts-test-") as temp:
    work = pathlib.Path(temp).resolve()
    project, home, runtime, bin_dir, replacement, overlay = (
        work / name for name in ("project", "home", "runtime", "project/bin", "replacement", "overlay")
    )
    scratch = project / "scratch"
    for directory in (project, home, runtime, bin_dir, replacement, overlay, scratch):
        directory.mkdir()
    (scratch / "origin").write_text("scratch\n")
    (replacement / "origin").write_text("replacement\n")
    (overlay / "alias").symlink_to(project)
    executable(bin_dir / "pi", r'''
for arg in "$@"; do printf 'ARG: %s\n' "$arg"; done
IFS= read -r origin < "$PWD/scratch/origin"
printf 'ORIGIN: %s\n' "$origin"
if ( : > "$PWD/scratch/smoke-marker" ) 2>/dev/null; then
  echo 'WRITE: ok'
else
  echo 'WRITE: denied'
fi''')
    llm = work / "llm-sandbox"
    executable(llm, f'exec {shlex.quote(BASH)} {shlex.quote(str(SCRIPTS / "llm-sandbox.sh"))} "$@"')
    prompt_verifier = bin_dir / "mount-prompt"
    executable(prompt_verifier, (SCRIPTS / "mounts-linux-prompt.sh").read_text())
    env = {
        "HOME": str(home), "XDG_RUNTIME_DIR": str(runtime), "PATH": f"{bin_dir}:{os.environ['PATH']}",
        "YOLO_LLM_SANDBOX": str(llm), "YOLO_MOUNT_HELPERS": str(SCRIPTS / "mounts.sh"),
        "YOLO_CUSTOM_PROMPT": str(SCRIPTS / "custom-prompt.sh"), "YOLO_SANDBOX_ENTRYPOINT": str(SCRIPTS / "sandbox-entrypoint.sh"),
        "YOLO_MOUNT_PROMPT_ENTRYPOINT": str(prompt_verifier),
        "YOLO_MOUNT_STAT": sandbox_tool("stat"),
        "YOLO_MOUNT_FINDMNT": sandbox_tool("findmnt"),
        "YOLO_JQ": shutil.which("jq"), "YOLO_NIX_LD": shutil.which("true"),
        "YOLO_TASKSET": shutil.which("taskset"), "YOLO_SQLITE": shutil.which("true"),
        "YOLO_MOUNTS_JSON": json.dumps([{
            "path": str(scratch), "access": "rw", "tags": ["scratch"], "instruction": "documented scratch use",
        }]),
    }
    cases = (
        ("active read-write", "rw", [], "scratch", "ok", True),
        ("active read-only", "ro", [], "scratch", "denied", True),
        ("disabled; workspace grant remains", "rw", ["--disable=scratch"], "scratch", "ok", False),
        ("direct remap", "rw", ["--ro-bind", f"{replacement},{scratch}"], "replacement", "denied", False),
        ("remap via sandbox symlink", "rw", ["--bind", f"{overlay},{project / 'bridge'}",
                                             "--ro-bind", f"{replacement},{project / 'bridge' / 'alias' / 'scratch'}"],
         "replacement", "denied", False),
    )
    for name, mode, args, origin, write, note in cases:
        mounts = json.loads(env["YOLO_MOUNTS_JSON"])
        mounts[0]["access"] = mode
        run_env = {**env, "YOLO_MOUNTS_JSON": json.dumps(mounts)}
        result = subprocess.run([BASH, str(SCRIPTS / "yolo.sh"), *args, "pi"], cwd=project, env=run_env,
                                capture_output=True, text=True, timeout=15, check=False)
        assert result.returncode == 0, (name, result.returncode, result.stderr)
        assert f"ORIGIN: {origin}\n" in result.stdout, (name, result.stdout, result.stderr)
        assert f"WRITE: {write}\n" in result.stdout, (name, result.stdout, result.stderr)
        assert ("documented scratch use" in result.stdout) == note, (name, result.stdout, result.stderr)
        assert ("ARG: --append-system-prompt" in result.stdout) == note, (name, result.stdout, result.stderr)
        print(f"{name}: passed")

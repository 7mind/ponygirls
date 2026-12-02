"""Builds the two arms' instruction files and prints their sizes and hashes.

Arm a: the files deployed on this host. Arm b: the same AGENTS.md with the general context of an edited checkout in
place of the deployed one, and that checkout's pi-context.md. Usage: conditions.py EDITED_CHECKOUT BASE_CHECKOUT OUT_DIR
"""
import hashlib
import pathlib
import subprocess
import sys

GENERAL = ".#packages.x86_64-linux.llm-contexts.generalText"


def general(checkout: pathlib.Path) -> str:
    return subprocess.run(["nix", "eval", "--raw", GENERAL], cwd=checkout, check=True, capture_output=True, text=True).stdout


def main() -> None:
    if len(sys.argv) != 4:
        raise SystemExit("usage: conditions.py EDITED_CHECKOUT BASE_CHECKOUT OUT_DIR")
    edited, base, out = (pathlib.Path(argument).resolve() for argument in sys.argv[1:])
    agent = pathlib.Path.home() / ".pi" / "agent"
    deployed = (agent / "AGENTS.md").read_text()
    deployed_append = (agent / "APPEND_SYSTEM.md").read_text()
    base_general = general(base)
    if not deployed.startswith(base_general):
        raise SystemExit("the deployed AGENTS.md does not start with the base checkout's general context")
    if deployed_append != (base / "nix/pkg/llm-contexts/pi-context.md").read_text():
        raise SystemExit("the deployed APPEND_SYSTEM.md is not the base checkout's pi-context.md")
    arms = {
        "a": {"AGENTS.md": deployed, "APPEND_SYSTEM.md": deployed_append},
        "b": {"AGENTS.md": general(edited) + deployed[len(base_general):], "APPEND_SYSTEM.md": (edited / "nix/pkg/llm-contexts/pi-context.md").read_text()},
    }
    for arm, files in arms.items():
        (out / arm).mkdir(parents=True, exist_ok=True)
        for name, text in files.items():
            (out / arm / name).write_text(text)
            print(arm, name, len(text), "characters", hashlib.sha256(text.encode()).hexdigest())


if __name__ == "__main__":
    main()

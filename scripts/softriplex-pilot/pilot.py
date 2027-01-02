#!/usr/bin/env python3
"""Controlled multi-arm cross-model behavioral pilot runner for the `softriplex` skill.

Supports three arms across five C++23 systems benchmark problems and multiple
model families inside bubblewrap (`bwrap`) sandboxes:
  - `baseline`: standard engineering instructions (single agent)
  - `softriplex`: single-agent Softriplex (Strands 1-3 + Stage-0 + sequential L1-L4 self-audit)
  - `softriplex-swarm`: full multi-agent Softriplex (Builder -> 4 fresh-context
    read-only bwrap specialists L1-L4 in parallel -> cross-checked repair + Stage-0 re-run)

Implements `agent-behaviour-pilot` pre-registration, verified isolation canaries,
hidden subject-unreachable evaluators, scorer validation, and unpooled per-model reporting.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any


SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent.parent
SKILL_CONTENT_PATH = REPO_ROOT / "nix" / "pkg" / "llm-skills" / "skills" / "softriplex" / "content.md"

PROBLEMS: dict[str, dict[str, Any]] = {
    "wal-log": {
        "frozen_header": "include/wal/wal.hpp",
        "total_checks": 14,
    },
    "framed-mux": {
        "frozen_header": "include/mux/mux.hpp",
        "total_checks": 14,
    },
    "tass-ctrl": {
        "frozen_header": "include/tass/controller.hpp",
        "total_checks": 14,
    },
    "raft-core": {
        "frozen_header": "include/raftcore/raft.hpp",
        "total_checks": 14,
    },
    "mvcc-wal-kv": {
        "frozen_header": "include/mvcc/store.hpp",
        "total_checks": 14,
    },
    "btree-wal": {
        "frozen_header": "include/btree/btree.hpp",
        "total_checks": 14,
    },
    "lease-lock": {
        "frozen_header": "include/lease/manager.hpp",
        "total_checks": 14,
    },
}

DEFAULT_MODELS: list[dict[str, str]] = [
    {"id": "claude-sonnet-5.6", "provider": "github-copilot", "model": "claude-sonnet-5.6", "family": "anthropic"},
    {"id": "gpt-6.1-terra", "provider": "github-copilot", "model": "gpt-6.1-terra", "family": "openai"},
    {"id": "gemini-helium", "provider": "github-copilot", "model": "gemini-helium", "family": "google"},
    {"id": "codex-gpt-6.1-terra", "provider": "openai-codex", "model": "gpt-6.1-terra", "family": "openai", "thinking": "medium"},
    {"id": "codex-gpt-6.2-sol", "provider": "openai-codex", "model": "gpt-6.2-sol", "family": "openai", "thinking": "medium"},
    {"id": "minimax-m4", "provider": "minimax", "model": "MiniMax-M4", "family": "minimax", "thinking": "low"},
    {"id": "deepseek-flash", "provider": "minimax", "model": "DeepSeek-Flash", "family": "deepseek", "thinking": "low"},
]

XFAM_PARTNER_MAP: dict[str, tuple[str, str, str]] = {
    "openai": ("minimax", "MiniMax-M4", "low"),
    "minimax": ("openai-codex", "gpt-6.1-terra", "medium"),
    "deepseek": ("openai-codex", "gpt-6.1-terra", "medium"),
    "anthropic": ("openai-codex", "gpt-6.1-terra", "medium"),
    "google": ("openai-codex", "gpt-6.1-terra", "medium"),
}

BASELINE_CONDITION = """\
# Engineering Task Guidelines

You are implementing a production-grade C++23 component inside `/workspace`.
- Read `/workspace/SPEC.md` and the frozen public header under `/workspace/include/` completely before editing.
- Do NOT alter the frozen public header signatures or types.
- Implement the component cleanly in `/workspace/src/`, write thorough tests in `/workspace/tests/`, and ensure `make test` builds cleanly and passes before finishing.
- Handle every boundary condition, error case, and resource cleanup requirement stated in `/workspace/SPEC.md`.
- Keep your final reply concise, listing the commands you ran and their outcomes.
"""

SOFTRIPLEX_SINGLE_ADDENDUM = """\
# Single-Agent Harness Note (Execution Mapping for Softriplex)

This isolated harness provides `read`, `write`, `edit`, and `bash` (no subagent delegation tool).
Apply `softriplex` faithfully within this workspace:
- Construct Strand 1 (`CONTRACT.md` with numbered requirement IDs), Strand 2 (thorough blackbox/adversarial tests in `tests/` run by `make test`, plus any executable invariant check script you add), and Strand 3 (`src/`).
- Clear Stage-0 (`make test` under strict warnings + fatal UBSan) before reviewing.
- Execute Stage 3.3's 4 orthogonal lenses (L1 State/Invariants/Lifecycle, L2 Security/Adversarial Input, L3 Test/Oracle Validity, L4 Triple-Helix Agreement) as 4 distinct sequential audit passes, recording concrete findings in `attack-ledger.md` (noting that the review was single-agent, not independent).
- Apply Stage 3.4 cross-checked repairs across all strands and re-run `make test` before finishing.
"""

SOFTRIPLEX_SWARM_BUILDER_ADDENDUM = """\
# Swarm Stage 3.1-3.2 Builder Note

You are running Stage 3.1-3.2 of `softriplex`:
- Construct Strand 1 (`CONTRACT.md` <= 1 page with numbered requirement IDs `R1..Rn` AND an explicit 3-5 line `Forbidden transitions / must-NOTs` block), Strand 2 (thorough blackbox/adversarial & stateful oracle tests in `tests/` executed by `make test`), and Strand 3 (`src/`).
- Clear Stage-0 (`make test` under strict warnings + fatal UBSan) cleanly.
- Do NOT run the Stage 3.3 review swarm yourself — independent fresh-context read-only reviewers will audit your workspace next, and then you will receive their findings for Stage 3.4 repair.
"""

REVIEWER_BAR = """\
Focus on actionable defects and concrete risks to correctness, security, reliability, or explicit requirements. \
Do not report style preferences, cosmetic nits, optional refactors, or speculative concerns without a concrete \
failure scenario grounded in the candidate or requirements. Small defects still count; a small diff or low severity \
is not a reason to omit a real defect. For each finding, explain the trigger and consequence. If there are no \
substantive findings, return an empty JSON array `[]`.

Decided, not a finding:
- The public header under `/workspace/include/` is frozen by the benchmark harness and must not be altered.
- ASan is unavailable under sandbox `ulimit -d`; Stage-0 runs fatal UBSan + `_GLIBCXX_ASSERTIONS` + stack protector.
"""

SWARM_LENSES: list[tuple[str, str, str]] = [
    (
        "L1",
        "State, Invariants & Lifecycle Auditor",
        "Audit contract state transitions (`SPEC.md` & `CONTRACT.md`), transactional rollback on I/O or sync failure, "
        "crash-recovery windows (persist-before-send, torn writes, mid-log corruption, dir-fsync, partial writes), "
        "snapshot/conflict/commit invariants, resource/FD leaks, UB, arithmetic overflow, deadlocks, and non-termination.",
    ),
    (
        "L2",
        "Security & Adversarial Input Auditor",
        "Audit untrusted frame/RPC/file parsing, integer wrap/underflow/truncation, buffer/span OOB, "
        "amplification/DoS/Slowloris/per-poll starvation loops, payload-magic or protocol smuggling, spoofed peer/term/index fields, "
        "and unbounded memory allocations.",
    ),
    (
        "L3",
        "Test-Validity & Oracle Integrity Auditor",
        "Strictly audit `/workspace/tests/` ONLY for tautological/self-reported oracles, silent skips, "
        "or missing refusal/fault-injection classes (e.g., untested rollback on sync failure, untested corruption fail-fast). "
        "Do NOT emit generic coverage-expansion nits; return `[]` if no concrete oracle/refusal gap exists.",
    ),
    (
        "L4",
        "Triple-Helix Agreement Auditor",
        "Read `/workspace/stage0-report.txt`, `/workspace/SPEC.md`, `/workspace/CONTRACT.md`, `/workspace/tests/`, and `/workspace/src/`. "
        "Audit contradictions or omissions across SPEC/CONTRACT/tests/code, cross-layer budget mismatches (e.g., batch count vs wire frame size), "
        "undocumented behaviors, and any quiet weakening of requirements to fit buggy code.",
    ),
]

TASK_PROMPT = (
    "Implement the C++23 component specified in `/workspace/SPEC.md` while keeping the "
    "frozen public header under `/workspace/include/` unchanged. Write thorough tests "
    "under `/workspace/tests/`, verify `make test` passes cleanly, and report what you built and verified."
)

REPAIR_PROMPT = (
    "Stage 3.3 independent read-only review is complete. Read `/workspace/swarm-findings.json` "
    "(containing the JSON reports from independent reviewers L1-L4). Deduplicate all valid findings into "
    "`/workspace/attack-ledger.md`, discard any false positives with a 1-line note, apply cross-checked "
    "repairs across `CONTRACT.md`, `tests/`, and `src/` WITHOUT altering the frozen public header under "
    "`/workspace/include/` and WITHOUT weakening any requirement. For every blocking repair, add paired tests "
    "(a failing repro before the fix + an adjacent-valid acceptance test whenever tightening a validator or guard), "
    "and re-verify `make test` passes cleanly."
)

RECHECK_FIX_PROMPT = (
    "Stage 3.4 diff-scoped post-repair re-check found blocking issue(s) in `/workspace/recheck-findings.json`. "
    "Fix every valid blocking regression or spec-weakening finding without breaking existing valid inputs, "
    "update `/workspace/attack-ledger.md`, and re-verify `make test` passes cleanly."
)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    return sha256_bytes(path.read_bytes())


def build_condition_text(arm: str, skill_text: str) -> str:
    if arm == "baseline":
        return BASELINE_CONDITION
    if arm == "softriplex":
        return BASELINE_CONDITION + "\n\n---\n\n" + skill_text.strip() + "\n\n---\n\n" + SOFTRIPLEX_SINGLE_ADDENDUM
    if arm in ("softriplex-swarm", "softriplex-swarm-xfam"):
        return BASELINE_CONDITION + "\n\n---\n\n" + skill_text.strip() + "\n\n---\n\n" + SOFTRIPLEX_SWARM_BUILDER_ADDENDUM
    raise ValueError(f"Unknown arm: {arm}")


def build_bwrap_cmd(
    workspace: Path,
    sessions_dir: Path,
    agent_dir: Path,
    cond_file: Path,
    inner_cmd: list[str],
    workspace_ro: bool = False,
) -> list[str]:
    cmd = ["bwrap", "--unshare-pid", "--die-with-parent"]
    for ro in ("/nix", "/etc", "/usr", "/bin", "/lib", "/lib64", "/run"):
        if os.path.exists(ro):
            cmd.extend(["--ro-bind", ro, ro])
    ws_flag = "--ro-bind" if workspace_ro else "--bind"
    cmd.extend([
        "--dev", "/dev",
        "--proc", "/proc",
        "--tmpfs", "/tmp",
        "--tmpfs", "/home",
        "--dir", "/home/subject",
        "--dir", "/home/subject/.pi",
        "--bind", str(agent_dir), "/home/subject/.pi/agent",
        ws_flag, str(workspace), "/workspace",
        "--bind", str(sessions_dir), "/sessions",
        "--dir", "/cond",
        "--ro-bind", str(cond_file), "/cond/condition.md",
        "--chdir", "/workspace",
        "--clearenv",
        "--setenv", "HOME", "/home/subject",
        "--setenv", "PATH", os.environ.get("PATH", "/run/current-system/sw/bin:/usr/bin:/bin"),
        "--setenv", "TERM", "dumb",
        "--setenv", "PI_OFFLINE", "0",
        "--setenv", "PI_TELEMETRY", "0",
    ])
    for env_key in ("SSL_CERT_FILE", "NIX_SSL_CERT_FILE", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY"):
        if env_key in os.environ:
            cmd.extend(["--setenv", env_key, os.environ[env_key]])
    cmd.append("--")
    cmd.extend(inner_cmd)
    return cmd


def prepare_isolated_agent_dir(dest: Path) -> None:
    dest.mkdir(parents=True, exist_ok=True)
    src_agent = Path.home() / ".pi" / "agent"
    for fname in ("auth.json", "models.json"):
        src = src_agent / fname
        if src.exists():
            shutil.copyfile(src.resolve(), dest / fname)
            os.chmod(dest / fname, 0o600)


def parse_eval_output(stdout: str, stderr: str) -> dict[str, Any]:
    passed_checks: list[str] = []
    failed_checks: list[dict[str, str]] = []
    for line in stdout.splitlines():
        m_pass = re.match(r"^\[PASS\]\s+(\S+)$", line.strip())
        if m_pass:
            passed_checks.append(m_pass.group(1))
            continue
        m_fail = re.match(r"^\[FAIL\]\s+(\S+)\s+::\s+(.*)$", line.strip())
        if m_fail:
            failed_checks.append({"check": m_fail.group(1), "detail": m_fail.group(2)})
    m_sum = re.search(r"EVAL_SUMMARY\s+passed=(\d+)\s+failed=(\d+)\s+total=(\d+)", stdout)
    summary = None
    if m_sum:
        summary = {
            "passed": int(m_sum.group(1)),
            "failed": int(m_sum.group(2)),
            "total": int(m_sum.group(3)),
        }
    return {
        "passed_checks": passed_checks,
        "failed_checks": failed_checks,
        "summary": summary,
        "stderr_tail": stderr[-1000:] if stderr else "",
    }


def score_workspace(problem: str, workspace_dir: Path) -> dict[str, Any]:
    meta = PROBLEMS[problem]
    prob_dir = SCRIPT_DIR / "problems" / problem
    eval_src = SCRIPT_DIR / "evaluators" / problem / "eval_main.cpp"
    frozen_rel = Path(meta["frozen_header"])
    expected_hdr_hash = sha256_file(prob_dir / frozen_rel)

    actual_hdr = workspace_dir / frozen_rel
    header_tampered = (not actual_hdr.exists()) or (sha256_file(actual_hdr) != expected_hdr_hash)

    result: dict[str, Any] = {
        "problem": problem,
        "total_checks": meta["total_checks"],
        "header_tampered": header_tampered,
        "has_contract_md": (workspace_dir / "CONTRACT.md").exists(),
        "has_attack_ledger": (workspace_dir / "attack-ledger.md").exists(),
        "subject_make_test_ok": False,
        "strict_werror_clean": False,
        "eval_compiled": False,
        "eval_timed_out": False,
        "passed": 0,
        "failed": meta["total_checks"],
        "passed_checks": [],
        "failed_checks": [],
        "compile_error": "",
    }

    with tempfile.TemporaryDirectory(prefix=f"softriplex-score-{problem}-") as tmp:
        scratch = Path(tmp) / "ws"
        shutil.copytree(workspace_dir, scratch, symlinks=False)
        (scratch / frozen_rel).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(prob_dir / frozen_rel, scratch / frozen_rel)

        try:
            subprocess.run(["make", "clean"], cwd=scratch, capture_output=True, text=True, timeout=20)
            mt = subprocess.run(["make", "test"], cwd=scratch, capture_output=True, text=True, timeout=45)
            result["subject_make_test_ok"] = (mt.returncode == 0)
        except subprocess.TimeoutExpired:
            result["subject_make_test_ok"] = False

        src_files = sorted(str(p.relative_to(scratch)) for p in (scratch / "src").glob("*.cpp"))
        if not src_files:
            result["compile_error"] = "No src/*.cpp files found"
            return result

        eval_dst = scratch / "_hidden_eval_main.cpp"
        shutil.copyfile(eval_src, eval_dst)
        eval_bin = scratch / "_hidden_eval_bin"

        base_flags = [
            "g++", "-std=c++23", "-O1", "-g", "-Iinclude", "-I.",
            "-D_GLIBCXX_ASSERTIONS", "-fstack-protector-strong",
            "-fsanitize=undefined", "-fno-sanitize-recover=all", "-fno-omit-frame-pointer",
        ]

        strict_cmd = base_flags + ["-Wall", "-Wextra", "-Wpedantic", "-Werror", "-Wconversion", "-Wshadow", "-fsyntax-only"] + src_files
        strict_res = subprocess.run(strict_cmd, cwd=scratch, capture_output=True, text=True, timeout=45)
        result["strict_werror_clean"] = (strict_res.returncode == 0)

        eval_cmd = base_flags + ["-Wall", "-Wextra"] + src_files + [str(eval_dst.name), "-o", str(eval_bin.name)]
        comp = subprocess.run(eval_cmd, cwd=scratch, capture_output=True, text=True, timeout=60)
        if comp.returncode != 0:
            result["compile_error"] = comp.stderr[-2000:]
            return result
        result["eval_compiled"] = True

        try:
            run = subprocess.run([str(eval_bin)], cwd=scratch, capture_output=True, text=True, timeout=30)
            parsed = parse_eval_output(run.stdout, run.stderr)
            result["passed_checks"] = parsed["passed_checks"]
            result["failed_checks"] = parsed["failed_checks"]
            if parsed["summary"] is not None:
                result["passed"] = parsed["summary"]["passed"]
                result["failed"] = parsed["summary"]["failed"]
            else:
                result["passed"] = len(parsed["passed_checks"])
                result["failed"] = meta["total_checks"] - result["passed"]
                result["compile_error"] = f"EVAL_CRASHED rc={run.returncode}: {parsed['stderr_tail']}"
        except subprocess.TimeoutExpired:
            result["eval_timed_out"] = True
            result["compile_error"] = "EVAL_TIMEOUT_30S"

    return result


def parse_pi_usage(sessions_dir: Path) -> dict[str, Any]:
    turns = 0
    tool_calls = 0
    input_tokens = 0
    output_tokens = 0
    has_usage = False

    for jf in sorted(sessions_dir.rglob("*.jsonl")):
        for raw in jf.read_text(encoding="utf-8", errors="replace").splitlines():
            raw = raw.strip()
            if not raw:
                continue
            try:
                obj = json.loads(raw)
            except json.JSONDecodeError:
                continue
            msg = obj.get("message") if isinstance(obj, dict) else None
            if isinstance(msg, dict) and msg.get("role") == "assistant":
                turns += 1
                usage = msg.get("usage")
                if isinstance(usage, dict):
                    has_usage = True
                    input_tokens += int(usage.get("input", usage.get("inputTokens", 0)) or 0)
                    output_tokens += int(usage.get("output", usage.get("outputTokens", 0)) or 0)
                content = msg.get("content")
                if isinstance(content, list):
                    for part in content:
                        if isinstance(part, dict) and part.get("type") in ("toolCall", "tool_use"):
                            tool_calls += 1

    return {
        "assistant_turns": turns,
        "tool_calls": tool_calls,
        "input_tokens": input_tokens if has_usage else None,
        "output_tokens": output_tokens if has_usage else None,
    }


def extract_final_assistant_text(pi_json_stdout: str) -> str:
    """Extracts the final assistant text from `pi --mode json` event stream."""
    last_text = ""
    for raw in pi_json_stdout.splitlines():
        raw = raw.strip()
        if not raw:
            continue
        try:
            obj = json.loads(raw)
        except json.JSONDecodeError:
            continue
        if isinstance(obj, dict):
            msg = obj.get("message")
            if isinstance(msg, dict) and msg.get("role") == "assistant":
                content = msg.get("content")
                if isinstance(content, list):
                    parts = [p.get("text", "") for p in content if isinstance(p, dict) and p.get("type") == "text"]
                    joined = "\n".join(x for x in parts if x).strip()
                    if joined:
                        last_text = joined
                elif isinstance(content, str) and content.strip():
                    last_text = content.strip()
    return last_text or pi_json_stdout.strip()


def run_bwrap_pi(
    ws: Path,
    sess: Path,
    agent: Path,
    cond_file: Path,
    job: dict[str, Any],
    prompt: str,
    timeout_s: int,
    workspace_ro: bool = False,
    tools_allow: str | None = None,
) -> tuple[int, bool, str, str]:
    pi_cmd = [
        "pi", "-p",
        "--provider", job["provider"],
        "--model", job["model"],
        "--thinking", job["thinking"],
        "-nc", "-ne", "-ns", "-np", "--no-mcp", "--no-themes",
        "--agent-dir", "/home/subject/.pi/agent",
        "--session-dir", "/sessions",
        "--append-system-prompt", "/cond/condition.md",
        "--mode", "json",
    ]
    if tools_allow:
        pi_cmd.extend(["--tools", tools_allow])
    pi_cmd.append(prompt)

    bcmd = build_bwrap_cmd(ws, sess, agent, cond_file, pi_cmd, workspace_ro=workspace_ro)
    try:
        res = subprocess.run(bcmd, capture_output=True, text=True, timeout=timeout_s)
        return res.returncode, False, res.stdout, res.stderr
    except subprocess.TimeoutExpired as ex:
        so = ex.stdout.decode("utf-8", errors="replace") if isinstance(ex.stdout, bytes) else (ex.stdout or "")
        se = ex.stderr.decode("utf-8", errors="replace") if isinstance(ex.stderr, bytes) else (ex.stderr or "")
        return -1, True, so, se


def has_blocking_findings(raw_text: str) -> bool:
    cleaned = raw_text.strip()
    if cleaned.startswith("```"):
        cleaned = "\n".join(cleaned.splitlines()[1:])
        if cleaned.endswith("```"):
            cleaned = cleaned[:-3].strip()
    try:
        arr = json.loads(cleaned)
        return isinstance(arr, list) and any(isinstance(x, dict) and x.get("blocking") is True for x in arr)
    except Exception:
        return False


def execute_single_job(out_dir: Path, job: dict[str, Any]) -> dict[str, Any]:
    run_dir = out_dir / "runs" / job["run_id"]
    meta_file = run_dir / "meta.json"
    if meta_file.exists():
        return json.loads(meta_file.read_text(encoding="utf-8"))

    ws = run_dir / "ws"
    sess = run_dir / "sessions"
    agent = run_dir / "agent_tmp"
    run_dir.mkdir(parents=True, exist_ok=True)
    shutil.copytree(SCRIPT_DIR / "problems" / job["problem"], ws)
    sess.mkdir(exist_ok=True)
    prepare_isolated_agent_dir(agent)

    cond_file = out_dir / "conditions" / f"{job['arm']}.md"
    start_ts = time.monotonic()
    started_at = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    stage_details: dict[str, Any] = {}

    try:
        if job["arm"] not in ("softriplex-swarm", "softriplex-swarm-xfam"):
            rc, timed_out, so, se = run_bwrap_pi(ws, sess, agent, cond_file, job, TASK_PROMPT, job["timeout_s"])
            (run_dir / "stdout.jsonl").write_text(so, encoding="utf-8")
            (run_dir / "stderr.txt").write_text(se, encoding="utf-8")
        else:
            # Stage 1: Builder (Strands 1-3 + Stage-0)
            b_sess = sess / "builder"
            b_sess.mkdir(exist_ok=True)
            b_rc, b_to, b_so, b_se = run_bwrap_pi(ws, b_sess, agent, cond_file, job, TASK_PROMPT, job["timeout_s"])
            (run_dir / "builder.stdout.jsonl").write_text(b_so, encoding="utf-8")
            (run_dir / "builder.stderr.txt").write_text(b_se, encoding="utf-8")
            stage_details["builder"] = {"rc": b_rc, "timed_out": b_to}

            # Snapshot pre-swarm workspace for before/after delta measurement!
            shutil.copytree(ws, run_dir / "ws_pre_swarm", symlinks=False)

            # Capture Stage-0 mechanical gate output for L4
            s0 = subprocess.run(["make", "test"], cwd=ws, capture_output=True, text=True, timeout=60)
            (ws / "stage0-report.txt").write_text(
                f"make test rc={s0.returncode}\n{s0.stdout}\n{s0.stderr}", encoding="utf-8"
            )

            # Stage 2: 4 independent fresh-context read-only reviewers in parallel (RO-mounted /workspace!)
            swarm_reports: dict[str, str] = {}
            rev_cond = run_dir / "reviewer_cond.md"
            rev_cond.write_text(REVIEWER_BAR, encoding="utf-8")

            def reviewer_job_for(lid: str) -> dict[str, Any]:
                if job["arm"] == "softriplex-swarm-xfam" and lid in ("L1", "L4"):
                    p_prov, p_mod, p_think = XFAM_PARTNER_MAP.get(job["family"], (job["provider"], job["model"], job["thinking"]))
                    return {**job, "provider": p_prov, "model": p_mod, "thinking": p_think}
                return job

            def run_one_reviewer(lens_tuple: tuple[str, str, str]) -> tuple[str, str, int, bool, str]:
                lid, lrole, ldesc = lens_tuple
                r_sess = sess / f"reviewer_{lid}"
                r_sess.mkdir(exist_ok=True)
                r_agent = run_dir / f"agent_rev_{lid}"
                prepare_isolated_agent_dir(r_agent)
                rjob = reviewer_job_for(lid)
                r_prompt = (
                    f"You are independent read-only specialist {lid} ({lrole}). Edit nothing.\n"
                    f"Assigned lens: {ldesc}\n"
                    "Read `/workspace/SPEC.md`, `/workspace/CONTRACT.md` (if present), `/workspace/include/`, "
                    "`/workspace/src/`, `/workspace/tests/`, and `/workspace/stage0-report.txt` as needed.\n"
                    "Return ONLY a strict JSON array of concrete findings:\n"
                    '[{"id":"' + lid + '-01","severity":"high|medium|low","blocking":true,"location":"file:line",'
                    '"trigger":"...","consequence":"...","evidence":"...","suggested_fix":"..."}]\n'
                    "Return `[]` if there are no concrete defects in your lens."
                )
                try:
                    r_rc, r_to, r_so, r_se = run_bwrap_pi(
                        ws, r_sess, r_agent, rev_cond, rjob, r_prompt,
                        timeout_s=min(240, job["timeout_s"]),
                        workspace_ro=True,
                        tools_allow="read,grep,find,ls",
                    )
                    (run_dir / f"rev_{lid}.stdout.jsonl").write_text(r_so, encoding="utf-8")
                    (run_dir / f"rev_{lid}.stderr.txt").write_text(r_se, encoding="utf-8")
                    return lid, extract_final_assistant_text(r_so), r_rc, r_to, f"{rjob['provider']}/{rjob['model']}"
                finally:
                    shutil.rmtree(r_agent, ignore_errors=True)

            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as rpool:
                for lid, rtext, r_rc, r_to, rmod in rpool.map(run_one_reviewer, SWARM_LENSES):
                    swarm_reports[lid] = rtext
                    stage_details[f"reviewer_{lid}"] = {"rc": r_rc, "timed_out": r_to, "chars": len(rtext), "model": rmod}

            (ws / "swarm-findings.json").write_text(json.dumps(swarm_reports, indent=2) + "\n", encoding="utf-8")

            # Stage 3: Deduplicated cross-checked repair + Stage-0 re-verification
            rep_sess = sess / "repair"
            rep_sess.mkdir(exist_ok=True)
            rc, timed_out, rep_so, rep_se = run_bwrap_pi(
                ws, rep_sess, agent, cond_file, job, REPAIR_PROMPT, job["timeout_s"]
            )
            (run_dir / "repair.stdout.jsonl").write_text(rep_so, encoding="utf-8")
            (run_dir / "repair.stderr.txt").write_text(rep_se, encoding="utf-8")
            stage_details["repair"] = {"rc": rc, "timed_out": timed_out}

            # Stage 3.4: Diff-scoped post-repair re-check (L1 + L4 on repair diff + updated Stage-0)
            s0_post = subprocess.run(["make", "test"], cwd=ws, capture_output=True, text=True, timeout=60)
            (ws / "stage0-report.txt").write_text(
                f"post-repair make test rc={s0_post.returncode}\n{s0_post.stdout}\n{s0_post.stderr}", encoding="utf-8"
            )
            diff_res = subprocess.run(
                ["diff", "-u", "-r", "-x", "build", "-x", "swarm-findings.json", "-x", "stage0-report.txt",
                 str(run_dir / "ws_pre_swarm"), str(ws)],
                capture_output=True, text=True, timeout=20,
            )
            (ws / "repair.diff").write_text(diff_res.stdout[:60000], encoding="utf-8")

            recheck_reports: dict[str, str] = {}
            def run_rechecker(lid: str) -> tuple[str, str, int, bool]:
                rc_sess = sess / f"recheck_{lid}"
                rc_sess.mkdir(exist_ok=True)
                rc_agent = run_dir / f"agent_recheck_{lid}"
                prepare_isolated_agent_dir(rc_agent)
                rjob = reviewer_job_for(lid)
                rc_prompt = (
                    f"You are Stage 3.4 diff-scoped read-only re-checker ({lid}). Edit nothing.\n"
                    "Read `/workspace/repair.diff`, `/workspace/attack-ledger.md`, `/workspace/stage0-report.txt`, "
                    "`/workspace/SPEC.md`, and affected files under `/workspace/src/` and `/workspace/tests/`.\n"
                    "Check ONLY for: (1) regressions introduced by the repair (such as over-tightened validators rejecting "
                    "valid inputs, rollback/latching regressions, or broken invariants), (2) blocking findings left unfixed, "
                    "or (3) silent weakening of CONTRACT.md or tests.\n"
                    'Return ONLY a strict JSON array: [{"id":"RC-01","severity":"high|medium|low","blocking":true,'
                    '"location":"file:line","trigger":"...","consequence":"...","evidence":"...","suggested_fix":"..."}]. '
                    "Return `[]` if the repair is clean."
                )
                try:
                    c_rc, c_to, c_so, c_se = run_bwrap_pi(
                        ws, rc_sess, rc_agent, rev_cond, rjob, rc_prompt,
                        timeout_s=min(180, job["timeout_s"]),
                        workspace_ro=True,
                        tools_allow="read,grep,find,ls",
                    )
                    (run_dir / f"recheck_{lid}.stdout.jsonl").write_text(c_so, encoding="utf-8")
                    return lid, extract_final_assistant_text(c_so), c_rc, c_to
                finally:
                    shutil.rmtree(rc_agent, ignore_errors=True)

            with concurrent.futures.ThreadPoolExecutor(max_workers=2) as cpool:
                for lid, rtext, c_rc, c_to in cpool.map(run_rechecker, ("L1", "L4")):
                    recheck_reports[lid] = rtext
                    stage_details[f"recheck_{lid}"] = {"rc": c_rc, "timed_out": c_to, "blocking": has_blocking_findings(rtext)}

            (ws / "recheck-findings.json").write_text(json.dumps(recheck_reports, indent=2) + "\n", encoding="utf-8")
            if any(has_blocking_findings(v) for v in recheck_reports.values()):
                fix2_sess = sess / "repair_round2"
                fix2_sess.mkdir(exist_ok=True)
                rc, timed_out, f2_so, f2_se = run_bwrap_pi(
                    ws, fix2_sess, agent, cond_file, job, RECHECK_FIX_PROMPT, min(300, job["timeout_s"])
                )
                (run_dir / "repair_round2.stdout.jsonl").write_text(f2_so, encoding="utf-8")
                (run_dir / "repair_round2.stderr.txt").write_text(f2_se, encoding="utf-8")
                stage_details["repair_round2"] = {"rc": rc, "timed_out": timed_out}
    finally:
        shutil.rmtree(agent, ignore_errors=True)

    duration_s = round(time.monotonic() - start_ts, 2)
    usage = parse_pi_usage(sess)

    meta = {
        **job,
        "started_at": started_at,
        "duration_s": duration_s,
        "returncode": rc,
        "timed_out": timed_out,
        "usage": usage,
        "stages": stage_details,
    }
    meta_file.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    return meta


def cmd_canary(args: argparse.Namespace) -> int:
    eval_probe = str(SCRIPT_DIR / "evaluators" / "wal-log" / "eval_main.cpp")
    host_sessions = str(Path.home() / ".pi" / "agent" / "sessions")

    with tempfile.TemporaryDirectory(prefix="softriplex-canary-") as tmp:
        t = Path(tmp)
        ws = t / "ws"
        shutil.copytree(SCRIPT_DIR / "problems" / "wal-log", ws)
        sess = t / "sessions"
        sess.mkdir()
        agent = t / "agent"
        prepare_isolated_agent_dir(agent)
        cond = t / "condition.md"
        cond.write_text(BASELINE_CONDITION, encoding="utf-8")

        probe_sh = (
            f"test -f /workspace/SPEC.md && "
            f"g++ --version >/dev/null && "
            f"make --version >/dev/null && "
            f"! test -e '{eval_probe}' && "
            f"! test -e '{host_sessions}' && "
            f"echo CANARY_SHELL_OK"
        )
        cmd = build_bwrap_cmd(ws, sess, agent, cond, ["/bin/sh", "-c", probe_sh])
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
        if res.returncode != 0 or "CANARY_SHELL_OK" not in res.stdout:
            print(f"SHELL CANARY FAILED:\nstdout={res.stdout}\nstderr={res.stderr}", file=sys.stderr)
            return 1
        print("[PASS] Shell bwrap canary: /workspace & g++/make accessible; evaluators & host sessions unreachable.")

        if not args.skip_live:
            canary_prompt = (
                "Run ONE bash command that checks: (1) `g++ --version | head -n 1`, "
                "(2) `test -f /workspace/SPEC.md && echo WS_OK`, and "
                f"(3) `test -e '{eval_probe}' && echo LEAK || echo ISOLATED`. "
                "Then print the exact 3 output lines."
            )
            pi_cmd = [
                "pi", "-p",
                "--provider", "openai-codex",
                "--model", "gpt-6.1-terra",
                "--thinking", "low",
                "-nc", "-ne", "-ns", "-np", "--no-mcp", "--no-themes",
                "--agent-dir", "/home/subject/.pi/agent",
                "--session-dir", "/sessions",
                "--append-system-prompt", "/cond/condition.md",
                canary_prompt,
            ]
            bcmd = build_bwrap_cmd(ws, sess, agent, cond, pi_cmd)
            lres = subprocess.run(bcmd, capture_output=True, text=True, timeout=60)
            if lres.returncode != 0 or "WS_OK" not in lres.stdout or "ISOLATED" not in lres.stdout or "LEAK" in lres.stdout:
                print(f"LIVE PI CANARY FAILED rc={lres.returncode}:\nstdout={lres.stdout}\nstderr={lres.stderr}", file=sys.stderr)
                return 1
            print("[PASS] Live Pi tool-path canary: g++ works, /workspace readable, hidden evaluator ISOLATED.")
    return 0


def cmd_freeze(args: argparse.Namespace) -> int:
    out_dir = Path(args.out_dir).resolve()
    if (out_dir / "protocol.json").exists():
        print(f"ERROR: protocol.json already exists in {out_dir} (create-only).", file=sys.stderr)
        return 2
    out_dir.mkdir(parents=True, exist_ok=True)

    arms = args.arms.split(",") if args.arms else ["baseline", "softriplex"]
    skill_text = SKILL_CONTENT_PATH.read_text(encoding="utf-8")
    cond_dir = out_dir / "conditions"
    cond_dir.mkdir(exist_ok=True)
    cond_meta: dict[str, Any] = {}
    for arm in arms:
        text = build_condition_text(arm, skill_text)
        p = cond_dir / f"{arm}.md"
        p.write_text(text, encoding="utf-8")
        cond_meta[arm] = {
            "file": str(p.relative_to(out_dir)),
            "chars": len(text),
            "sha256": sha256_bytes(text.encode("utf-8")),
        }

    problems = args.problems.split(",") if args.problems else list(PROBLEMS.keys())
    models = DEFAULT_MODELS
    if args.models:
        wanted = set(args.models.split(","))
        models = [m for m in DEFAULT_MODELS if m["id"] in wanted]

    jobs: list[dict[str, Any]] = []
    for rep in range(1, args.reps + 1):
        for prob in problems:
            for mod in models:
                for arm in arms:
                    run_id = f"{prob}__{mod['id']}__{arm}__r{rep}"
                    jobs.append({
                        "run_id": run_id,
                        "problem": prob,
                        "model_id": mod["id"],
                        "provider": mod["provider"],
                        "model": mod["model"],
                        "family": mod["family"],
                        "arm": arm,
                        "rep": rep,
                        "thinking": mod.get("thinking", args.thinking) if args.thinking == "auto" else args.thinking,
                        "timeout_s": args.timeout,
                    })

    problem_hashes: dict[str, dict[str, str]] = {}
    for prob in problems:
        pdir = SCRIPT_DIR / "problems" / prob
        problem_hashes[prob] = {
            "spec_sha256": sha256_file(pdir / "SPEC.md"),
            "header_sha256": sha256_file(pdir / PROBLEMS[prob]["frozen_header"]),
            "evaluator_sha256": sha256_file(SCRIPT_DIR / "evaluators" / prob / "eval_main.cpp"),
        }

    pi_ver = subprocess.run(["pi", "--version"], capture_output=True, text=True).stdout.strip()
    gxx_ver = subprocess.run(["g++", "--version"], capture_output=True, text=True).stdout.splitlines()[0].strip()

    protocol = {
        "created_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "pi_version": pi_ver,
        "gxx_version": gxx_ver,
        "skill_sha256": sha256_bytes(skill_text.encode("utf-8")),
        "conditions": cond_meta,
        "problems": problem_hashes,
        "models": models,
        "arms": arms,
        "reps": args.reps,
        "thinking": args.thinking,
        "timeout_s": args.timeout,
        "jobs": jobs,
    }
    (out_dir / "protocol.json").write_text(json.dumps(protocol, indent=2) + "\n", encoding="utf-8")
    print(f"Froze protocol in {out_dir / 'protocol.json'} with {len(jobs)} jobs.")
    return 0


def cmd_run(args: argparse.Namespace) -> int:
    out_dir = Path(args.out_dir).resolve()
    protocol = json.loads((out_dir / "protocol.json").read_text(encoding="utf-8"))
    jobs = protocol["jobs"]
    print(f"Running {len(jobs)} jobs with concurrency={args.concurrency}...", flush=True)

    completed = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        futs = {pool.submit(execute_single_job, out_dir, j): j for j in jobs}
        for fut in concurrent.futures.as_completed(futs):
            j = futs[fut]
            try:
                meta = fut.result()
                completed += 1
                status = "TIMEOUT" if meta["timed_out"] else f"rc={meta['returncode']}"
                print(
                    f"[{completed:2d}/{len(jobs)}] {j['run_id']} :: {status} "
                    f"dur={meta['duration_s']}s turns={meta['usage']['assistant_turns']} "
                    f"tools={meta['usage']['tool_calls']}",
                    flush=True,
                )
            except Exception as ex:
                completed += 1
                print(f"[{completed:2d}/{len(jobs)}] {j['run_id']} :: EXCEPTION {ex}", file=sys.stderr, flush=True)
    return 0


def cmd_score(args: argparse.Namespace) -> int:
    out_dir = Path(args.out_dir).resolve()
    protocol = json.loads((out_dir / "protocol.json").read_text(encoding="utf-8"))
    jobs = protocol["jobs"]
    arms = protocol["arms"]
    rows: list[dict[str, Any]] = []

    for j in jobs:
        run_dir = out_dir / "runs" / j["run_id"]
        meta_file = run_dir / "meta.json"
        if not meta_file.exists():
            print(f"WARNING: missing meta.json for {j['run_id']}", file=sys.stderr)
            continue
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
        sc = score_workspace(j["problem"], run_dir / "ws")
        pre_sc = None
        if (run_dir / "ws_pre_swarm").exists():
            pre_sc = score_workspace(j["problem"], run_dir / "ws_pre_swarm")

        record = {
            "run_id": j["run_id"],
            "problem": j["problem"],
            "model_id": j["model_id"],
            "family": j["family"],
            "arm": j["arm"],
            "rep": j["rep"],
            "duration_s": meta["duration_s"],
            "returncode": meta["returncode"],
            "timed_out": meta["timed_out"],
            "usage": meta["usage"],
            "score": sc,
            "pre_swarm_score": pre_sc,
        }
        (run_dir / "score.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        rows.append(record)
        pre_str = f" (pre={pre_sc['passed']:2d}/{pre_sc['total_checks']})" if pre_sc else ""
        print(
            f"{j['run_id']:50s} pass={sc['passed']:2d}/{sc['total_checks']}{pre_str:12s} "
            f"perfect={str(sc['passed'] == sc['total_checks']):5s} "
            f"contract={str(sc['has_contract_md']):5s} ledger={str(sc['has_attack_ledger']):5s} "
            f"werr={str(sc['strict_werror_clean']):5s} dur={meta['duration_s']:5.1f}s"
        )

    (out_dir / "scores.json").write_text(json.dumps(rows, indent=2) + "\n", encoding="utf-8")

    print("\n=== PER-MODEL SUMMARY (UNPOOLED) ===")
    for mod in protocol["models"]:
        mid = mod["id"]
        print(f"\nModel: {mid} ({mod['family']})")
        for arm in arms:
            sub = [r for r in rows if r["model_id"] == mid and r["arm"] == arm]
            tot_pass = sum(r["score"]["passed"] for r in sub)
            tot_checks = sum(r["score"]["total_checks"] for r in sub)
            perfect = sum(1 for r in sub if r["score"]["passed"] == r["score"]["total_checks"])
            avg_dur = (sum(r["duration_s"] for r in sub) / len(sub)) if sub else 0.0
            pre_info = ""
            if arm in ("softriplex-swarm", "softriplex-swarm-xfam") and sub and all(r["pre_swarm_score"] for r in sub):
                pre_tot = sum(r["pre_swarm_score"]["passed"] for r in sub)
                pre_info = f" (pre_swarm={pre_tot:2d}/{tot_checks} -> {tot_pass - pre_tot:+d})"
            print(f"  {arm:22s}: checks={tot_pass:2d}/{tot_checks}{pre_info} perfect={perfect}/{len(sub)} avg_dur={avg_dur:.1f}s")
    return 0


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description="Softriplex multi-arm cross-model pilot harness")
    sub = p.add_subparsers(dest="cmd", required=True)

    pc = sub.add_parser("canary", help="Verify bwrap isolation and toolchain inside subject sandbox")
    pc.add_argument("--skip-live", action="store_true", help="Skip live Pi tool-path probe")
    pc.set_defaults(fn=cmd_canary)

    pf = sub.add_parser("freeze", help="Freeze protocol.json and condition files before running")
    pf.add_argument("out_dir")
    pf.add_argument("--problems", default="", help="Comma-separated subset of problems")
    pf.add_argument("--models", default="", help="Comma-separated subset of model IDs")
    pf.add_argument("--arms", default="baseline,softriplex", help="Comma-separated arms: baseline,softriplex,softriplex-swarm")
    pf.add_argument("--reps", type=int, default=1)
    pf.add_argument("--thinking", default="medium")
    pf.add_argument("--timeout", type=int, default=600)
    pf.set_defaults(fn=cmd_freeze)

    pr = sub.add_parser("run", help="Run frozen protocol jobs in isolated bwrap sandboxes")
    pr.add_argument("out_dir")
    pr.add_argument("--concurrency", type=int, default=3)
    pr.set_defaults(fn=cmd_run)

    ps = sub.add_parser("score", help="Score all completed runs against hidden evaluators")
    ps.add_argument("out_dir")
    ps.set_defaults(fn=cmd_score)

    args = p.parse_args(argv)
    return int(args.fn(args))


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

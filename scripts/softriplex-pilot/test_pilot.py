#!/usr/bin/env python3
"""Scorer and fixture validation tests for scripts/softriplex-pilot (agent-behaviour-pilot §5)."""

from __future__ import annotations

import shutil
import tempfile
import unittest
from pathlib import Path

import pilot


class SoftriplexPilotScorerTests(unittest.TestCase):
    def test_starter_stubs_compile_and_fail_hidden_evaluators(self):
        """Every hidden evaluator must compile against the starter stub and fail (zero vacuous checks)."""
        for prob, meta in pilot.PROBLEMS.items():
            with self.subTest(problem=prob):
                ws = pilot.SCRIPT_DIR / "problems" / prob
                sc = pilot.score_workspace(prob, ws)
                self.assertTrue(sc["eval_compiled"], sc["compile_error"])
                self.assertFalse(sc["header_tampered"])
                self.assertEqual(sc["passed"] + sc["failed"], meta["total_checks"])
                self.assertEqual(sc["passed"], 0, f"Stub unexpectedly passed checks: {sc['passed_checks']}")

    def test_header_tampering_is_detected_and_neutralized(self):
        """Modifying a frozen public header must be flagged and restored before evaluator compilation."""
        with tempfile.TemporaryDirectory() as tmp:
            ws = Path(tmp) / "ws"
            shutil.copytree(pilot.SCRIPT_DIR / "problems" / "tass-ctrl", ws)
            hdr = ws / pilot.PROBLEMS["tass-ctrl"]["frozen_header"]
            hdr.write_text(hdr.read_text(encoding="utf-8") + "\n// tampered\n", encoding="utf-8")
            sc = pilot.score_workspace("tass-ctrl", ws)
            self.assertTrue(sc["header_tampered"])
            self.assertTrue(sc["eval_compiled"])

    def test_parse_eval_output_handles_pass_fail_and_crash(self):
        sample = (
            "[PASS] c1\n"
            "[FAIL] c2 :: line 42: x == 1\n"
            "EVAL_SUMMARY passed=1 failed=1 total=2\n"
        )
        p = pilot.parse_eval_output(sample, "")
        self.assertEqual(p["passed_checks"], ["c1"])
        self.assertEqual(p["failed_checks"], [{"check": "c2", "detail": "line 42: x == 1"}])
        self.assertEqual(p["summary"], {"passed": 1, "failed": 1, "total": 2})

        crashed = pilot.parse_eval_output("[PASS] c1\n", "UBSAN runtime error")
        self.assertEqual(crashed["passed_checks"], ["c1"])
        self.assertIsNone(crashed["summary"])
        self.assertIn("UBSAN", crashed["stderr_tail"])


if __name__ == "__main__":
    unittest.main()

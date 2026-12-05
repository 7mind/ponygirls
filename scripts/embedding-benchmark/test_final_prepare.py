"""Tests of the final test's gate and of the delivered directory. Run: python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'"""

import argparse
import contextlib
import io
import json
import os
import tempfile
import unittest

import final_prepare
import store
import student_data
import student_deliver


def choice(identity="i", recipe="LK", seed=1, run="train/LK-s1", recorded_at="2026-12-06T00:00:00Z"):
    return {"recorded_at": recorded_at, "chosen": {"recipe": recipe, "seed": seed, "run": run, "delivered_identity": identity}}


class Identity(unittest.TestCase):
    def test_a_directory_s_identity_is_over_every_file_and_not_over_their_order(self):
        files = {"model.safetensors": "a", "tokenizer_config.json": "b", "1_Pooling/config.json": "c"}
        self.assertEqual(student_data.files_identity(files), student_data.files_identity(dict(reversed(list(files.items())))))
        for changed in ({**files, "tokenizer_config.json": "x"}, {**files, "1_Pooling/config.json": "x"}, {**files, "extra": "d"},
                        {name: digest for name, digest in files.items() if name != "1_Pooling/config.json"}):
            self.assertNotEqual(student_data.files_identity(files), student_data.files_identity(changed))

    def test_differences_name_what_is_missing_added_or_changed(self):
        recorded = {"a": "1", "b": "2", "c": "3"}
        self.assertEqual(student_data.files_differences(recorded, dict(recorded)), [])
        self.assertEqual(student_data.files_differences(recorded, {"a": "1", "b": "9", "d": "4"}),
                         [("b", "other content"), ("c", "missing"), ("d", "not in the record")])


class Manifest(unittest.TestCase):
    DELIVERED = {"model.safetensors": "w", "tokenizer_config.json": "t", "1_Pooling/config.json": "p"}
    INPUTS = {"scan": "s", "queries/R": "r", "corpus": "c"}

    def test_the_manifest_names_the_choice_every_delivered_file_and_every_input(self):
        made = final_prepare.manifest_of(choice(), self.DELIVERED, self.INPUTS)
        self.assertEqual(made["choice"], {"recipe": "LK", "seed": 1, "run": "train/LK-s1", "recorded_at": "2026-12-06T00:00:00Z"})
        self.assertEqual(made["delivered"]["files"], self.DELIVERED)
        self.assertEqual(made["delivered"]["identity"], student_data.files_identity(self.DELIVERED))
        self.assertEqual(made["inputs"], self.INPUTS)

    def test_only_an_identical_manifest_is_a_resumed_run(self):
        first = final_prepare.manifest_of(choice(), self.DELIVERED, self.INPUTS)
        self.assertEqual(final_prepare.manifest_differences(first, final_prepare.manifest_of(choice(), dict(self.DELIVERED), dict(self.INPUTS))), [])
        cases = [(choice(recipe="K"), self.DELIVERED, self.INPUTS, ["choice: recipe"]),
                 (choice(seed=2, run="train/LK-s2"), self.DELIVERED, self.INPUTS, ["choice: run", "choice: seed"]),
                 (choice(recorded_at="2026-12-07T00:00:00Z"), self.DELIVERED, self.INPUTS, ["choice: recorded_at"]),
                 (choice(), {**self.DELIVERED, "tokenizer_config.json": "x"}, self.INPUTS, ["delivered: tokenizer_config.json: other content"]),
                 (choice(), {**self.DELIVERED, "1_Pooling/config.json": "x"}, self.INPUTS, ["delivered: 1_Pooling/config.json: other content"]),
                 (choice(), self.DELIVERED, {**self.INPUTS, "queries/R": "x"}, ["input: queries/R: other content"]),
                 (choice(), self.DELIVERED, {**self.INPUTS, "queries/S": "n"}, ["input: queries/S: not in the record"])]
        for chosen, delivered, inputs, expected in cases:
            self.assertEqual(final_prepare.manifest_differences(first, final_prepare.manifest_of(chosen, delivered, inputs)), expected)


class OnDisk(unittest.TestCase):
    """The delivered directory and the gate on files, in a temporary private directory."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.student = os.path.join(self.temporary.name, "student")
        os.makedirs(os.path.join(self.student, "train", "LK-s1", "model", "1_Pooling"), mode=0o700)
        os.chmod(self.student, 0o700)
        self.run = os.path.join(self.student, "train", "LK-s1")
        self.stock = os.path.join(self.temporary.name, "stock")
        os.makedirs(self.stock)
        self.write(os.path.join(self.stock, "tokenizer_config.json"), json.dumps({"model_max_length": 10 ** 30, "pad_token": "<pad>"}))
        self.write(os.path.join(self.run, "model", "tokenizer_config.json"), json.dumps({"model_max_length": 2048, "pad_token": "<pad>"}))
        self.write(os.path.join(self.run, "model", "model.safetensors"), "weights")
        self.write(os.path.join(self.run, "model", "1_Pooling", "config.json"), "{}")
        self.query_table = os.path.join(self.temporary.name, "R.jsonl")
        self.write(self.query_table, "{}\n")

    def tearDown(self):
        self.temporary.cleanup()

    @staticmethod
    def write(path, text):
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text)

    def quiet(self, function, arguments):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            function(arguments)
        return out.getvalue()

    def deliver(self):
        self.quiet(student_deliver.make, argparse.Namespace(student_dir=self.student, run="train/LK-s1", stock_dir=self.stock))
        return store.read_json(os.path.join(self.run, "delivered.json"))

    def gate(self):
        return self.quiet(final_prepare.manifest, argparse.Namespace(student_dir=self.student, input=["queries/R=" + self.query_table]))

    def record_choice(self, identity):
        store.write_json(os.path.join(self.student, "choice.json"), choice(identity=identity))

    def test_the_delivered_directory_is_the_model_with_the_stock_limit_and_every_file_recorded(self):
        record = self.deliver()
        self.assertEqual(sorted(record["files"]), ["1_Pooling/config.json", "model.safetensors", "tokenizer_config.json"])
        self.assertEqual(record["changed"], {"tokenizer_config.json": {"model_max_length": [2048, 10 ** 30]}})
        delivered = store.read_json(os.path.join(self.run, "delivered", "tokenizer_config.json"))
        self.assertEqual(delivered, {"model_max_length": 10 ** 30, "pad_token": "<pad>"})
        self.assertEqual(store.read_json(os.path.join(self.run, "model", "tokenizer_config.json"))["model_max_length"], 2048)
        self.assertEqual(student_deliver.delivered_record(self.run)[1], [])
        with self.assertRaises(SystemExit):
            self.deliver()

    def test_a_changed_tokenizer_file_is_found_though_no_weight_changed(self):
        self.deliver()
        self.write(os.path.join(self.run, "delivered", "1_Pooling", "config.json"), '{"pooling_mode": "other"}')
        self.assertEqual(student_deliver.delivered_record(self.run)[1], [("1_Pooling/config.json", "other content")])

    def test_the_gate_refuses_without_a_choice_and_when_none_was_chosen(self):
        self.deliver()
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertEqual(str(refusal.exception), final_prepare.NO_CHOICE)
        store.write_json(os.path.join(self.student, "choice.json"), {"recorded_at": "t", "chosen": None})
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertEqual(str(refusal.exception), final_prepare.NO_CHOICE)

    def test_the_gate_writes_a_manifest_once_and_goes_on_only_with_the_identical_run(self):
        record = self.deliver()
        self.record_choice(record["identity"])
        self.assertFalse(json.loads(self.gate())["resumed"])
        written = store.read_json(os.path.join(self.student, "final", "manifest.json"))["manifest"]
        self.assertEqual(sorted(written["delivered"]["files"]), sorted(record["files"]))
        self.assertTrue(json.loads(self.gate())["resumed"])
        self.write(self.query_table, "{}\n{}\n")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("input: queries/R: other content", str(refusal.exception))

    def test_the_gate_refuses_a_delivered_directory_that_changed_or_that_the_choice_did_not_record(self):
        record = self.deliver()
        self.record_choice("another identity")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("not the one the choice recorded", str(refusal.exception))
        self.record_choice(record["identity"])
        self.write(os.path.join(self.run, "delivered", "tokenizer_config.json"), "{}")
        with self.assertRaises(SystemExit) as refusal:
            self.gate()
        self.assertIn("not as it was recorded", str(refusal.exception))


if __name__ == "__main__":
    unittest.main()

"""Tests of the student unit's serving check (A10). No server and no model is started, no GPU is asked and no network
is used: the texts are taken from a repository made here, the weights directory from a fabricated delivered
directory, and the harness's encoder, the launcher's processes, nvidia-smi and the server's answers are stand-ins.
Where the launcher with unit U2's correction is at hand, its own checks are run on what the script writes.
Run: cd scripts && python3 -m unittest discover -s embedding-benchmark -p 'test_student_serving.py'"""

import argparse
import contextlib
import hashlib
import importlib.util
import io
import json
import math
import os
import pathlib
import random
import signal
import stat
import subprocess
import sys
import tempfile
import time
import types
import unittest
from unittest import mock

import benchmark_eval
import store
import student_data
import student_serving

HERE = os.path.dirname(os.path.abspath(__file__))
# Where a launcher is looked for: this repository's own, then the campaign's line on the host of the check.
LAUNCHER_DIRECTORIES = (os.path.normpath(os.path.join(HERE, "..", "..", "nix", "pkg", "chronicle")),
                        "/home/pavel/work/flakes/ponygirls/.worktrees/wt-ponygirls-embedding-models/nix/pkg/chronicle")
# The script that made the 303 texts of unit U2's record, kept with the record's evidence on the host of the check.
RECORD_SCRIPT = "/mnt/jade-locust/pshirshov/ponygirls-embedding-models/u2-vllm-0.34.0/fix/scripts/20261205-140000-u2-fix-texts.py"


def loaded(path, name):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def corrected_launcher():
    """(the launcher, its middleware, their directory) of the first directory that holds the launcher with unit U2's
    correction: the one that declares the one width of a manifest of the native dimensions that are not sent. An
    earlier launcher declares nothing for such a manifest. (None, None, None) where no such launcher is: the cases
    that ask the launcher are skipped there."""
    for directory in LAUNCHER_DIRECTORIES:
        path = os.path.join(directory, "model-runtime.py")
        if os.path.isfile(path):
            module = loaded(path, "model_runtime")
            if hasattr(module, "dimension_settings") and module.dimension_settings({"dimensions": 768, "sendDimensions": False, "details": {"nativeDimensions": 768}})[0]:
                return module, loaded(os.path.join(directory, "embedding_manifest.py"), "embedding_manifest"), directory
    return None, None, None


LAUNCHER, MANIFESTS, LAUNCHER_DIRECTORY = corrected_launcher()
NO_LAUNCHER = "needs the launcher with unit U2's correction (nix/pkg/chronicle/model-runtime.py of the campaign's line)"


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def run(command, **members):
    """Runs one command of the script and returns what it printed."""
    with contextlib.redirect_stdout(io.StringIO()) as out:
        command(argparse.Namespace(**members))
    return out.getvalue()


def git_in(directory, *arguments):
    """One git command in a test's repository, with nothing of the user's or the host's configuration."""
    environment = {**os.environ, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_SYSTEM": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}
    command = ["git", "-C", directory, "-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false", *arguments]
    return subprocess.run(command, check=True, capture_output=True, text=True, env=environment).stdout.strip()


def paragraph(kind, number, length):
    """A paragraph of exactly `length` characters on one line, with a first sentence."""
    head = "Paragraph %d of the %s kind has a first sentence. " % (number, kind)
    body = "It goes on with further words to reach its length. "
    return (head + body * (length // len(body) + 1))[:length - 1] + "x"


# The candidates the repository of the tests holds, by the record's classes. The first class has more than the 60 a
# class gives; the bounds of every class are among them.
CANDIDATES = [
    ["short paragraph %03d" % number for number in range(70)]
    + ["twelve chars", "b" * 79, "Überschrift mit Umlauten, 日本語 und Ελληνικά", "first line of a paragraph\nits second line"],
    ["c" * 80, "d" * 299] + [paragraph("second", number, 150) for number in range(5)],
    ["e" * 300, "f" * 999] + [paragraph("third", number, 400) for number in range(8)],
    ["g" * 1000, "h" * 2999, paragraph("fourth", 0, 1500)],
    ["i" * 3000, "j" * 8000, paragraph("fifth", 0, 3600)],
]
# What is in the files and is no candidate: too long, too short, without a letter, and a sentence of the record.
NO_CANDIDATES = ["k" * 8001, "eleven char", "1234567890 12345", student_serving.RECORD_SENTENCES[0]]
# The long files: (path, characters). Six are taken; the third of three files of one length is the seventh. The last
# has more bytes than all but two and too few characters.
LONG_FILES = [("long/a.md", 30000), ("long/b.md", 26000), ("long/c.md", 24000), ("long/d.md", 23999), ("long/e.md", 20000), ("long/f.md", 20000), ("long/g.md", 20000)]
BYTES_NOT_CHARACTERS = ("long/h.md", "é" * 12000)


def long_file(path, characters):
    """One paragraph (no blank line) of exactly `characters` characters that names its file."""
    line = "a line of the long file %s\n" % path
    return (line * (characters // len(line) + 1))[:characters - 1] + "x"


def repository_files():
    """{path: text} of the first commit of the tests' repository."""
    first, second, third, fourth, fifth = CANDIDATES
    files = {
        # Blank lines of spaces and tabs separate too; a paragraph is stripped; a text that is there twice counts once.
        "README.md": "\n\n".join(first[:40]) + "\n \t\n" + "  " + first[70] + "  \n\n" + first[0] + "\n\n" + "\n\n".join(NO_CANDIDATES[1:]) + "\n",
        "docs/guide.md": "\n\n".join(first[40:70] + first[71:] + second + [first[1]]) + "\n",
        "docs/classes.md": "\n\n".join(third + fourth) + "\n",
        "big.md": "\n\n".join(fifth[:1] + fifth[2:]) + "\n",
        "bounds.md": fifth[1] + "\n\n" + NO_CANDIDATES[0] + "\n",
        # Not of the list: a draft, and a file that is no Markdown.
        "docs/drafts/draft.md": "a paragraph of a draft that is no text of the list\n\n" + paragraph("draft", 0, 400) + "\n",
        "notes.txt": "a paragraph of a file that is no Markdown file\n",
        BYTES_NOT_CHARACTERS[0]: BYTES_NOT_CHARACTERS[1],
    }
    files.update({path: long_file(path, characters) for path, characters in LONG_FILES})
    return files


def by_digest(texts):
    return sorted(texts, key=lambda text: sha256(text.encode()))


def expected_record():
    """The record's list of the tests' repository, stated without the script: each class by digest, its first 60."""
    return [text for members in CANDIDATES for text in by_digest(members)[:60]] + student_serving.RECORD_SENTENCES


def expected_placeholder(text, placeholder):
    """Where the placeholder goes in a one-line text of the tests' repository."""
    return text.replace(". ", ". %s " % placeholder, 1) if ". " in text else text + " " + placeholder


class Texts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.repository = os.path.join(cls.temporary.name, "repository")
        os.mkdir(cls.repository)
        git_in(cls.repository, "init", "--quiet")
        for path, text in repository_files().items():
            os.makedirs(os.path.dirname(os.path.join(cls.repository, path)), exist_ok=True)
            with open(os.path.join(cls.repository, path), "w", encoding="utf-8", newline="") as handle:
                handle.write(text)
        git_in(cls.repository, "add", "--all")
        git_in(cls.repository, "commit", "--quiet", "-m", "first")
        cls.commit = git_in(cls.repository, "rev-parse", "HEAD")
        # A later commit and a change of the work tree: the list of the first commit holds neither.
        with open(os.path.join(cls.repository, "README.md"), "a", encoding="utf-8") as handle:
            handle.write("\na paragraph of the second commit\n")
        git_in(cls.repository, "commit", "--quiet", "--all", "-m", "second")
        cls.later = git_in(cls.repository, "rev-parse", "HEAD")
        with open(os.path.join(cls.repository, "README.md"), "a", encoding="utf-8") as handle:
            handle.write("\na paragraph of the work tree alone\n")

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def make(self, commit, tokenizer_dir="none"):
        """Runs `texts` and returns (what it printed, the file it wrote)."""
        out = os.path.join(self.temporary.name, "texts-%s-%s.json" % (commit[:8], self.id().rsplit(".", 1)[1]))
        printed = run(student_serving.texts, repository=self.repository, commit=commit, tokenizer_dir=tokenizer_dir, out=out)
        return printed, store.read_json(out)

    def of_kind(self, document, kind):
        return [entry["text"] for entry in document["texts"] if entry["kind"] == kind]

    def test_the_303_are_the_record_s_rule_each_class_by_digest_its_first_sixty_then_the_three_sentences(self):
        _, document = self.make(self.commit)
        self.assertEqual(self.of_kind(document, "303"), expected_record())
        self.assertEqual(document["sha256OfThe303"], sha256(json.dumps(expected_record(), ensure_ascii=False).encode()))
        self.assertEqual([(entry["candidates"], entry["taken"]) for entry in document["classes"]], [(74, 60), (7, 7), (10, 10), (3, 3), (3, 3)])
        self.assertEqual((document["commit"], document["files"]), (self.commit, 13))

    def test_a_draft_a_file_that_is_no_markdown_and_what_is_no_candidate_are_not_in_the_list(self):
        _, document = self.make(self.commit)
        texts = [entry["text"] for entry in document["texts"]]
        self.assertFalse(any("draft" in text or "no Markdown" in text for text in texts))
        self.assertFalse(any(text in texts for text in NO_CANDIDATES[:3]))
        self.assertEqual(texts.count(student_serving.RECORD_SENTENCES[0]), 1)
        self.assertEqual(len(set(texts)), len(texts))

    def test_the_list_is_of_the_commit_not_of_a_later_one_or_of_the_work_tree(self):
        _, first = self.make(self.commit)
        _, later = self.make(self.later)
        # The later commit has one candidate more in the first class; the work tree's paragraph is in neither.
        self.assertEqual((first["classes"][0]["candidates"], later["classes"][0]["candidates"]), (74, 75))
        self.assertNotIn("a paragraph of the second commit", self.of_kind(first, "303"))
        self.assertFalse(any("work tree alone" in entry["text"] for document in (first, later) for entry in document["texts"]))

    @unittest.skipUnless(os.path.isfile(RECORD_SCRIPT), "needs the script of unit U2's record (on the host of its evidence)")
    def test_the_303_are_the_list_and_the_digest_the_record_s_own_script_gives(self):
        theirs = os.path.join(self.temporary.name, "record.json")
        subprocess.run([sys.executable, RECORD_SCRIPT, self.repository, self.commit, theirs], check=True, capture_output=True)
        record = store.read_json(theirs)
        _, document = self.make(self.commit)
        self.assertEqual(self.of_kind(document, "303"), record["texts"])
        self.assertEqual(document["sha256OfThe303"], record["sha256OfTheList"])
        self.assertEqual((document["files"], document["classes"]), (record["files"], record["classes"]))

    def test_the_long_texts_are_the_six_longest_files_by_characters_each_cut_to_24000(self):
        _, document = self.make(self.commit)
        files = repository_files()
        self.assertEqual(self.of_kind(document, "long"), [files[path][:24000] for path, _ in LONG_FILES[:6]])
        self.assertEqual([len(text) for text in self.of_kind(document, "long")], [24000, 24000, 24000, 23999, 20000, 20000])
        self.assertEqual(document["counts"], {"303": 86, "long": 6, "placeholder": 6})

    def test_the_placeholder_texts_are_the_first_six_of_the_third_class_with_the_three_strings_in_turn(self):
        _, document = self.make(self.commit)
        strings = ["<|image|>", "<|audio|>", "<|video|>"] * 2
        self.assertEqual(self.of_kind(document, "placeholder"), [expected_placeholder(text, string) for text, string in zip(by_digest(CANDIDATES[2])[:6], strings)])
        self.assertEqual([entry["kind"] for entry in document["texts"]], ["303"] * 86 + ["long"] * 6 + ["placeholder"] * 6)

    def test_a_placeholder_goes_after_the_first_sentence_or_else_after_the_first_line(self):
        cases = [("One. Two. Three.", "One. <|image|> Two. Three."), ("Is it? Yes.", "Is it? <|image|> Yes."), ("Version 1.2 is out. Next", "Version 1.2 is out. <|image|> Next"),
                 ("It ends a line.\nNext line", "It ends a line. <|image|>\nNext line"), ("no end here\nsecond line. third", "no end here\nsecond line. <|image|> third"),
                 ("a heading\nno end at all", "a heading <|image|>\nno end at all"), ("one line without an end", "one line without an end <|image|>")]
        for text, expected in cases:
            self.assertEqual(student_serving.with_placeholder(text, "<|image|>"), expected)

    def test_without_a_tokenizer_no_text_has_a_token_count_and_nothing_of_a_text_is_printed(self):
        printed, document = self.make(self.commit)
        self.assertFalse(any("tokens" in entry for entry in document["texts"]))
        self.assertIsNone(document["tokenizer"])
        self.assertEqual(json.loads(printed), {name: value for name, value in document.items() if name != "texts"})
        self.assertFalse(any(entry["text"] in printed or json.dumps(entry["text"])[1:-1] in printed for entry in document["texts"]))
        self.assertIn(document["sha256OfThe303"], printed)

    def test_with_a_tokenizer_every_text_has_its_tokens_under_the_document_prefix_and_the_counts_say_how_many_exceed_2048(self):
        asked = []

        def tokenizer(text, add_special_tokens):
            asked.append((text, add_special_tokens))
            return {"input_ids": list(range(len(text) // 4))}

        transformers = types.SimpleNamespace(AutoTokenizer=types.SimpleNamespace(from_pretrained=lambda directory, local_files_only: tokenizer if local_files_only else None))
        with mock.patch.dict(sys.modules, {"transformers": transformers}):
            _, document = self.make(self.commit, tokenizer_dir="/a/tokenizer")
        prefix = "title: none | text: "
        self.assertEqual([entry["tokens"] for entry in document["texts"]], [(len(prefix) + len(entry["text"])) // 4 for entry in document["texts"]])
        self.assertEqual(asked[0], (prefix + document["texts"][0]["text"], True))
        self.assertEqual(document["counts"]["moreThan2048Tokens"], {"303": 0, "long": 6, "placeholder": 0})
        self.assertEqual(document["counts"]["moreThan8192Tokens"], {"303": 0, "long": 0, "placeholder": 0})
        longest = max(len(text) for text in self.of_kind(document, "placeholder"))
        self.assertEqual(document["counts"]["mostTokens"], {"303": 2005, "long": 6005, "placeholder": (len(prefix) + longest) // 4})
        self.assertEqual((document["tokenizer"], document["placeholders"]), ("/a/tokenizer", {"<|image|>": 2, "<|audio|>": 2, "<|video|>": 2}))

    def test_the_record_s_commit_with_another_digest_than_the_record_s_is_refused_and_nothing_is_written(self):
        out = os.path.join(self.temporary.name, "refused.json")
        with mock.patch.object(student_serving, "RECORD_COMMIT", self.commit):
            with self.assertRaises(SystemExit) as refusal:
                run(student_serving.texts, repository=self.repository, commit=self.commit, tokenizer_dir="none", out=out)
            self.assertIn(student_serving.RECORD_SHA256, str(refusal.exception))
            self.assertFalse(os.path.exists(out))
            digest = sha256(json.dumps(expected_record(), ensure_ascii=False).encode())
            with mock.patch.object(student_serving, "RECORD_SHA256", digest):
                printed = run(student_serving.texts, repository=self.repository, commit=self.commit, tokenizer_dir="none", out=out)
        self.assertEqual(json.loads(printed)["sha256OfThe303"], digest)
        self.assertTrue(os.path.exists(out))

    def test_the_record_s_commit_and_digest_are_those_of_unit_u2_s_record(self):
        self.assertEqual(student_serving.RECORD_COMMIT, "ec328fbf316038fd062bbdf617b27ffa556ca1e0")
        self.assertEqual(student_serving.RECORD_SHA256, "07a597e14e11fb1ecd72ce4770cc072291f9fdb7d50dc6e5dcce00cd5fae59eb")

    def test_a_commit_that_is_no_full_hash_or_is_not_in_the_repository_is_refused(self):
        for commit in ("HEAD", self.commit[:12], self.commit.upper(), "0" * 40):
            with self.assertRaises(SystemExit):
                run(student_serving.texts, repository=self.repository, commit=commit, tokenizer_dir="none", out=os.path.join(self.temporary.name, "never.json"))
        self.assertFalse(os.path.exists(os.path.join(self.temporary.name, "never.json")))

    def test_a_list_whose_entries_do_not_have_its_digest_is_refused(self):
        _, document = self.make(self.commit)
        path = os.path.join(self.temporary.name, "changed.json")
        store.write_json(path, document)
        entries, digest = student_serving.read_list(path)
        self.assertEqual((len(entries), digest), (98, document["sha256OfTheList"]))
        document["texts"][3]["text"] += "."
        store.write_json(path, document)
        with self.assertRaises(SystemExit):
            student_serving.read_list(path)


def good_spec():
    return {"repository": "local/b3-serving-check", "revision": "0123456789abcdef0123456789abcdef01234567",
            "files": {"config.json": "a" * 64, "tokenizer_config.json": "b" * 64, "tokenizer.json": "c" * 64, "model.safetensors": "d" * 64, "1_Pooling/config.json": "e" * 64}}


def changed(spec, **members):
    return {**spec, **members}


def with_files(spec, remove=(), **add):
    return {**spec, "files": {**{name: checksum for name, checksum in spec["files"].items() if name not in remove}, **add}}


# (what is wrong with it, the list): every one is a list the launcher's validate_spec refuses.
REFUSED_SPECS = [
    ("a member too many", changed(good_spec(), note="x")),
    ("no repository", {name: value for name, value in good_spec().items() if name != "repository"}),
    ("a revision of 39 digits", changed(good_spec(), revision="0" * 39)),
    ("a revision in capitals", changed(good_spec(), revision="A" * 40)),
    ("no tokenizer configuration", with_files(good_spec(), remove=("tokenizer_config.json",))),
    ("no model configuration", with_files(good_spec(), remove=("config.json",))),
    ("no tokenizer data", with_files(good_spec(), remove=("tokenizer.json",))),
    ("no weights", with_files(good_spec(), remove=("model.safetensors",))),
    ("a path above", with_files(good_spec(), **{"../outside": "f" * 64})),
    ("an absolute path", with_files(good_spec(), **{"/absolute/path": "f" * 64})),
    ("a path not written as it is read", with_files(good_spec(), **{"a//b": "f" * 64})),
    ("the marker's name", with_files(good_spec(), **{".complete.json": "f" * 64})),
    ("a checksum in capitals", with_files(good_spec(), **{"README.md": "F" * 64})),
    ("a short checksum", with_files(good_spec(), **{"README.md": "f" * 63})),
    ("a shard without its index", with_files(good_spec(), **{"model-00001-of-00002.safetensors": "f" * 64})),
]
TAKEN_SPECS = [
    ("the list of a delivered directory", good_spec()),
    ("shards with their index", with_files(good_spec(), **{"model-00001-of-00002.safetensors": "f" * 64, "model.safetensors.index.json": "f" * 64})),
    ("a tokenizer model and weights of another ending",
     with_files(good_spec(), remove=("tokenizer.json", "model.safetensors"), **{"tokenizer.model": "f" * 64, "pytorch_model.bin": "f" * 64})),
]


DELIVERED = {"config.json": b'{"model_type": "test"}', "tokenizer_config.json": b'{"model_max_length": 1e30}', "tokenizer.json": b'{"version": "1.0"}',
             "model.safetensors": b"synthetic weights " * 5000, "modules.json": b"[]", "1_Pooling/config.json": b'{"embedding_dimension": 768, "pooling_mode": "mean"}',
             "2_Normalize/config.json": b"{}", "README.md": b"# a model\n"}


def fabricated_delivered(root):
    """A fabricated delivered directory under `root` with its record, as student_deliver.py writes them: (the
    directory, the record's path, the record's identity)."""
    delivered = os.path.join(root, "run", "delivered")
    for path, data in DELIVERED.items():
        os.makedirs(os.path.dirname(os.path.join(delivered, path)), exist_ok=True)
        with open(os.path.join(delivered, path), "wb") as handle:
            handle.write(data)
    files = {path: {"sha256": sha256(data), "bytes": len(data)} for path, data in sorted(DELIVERED.items())}
    identity = student_data.files_identity({path: entry["sha256"] for path, entry in files.items()})
    store.write_json(os.path.join(root, "run", "delivered.json"), {"run": "train/LK-s1", "files": files, "identity": identity})
    return delivered, os.path.join(root, "run", "delivered.json"), identity


class Provision(unittest.TestCase):
    """A fabricated delivered directory with its record."""

    CONTENTS = DELIVERED

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.delivered, self.record, self.identity = fabricated_delivered(self.temporary.name)
        self.root = os.path.join(self.temporary.name, "weights")
        self.out = os.path.join(self.temporary.name, "spec.json")
        self.expected = {"repository": "local/b3-serving-check", "revision": sha256(self.identity.encode())[:40],
                         "files": {path: sha256(data) for path, data in self.CONTENTS.items()}}
        self.name = sha256(json.dumps(self.expected, sort_keys=True, separators=(",", ":")).encode())

    def make(self):
        return json.loads(run(student_serving.provision, delivered=self.delivered, record=self.record, weights_root=self.root, out=self.out))

    def below(self, directory):
        return sorted(os.path.relpath(os.path.join(root, name), directory) for root, _, names in os.walk(directory) for name in names)

    def contents(self, directory):
        found = {}
        for path in self.below(directory):
            with open(os.path.join(directory, path), "rb") as handle:
                found[path] = handle.read()
        return found

    def test_the_list_has_exactly_three_members_and_an_identity_made_for_the_check(self):
        summary = self.make()
        self.assertEqual(store.read_json(self.out), self.expected)
        self.assertEqual((summary["identity"], summary["directory"]), (self.name, os.path.join(self.root, self.name)))
        self.assertEqual((summary["files"], summary["bytes"], summary["copiedNow"]), (8, sum(map(len, self.CONTENTS.values())), True))
        about = store.read_json(os.path.join(self.temporary.name, "spec.about.json"))
        self.assertEqual(about, summary)
        self.assertIn("made for the serving check", about["madeForTheCheck"])
        self.assertIn("no repository of a hub and no commit", about["madeForTheCheck"])
        self.assertEqual((about["repository"], about["revision"], about["deliveredIdentity"]), ("local/b3-serving-check", self.expected["revision"], self.identity))

    def test_the_directory_holds_copies_of_the_files_and_the_marker_and_nothing_else(self):
        directory = self.make()["directory"]
        found = self.contents(directory)
        self.assertEqual({path: data for path, data in found.items() if path != ".complete.json"}, self.CONTENTS)
        self.assertEqual(json.loads(found[".complete.json"]), self.expected)
        self.assertFalse(any(os.path.islink(os.path.join(directory, path)) for path in found))
        self.assertEqual(os.listdir(self.root), [self.name])
        self.assertEqual(student_serving.artifact_differences(directory, self.expected), [])

    @unittest.skipUnless(LAUNCHER, NO_LAUNCHER)
    def test_the_launcher_s_own_verify_takes_the_directory_under_its_own_name_for_the_list(self):
        directory = self.make()["directory"]
        spec = store.read_json(self.out)
        self.assertEqual(LAUNCHER.identity(spec), os.path.basename(directory))
        LAUNCHER.validate_spec(spec)
        LAUNCHER.verify(pathlib.Path(directory), spec)
        # The launcher's own provision finds the directory complete and fetches nothing.
        self.assertEqual(str(LAUNCHER.provision(pathlib.Path(self.root), spec, lambda name: self.fail("the launcher fetched %s" % name))), directory)

    def test_a_file_changed_after_its_record_is_refused_and_nothing_is_left_under_the_root(self):
        with open(os.path.join(self.delivered, "1_Pooling", "config.json"), "wb") as handle:
            handle.write(b'{"embedding_dimension": 768, "pooling_mode": "lasttoken"}')
        with self.assertRaises(SystemExit) as refusal:
            self.make()
        # Refused where the file is copied, by the SHA-256 of the bytes that were read, and not only on reading back.
        self.assertIn("1_Pooling/config.json of the delivered directory is not the file its record lists", str(refusal.exception))
        self.assertEqual(os.listdir(self.root), [])
        self.assertFalse(os.path.exists(self.out))

    def test_a_copy_that_does_not_read_back_as_the_record_s_files_is_refused_and_removed(self):
        def lost(source, target):
            """A copy whose bytes are not there on reading back, as the scratch file system can show a file."""
            open(target, "wb").close()
            with open(source, "rb") as handle:
                return sha256(handle.read())

        with mock.patch.object(student_serving, "copied", lost), self.assertRaises(SystemExit) as refusal:
            self.make()
        self.assertIn("does not read back", str(refusal.exception))
        self.assertEqual((os.listdir(self.root), os.path.exists(self.out)), ([], False))

    def test_a_delivered_directory_with_a_file_too_many_a_file_missing_or_a_link_is_refused_before_anything_is_copied(self):
        def one_more(delivered):
            with open(os.path.join(delivered, "extra.bin"), "wb") as handle:
                handle.write(b"x")

        def one_less(delivered):
            os.remove(os.path.join(delivered, "README.md"))

        def a_link(delivered):
            os.remove(os.path.join(delivered, "README.md"))
            os.symlink(os.path.join(delivered, "modules.json"), os.path.join(delivered, "README.md"))

        for number, damage in enumerate((one_more, one_less, a_link)):
            delivered, record, _ = fabricated_delivered(os.path.join(self.temporary.name, "case-%d" % number))
            damage(delivered)
            with self.assertRaises(SystemExit) as refusal:
                run(student_serving.provision, delivered=delivered, record=record, weights_root=self.root, out=self.out)
            self.assertIn("does not hold the record's files and nothing else", str(refusal.exception))
            self.assertFalse(os.path.exists(self.root) or os.path.exists(self.out))

    def test_a_record_whose_identity_is_not_that_of_its_files_is_refused(self):
        record = store.read_json(self.record)
        record["identity"] = "0" * 64
        store.write_json(self.record, record)
        with self.assertRaises(SystemExit):
            self.make()
        self.assertFalse(os.path.exists(self.root))

    def test_a_record_the_launcher_would_not_take_is_refused_before_anything_is_copied(self):
        os.remove(os.path.join(self.delivered, "tokenizer.json"))
        record = store.read_json(self.record)
        del record["files"]["tokenizer.json"]
        record["identity"] = student_data.files_identity({path: entry["sha256"] for path, entry in record["files"].items()})
        store.write_json(self.record, record)
        with self.assertRaises(SystemExit) as refusal:
            self.make()
        self.assertIn("tokenizer data", str(refusal.exception))
        self.assertFalse(os.path.exists(self.root))

    def test_a_directory_that_is_there_and_identical_is_taken_and_not_copied_again(self):
        first = self.make()
        before = {path: os.stat(os.path.join(first["directory"], path)).st_mtime_ns for path in self.below(first["directory"])}
        second = self.make()
        self.assertEqual((second["copiedNow"], second["directory"], second["identity"]), (False, first["directory"], first["identity"]))
        self.assertEqual({path: os.stat(os.path.join(first["directory"], path)).st_mtime_ns for path in self.below(first["directory"])}, before)

    def test_a_directory_that_is_there_and_differs_is_refused_and_left_as_it_is(self):
        directory = self.make()["directory"]

        def changed_file():
            with open(os.path.join(directory, "config.json"), "wb") as handle:
                handle.write(b"{}")

        def file_too_many():
            with open(os.path.join(directory, "extra.json"), "wb") as handle:
                handle.write(b"{}")

        def other_marker():
            store.write_json(os.path.join(directory, ".complete.json"), {**self.expected, "revision": "0" * 40})

        for damage in (changed_file, file_too_many, other_marker):
            damage()
            found = self.contents(directory)
            with self.assertRaises(SystemExit) as refusal:
                self.make()
            self.assertIn("is there and is not", str(refusal.exception))
            self.assertEqual(self.contents(directory), found)
            self.assertEqual(os.listdir(self.root), [self.name])

    def damages(self, directory):
        """(what was done to a provisioned directory, whether the launcher still serves it)."""
        def write(path, data):
            with open(os.path.join(directory, path), "wb") as handle:
                handle.write(data)

        def linked():
            os.rename(os.path.join(directory, "README.md"), os.path.join(self.temporary.name, "README.md"))
            os.symlink(os.path.join(self.temporary.name, "README.md"), os.path.join(directory, "README.md"))

        return [("nothing", lambda: None, True), ("an empty directory more", lambda: os.mkdir(os.path.join(directory, "empty")), True),
                ("a file of other content", lambda: write("2_Normalize/config.json", b"[]"), False), ("a file too many", lambda: write("1_Pooling/extra", b""), False),
                ("a file missing", lambda: os.remove(os.path.join(directory, "modules.json")), False), ("a link for a file", linked, False),
                ("a marker of another list", lambda: write(".complete.json", json.dumps({**self.expected, "repository": "other/name"}).encode()), False),
                ("a marker that is no JSON", lambda: write(".complete.json", b"{"), False), ("no marker", lambda: os.remove(os.path.join(directory, ".complete.json")), False)]

    def test_what_differs_from_the_launcher_s_requirements_is_found(self):
        for number in range(len(self.damages(""))):
            root = os.path.join(self.temporary.name, "weights-%d" % number)
            directory, _ = student_serving.provisioned(self.delivered, self.expected, root)
            said, damage, served = self.damages(directory)[number]
            damage()
            self.assertEqual(student_serving.artifact_differences(directory, self.expected) == [], served, said)
            if LAUNCHER:
                try:
                    LAUNCHER.verify(pathlib.Path(directory), self.expected)
                    verified = True
                except (LAUNCHER.ModelError, OSError, ValueError):
                    verified = False
                self.assertEqual(verified, served, said)
        self.assertEqual(student_serving.artifact_differences(os.path.join(self.temporary.name, "weights-none"), self.expected), [("", "a link or no directory")])

    def test_a_weight_index_must_name_shards_of_the_list(self):
        directory = os.path.join(self.temporary.name, "sharded")
        os.mkdir(directory)
        contents = {"config.json": b"{}", "tokenizer_config.json": b"{}", "tokenizer.json": b"{}", "model-00001-of-00001.safetensors": b"weights",
                    "model.safetensors.index.json": json.dumps({"weight_map": {"layer": "model-00001-of-00001.safetensors"}}).encode()}
        other = {**contents, "model.safetensors.index.json": json.dumps({"weight_map": {"layer": "model-00001-of-00002.safetensors"}}).encode()}
        for case, served in ((contents, True), (other, False)):
            spec = {"repository": "local/b3-serving-check", "revision": "0" * 40, "files": {path: sha256(data) for path, data in case.items()}}
            for path, data in {**case, ".complete.json": json.dumps(spec).encode()}.items():
                with open(os.path.join(directory, path), "wb") as handle:
                    handle.write(data)
            self.assertIsNone(student_serving.spec_refusal(spec))
            self.assertEqual(student_serving.artifact_differences(directory, spec) == [], served)
            if LAUNCHER:
                self.assertEqual(self.launcher_takes(lambda: LAUNCHER.verify(pathlib.Path(directory), spec)), served)

    def launcher_takes(self, check):
        try:
            check()
            return True
        except LAUNCHER.ModelError:
            return False

    def test_a_list_the_launcher_refuses_is_refused_and_one_it_takes_is_taken(self):
        for said, spec in REFUSED_SPECS:
            self.assertIsInstance(student_serving.spec_refusal(spec), str, said)
        for said, spec in TAKEN_SPECS:
            self.assertIsNone(student_serving.spec_refusal(spec), said)

    @unittest.skipUnless(LAUNCHER, NO_LAUNCHER)
    def test_the_launcher_s_own_validation_refuses_and_takes_the_same_lists(self):
        for said, spec in REFUSED_SPECS:
            self.assertFalse(self.launcher_takes(lambda: LAUNCHER.validate_spec(spec)), said)
        for said, spec in TAKEN_SPECS:
            self.assertTrue(self.launcher_takes(lambda: LAUNCHER.validate_spec(spec)), said)

    def test_the_identity_of_a_list_is_the_sha256_of_its_compact_json_with_sorted_keys(self):
        spec = {"revision": "0" * 40, "files": {"b": "2", "a": "1"}, "repository": "x/y"}
        text = '{"files":{"a":"1","b":"2"},"repository":"x/y","revision":"0000000000000000000000000000000000000000"}'
        self.assertEqual(student_serving.spec_identity(spec), sha256(text.encode()))


def nvidia(rows):
    return "".join("%d, %s, %d\n" % row for row in rows)


class Start(unittest.TestCase):
    """What a start is given: the manifest, vLLM's configuration, the launcher's configuration, the environment, the
    requests."""

    SPEC = {"repository": "local/b3-serving-check", "revision": "0123456789abcdef0123456789abcdef01234567",
            "files": {"config.json": sha256(b"{}"), "tokenizer_config.json": sha256(b"{}"), "tokenizer.json": sha256(b"{}"), "model.safetensors": sha256(b"weights")}}

    def test_the_manifest_of_768_is_the_deployed_shape_the_native_dimensions_not_sent(self):
        document = student_serving.manifest_document(self.SPEC, 768)
        self.assertEqual((document["dimensions"], document["sendDimensions"], document["details"]["nativeDimensions"]), (768, False, 768))
        self.assertEqual((document["format"], document["normalization"], document["model"]), ("embedding-manifest-v1", "cosine", "local/b3-serving-check"))
        self.assertEqual((document["queryPrefix"], document["documentPrefix"]), ("task: search result | query: ", "title: none | text: "))
        self.assertEqual(document["details"]["weights"], student_serving.spec_identity(self.SPEC))
        self.assertEqual(document["revision"], self.SPEC["revision"] + ":bfloat16:text-only:8192:mean:768:serving-check")
        self.assertEqual(sorted(document), sorted(["format", "model", "revision", "dimensions", "sendDimensions", "queryPrefix", "documentPrefix", "normalization", "details"]))

    def test_a_manifest_below_the_native_width_states_the_width_as_its_dimensions_sent_under_the_native_768(self):
        for width in (256, 128):
            document = student_serving.manifest_document(self.SPEC, width)
            self.assertEqual((document["dimensions"], document["sendDimensions"]), (width, True))
            self.assertEqual((document["details"]["nativeDimensions"], document["details"]["matryoshka"]), (768, [768, 512, 256, 128]))
            self.assertEqual({name: value for name, value in document.items() if name not in ("dimensions", "sendDimensions")},
                             {name: value for name, value in student_serving.manifest_document(self.SPEC, 768).items() if name not in ("dimensions", "sendDimensions")})

    def test_the_prefixes_are_the_harness_s_prompts(self):
        document = student_serving.manifest_document(self.SPEC, 256)
        self.assertEqual((document["queryPrefix"], document["documentPrefix"]), (benchmark_eval.QUERY_PROMPT, benchmark_eval.DOCUMENT_PROMPT))

    def test_the_id_of_the_space_is_the_sha256_of_its_compact_array(self):
        document = student_serving.manifest_document(self.SPEC, 256)
        text = '["embedding-space-v2","local/b3-serving-check","%s",256,true,"task: search result | query: ","title: none | text: ","cosine"]' % document["revision"]
        self.assertEqual(student_serving.space_id(document), sha256(text.encode()))
        self.assertNotEqual(student_serving.space_id(document), student_serving.space_id(student_serving.manifest_document(self.SPEC, 128)))

    @unittest.skipUnless(LAUNCHER, NO_LAUNCHER)
    def test_the_launcher_has_the_server_cut_to_a_width_below_the_native_one_and_declares_the_one_width(self):
        cases = {768: ({"matryoshka_dimensions": [768], "embedding_size": 768}, {}), 256: ({"matryoshka_dimensions": [256], "embedding_size": 768}, {"dimensions": 256}),
                 128: ({"matryoshka_dimensions": [128], "embedding_size": 768}, {"dimensions": 128})}
        for width, expected in cases.items():
            self.assertEqual(LAUNCHER.dimension_settings(student_serving.manifest_document(self.SPEC, width)), expected)

    @unittest.skipUnless(LAUNCHER, NO_LAUNCHER)
    def test_the_launcher_takes_the_files_of_a_start_and_gives_vllm_the_middleware_the_overrides_and_the_cut(self):
        middleware = os.path.join(LAUNCHER_DIRECTORY, "embedding_manifest.py")
        for width, cut in ((768, []), (256, ["--pooler-config", '{"dimensions": 256}']), (128, ["--pooler-config", '{"dimensions": 128}'])):
            with tempfile.TemporaryDirectory() as directory:
                document = student_serving.manifest_document(self.SPEC, width)
                configuration = student_serving.launcher_configuration("/weights", self.SPEC, "/runtime/program", directory, middleware, document["model"], 47392)
                with open(configuration["manifest"]["document"], "w") as handle:
                    handle.write(json.dumps(document, indent=1))
                with open(configuration["vllmConfig"], "w") as handle:
                    handle.write(json.dumps(student_serving.vllm_configuration(document["model"], 47392)))
                module, manifest = LAUNCHER.checked_manifest(configuration, self.SPEC)
                self.assertEqual((manifest.id, manifest.document), (student_serving.space_id(document), document))
                arguments, environment = LAUNCHER.manifest_launch(configuration, self.SPEC)
                overrides = json.dumps({"audio_config": None, "embedding_size": 768, "matryoshka_dimensions": [width], "vision_config": None}, sort_keys=True)
                self.assertEqual(arguments, ["--middleware", "embedding_manifest.Serving", "--hf-overrides", overrides, *cut])
                with open(configuration["manifest"]["document"], "rb") as handle:
                    self.assertEqual(environment[module.DIGEST_ENVIRONMENT], sha256(handle.read()))
                self.assertEqual(environment[module.MANIFEST_ENVIRONMENT], configuration["manifest"]["document"])
                # The manifest's other weights than the list's are refused by the launcher: the identity ties them.
                with self.assertRaises(LAUNCHER.ModelError):
                    LAUNCHER.checked_manifest(configuration, {**self.SPEC, "revision": "f" * 40})

    @unittest.skipUnless(LAUNCHER, NO_LAUNCHER)
    def test_the_paths_and_the_stamp_s_header_are_the_middleware_s(self):
        self.assertEqual((MANIFESTS.EMBEDDINGS_PATH, MANIFESTS.MANIFEST_PATH, MANIFESTS.SPACE_HEADER.decode()),
                         (student_serving.EMBEDDINGS_PATH, student_serving.MANIFEST_PATH, student_serving.SPACE_HEADER))
        document = student_serving.manifest_document(self.SPEC, 128)
        self.assertEqual(MANIFESTS.parse(document).id, student_serving.space_id(document))

    def test_vllm_s_configuration_and_the_launcher_s_are_those_of_unit_u2_s_run(self):
        self.assertEqual(student_serving.vllm_configuration("local/b3-serving-check", 47392),
                         {"served-model-name": "local/b3-serving-check", "host": "127.0.0.1", "port": 47392, "runner": "pooling", "dtype": "bfloat16", "max-model-len": 8192,
                          "gpu-memory-utilization": 0.1, "enforce-eager": True})
        self.assertEqual(student_serving.launcher_configuration("/weights", self.SPEC, "/runtime", "/work/start", "/line/embedding_manifest.py", "local/b3-serving-check", 47392),
                         {"root": "/weights", "weights": self.SPEC, "executable": "/runtime", "vllmConfig": "/work/start/vllm.yaml",
                          "manifest": {"document": "/work/start/manifest.json", "middleware": "/line/embedding_manifest.py",
                                       "hfOverrides": {"vision_config": None, "audio_config": None}},
                          "url": "http://127.0.0.1:47392", "model": "local/b3-serving-check", "readyTimeout": 600})

    def test_the_server_s_environment_names_the_one_gpu_the_scratch_caches_and_no_key(self):
        environment = student_serving.server_environment("/bin", 5, "/drivers", "/work/cache", "/tmp/short", "/work/start/credentials")
        self.assertEqual((environment["CUDA_VISIBLE_DEVICES"], environment["CUDA_DEVICE_ORDER"], environment["LD_LIBRARY_PATH"]), ("5", "PCI_BUS_ID", ""))
        self.assertEqual((environment["CHRONICLE_NVIDIA_DRIVER_LIB"], environment["TMPDIR"], environment["CREDENTIALS_DIRECTORY"]),
                         ("/drivers", "/tmp/short", "/work/start/credentials"))
        self.assertEqual({environment[name] for name in ("HOME", "XDG_CACHE_HOME")}, {"/work/cache"})
        self.assertTrue(all(environment[name].startswith("/work/cache/") for name in ("HF_HOME", "VLLM_CACHE_ROOT", "TRITON_CACHE_DIR", "CUDA_CACHE_PATH")))
        # The names are those of unit U2's run and CUDA_DEVICE_ORDER, no more.
        names = ["PATH", "CUDA_DEVICE_ORDER", "CUDA_VISIBLE_DEVICES", "VLLM_TARGET_DEVICE", "CHRONICLE_NVIDIA_DRIVER_LIB", "LD_LIBRARY_PATH", "HOME", "XDG_CACHE_HOME", "HF_HOME",
                 "VLLM_CACHE_ROOT", "TRITON_CACHE_DIR", "CUDA_CACHE_PATH", "TMPDIR", "HF_HUB_DISABLE_IMPLICIT_TOKEN", "HF_HUB_DISABLE_TELEMETRY", "CREDENTIALS_DIRECTORY",
                 "PYTHONDONTWRITEBYTECODE"]
        self.assertEqual(sorted(environment), sorted(names))
        self.assertEqual((environment["PATH"], environment["VLLM_TARGET_DEVICE"], environment["PYTHONDONTWRITEBYTECODE"]), ("/bin", "cuda", "1"))
        self.assertFalse(any("KEY" in name or "TOKEN" in name and name != "HF_HUB_DISABLE_IMPLICIT_TOKEN" for name in environment))
        self.assertTrue(all(isinstance(value, str) for value in environment.values()))

    def test_a_request_names_dimensions_exactly_when_the_manifest_sends_them(self):
        inputs = ["title: none | text: a", "title: none | text: b"]
        self.assertEqual(student_serving.request_body(student_serving.manifest_document(self.SPEC, 768), inputs),
                         {"model": "local/b3-serving-check", "input": inputs, "encoding_format": "float"})
        for width in (256, 128):
            self.assertEqual(student_serving.request_body(student_serving.manifest_document(self.SPEC, width), inputs),
                             {"model": "local/b3-serving-check", "input": inputs, "encoding_format": "float", "dimensions": width})

    def entries(self):
        return student_serving.entries_of({"303": ["text %d" % number for number in range(303)], "long": ["long %d" % number for number in range(6)],
                                           "placeholder": ["placeholder %d" % number for number in range(6)]})

    def test_the_303_are_asked_first_eight_to_a_request_in_the_record_s_order_and_the_other_kinds_in_requests_of_their_own(self):
        requests = student_serving.requests_of(self.entries())
        self.assertEqual([(kind, form, len(places)) for kind, form, places in requests],
                         [("303", "query", 8)] * 37 + [("303", "query", 7)] + [("303", "document", 8)] * 37 + [("303", "document", 7)]
                         + [("long", "query", 6), ("long", "document", 6), ("placeholder", "query", 6), ("placeholder", "document", 6)])
        for form in ("query", "document"):
            self.assertEqual([place for kind, of_form, places in requests if of_form == form for place in places], list(range(315)))
        self.assertEqual(requests[1][2], list(range(8, 16)))

    def answers(self, refuse=(), silent_from=None, stamp="the-id", width=4):
        """A stand-in for the server: answers a request with one vector for each input, in another order than the
        inputs' (a vector's first component is the number its text ends with, its second the input's length);
        refuses (400) a request that holds a text of `refuse`; answers nothing from the request numbered
        `silent_from` on. Returns (the function, the list of the requests it saw)."""
        seen = []

        def call(url, method, path, key, body):
            seen.append(body)
            if silent_from is not None and len(seen) > silent_from:
                return None, None, b""
            if any(text.endswith(refused) for text in body["input"] for refused in refuse):
                return 400, None, json.dumps({"error": {"message": "too many tokens"}}).encode()
            data = [{"index": index, "embedding": [float(text.rsplit(" ", 1)[1]), float(len(text)), 2.0, 3.0][:width]} for index, text in enumerate(body["input"])]
            return 200, [stamp], json.dumps({"data": list(reversed(data))}).encode()

        return call, seen

    def test_every_text_gets_its_two_vectors_by_the_index_of_its_input(self):
        document = {**student_serving.manifest_document(self.SPEC, 256), "dimensions": 4}
        call, seen = self.answers()
        with mock.patch.object(student_serving, "call", call):
            vectors, account = student_serving.embedded("http://127.0.0.1:1", "key", document, self.entries())
        self.assertEqual(account, {"requests": 80, "stamps": {"the-id": 80}, "refused": [], "noAnswer": False})
        for form in ("query", "document"):
            self.assertEqual([vector[0] for vector in vectors[form]], [float(number) for number in [*range(303), *range(6), *range(6)]])
        self.assertEqual((vectors["query"][7][1], vectors["document"][309][1]),
                         (float(len("task: search result | query: text 7")), float(len("title: none | text: placeholder 0"))))
        self.assertTrue(all(body["dimensions"] == 4 and body["model"] == "local/b3-serving-check" and body["encoding_format"] == "float" for body in seen))
        self.assertEqual(seen[0]["input"], ["task: search result | query: text %d" % number for number in range(8)])

    def test_a_refused_request_is_asked_again_text_by_text_and_a_text_that_stays_refused_is_recorded(self):
        document = {**student_serving.manifest_document(self.SPEC, 768), "dimensions": 4}
        call, seen = self.answers(refuse=("long 4",))
        with mock.patch.object(student_serving, "call", call):
            vectors, account = student_serving.embedded("http://127.0.0.1:1", "key", document, self.entries())
        self.assertEqual([(entry["kind"], entry["form"], entry["place"], entry["status"], entry["message"]) for entry in account["refused"]],
                         [("long", "query", 307, 400, "too many tokens"), ("long", "document", 307, 400, "too many tokens")])
        self.assertEqual((account["requests"], account["stamps"], account["noAnswer"]), (80 + 12, {"the-id": 78 + 10}, False))
        for form in ("query", "document"):
            self.assertEqual([place for place, vector in enumerate(vectors[form]) if vector is None], [307])
        self.assertFalse(any("dimensions" in body for body in seen))

    def test_an_answer_of_another_shape_is_no_vector_and_no_answer_ends_the_asking(self):
        document = {**student_serving.manifest_document(self.SPEC, 768), "dimensions": 4}
        call, _ = self.answers(width=3)
        with mock.patch.object(student_serving, "call", call):
            vectors, account = student_serving.embedded("http://127.0.0.1:1", "key", document, self.entries()[:2])
        self.assertEqual((vectors, [entry["status"] for entry in account["refused"]], account["requests"]), ({"query": [None, None], "document": [None, None]}, [200] * 4, 6))
        call, seen = self.answers(silent_from=3)
        with mock.patch.object(student_serving, "call", call):
            vectors, account = student_serving.embedded("http://127.0.0.1:1", "key", document, self.entries())
        self.assertEqual((account["noAnswer"], account["requests"], len(seen)), (True, 4, 4))
        self.assertEqual(sum(1 for vector in vectors["query"] if vector is not None), 24)
        self.assertEqual(sum(1 for vector in vectors["document"] if vector is not None), 0)

    def test_the_vectors_of_an_answer_are_taken_only_whole(self):
        def answer(*vectors):
            return json.dumps({"data": [{"index": index, "embedding": vector} for index, vector in enumerate(vectors)]})

        self.assertEqual(student_serving.vectors_of(answer([1.0, 0.0], [0.0, 1]), 2, 2), [[1.0, 0.0], [0.0, 1]])
        others = ((answer([1.0, 0.0]), 2), (answer([1.0, 0.0, 0.0]), 1), (answer([1.0, "0"]), 1), (answer([1.0, float("nan")]), 1), (answer(None), 1), ("{}", 1), ("no JSON", 1))
        for body, count in others:
            self.assertIsNone(student_serving.vectors_of(body, count, 2))

    def test_the_memory_read_is_that_of_the_gpu_named(self):
        answer = nvidia([(0, "00000000:01:00.0", 81000), (1, "00000000:25:00.0", 0), (2, "00000000:41:00.0", 17), (3, "00000000:C1:00.0", 0)])
        self.assertEqual([student_serving.memory_of(answer, gpu) for gpu in range(4)], [81000, 0, 17, 0])
        with self.assertRaises(SystemExit):
            student_serving.memory_of(answer, 4)

    def test_a_host_whose_gpus_nvidia_smi_does_not_number_by_their_bus_is_refused(self):
        with self.assertRaises(SystemExit):
            student_serving.memory_of(nvidia([(0, "00000000:41:00.0", 0), (1, "00000000:01:00.0", 0)]), 1)

    def test_the_commands_take_every_argument_as_required(self):
        with mock.patch.object(sys, "argv", ["student_serving.py", "served"]), contextlib.redirect_stderr(io.StringIO()) as errors:
            with self.assertRaises(SystemExit):
                student_serving.main()
        for name in ("--launcher", "--middleware", "--runtime", "--weights-root", "--spec", "--width", "--gpu", "--port", "--work", "--driver-lib", "--temporary", "--texts",
                     "--out"):
            self.assertIn(name, errors.getvalue())
        for width, gpu in (("512", "5"), ("256", "0"), ("256", "8")):
            argv = ["student_serving.py", "served", "--launcher", "l", "--middleware", "m", "--runtime", "r", "--weights-root", "w", "--spec", "s", "--width", width, "--gpu", gpu,
                    "--port", "1", "--work", "w", "--driver-lib", "d", "--temporary", "t", "--texts", "t", "--out", "o"]
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as refusal:
                student_serving.main()
            self.assertEqual(refusal.exception.code, 2)


def turned(degrees, third=0.0):
    """A vector of three components whose first two are the unit vector at an angle; the third is cut by a width of 2."""
    return [math.cos(math.radians(degrees)), math.sin(math.radians(degrees)), third]


class Compare(unittest.TestCase):
    """Four texts, each a query and a document, in a plane: the documents at 0, 60, 120 and 180 degrees, the queries
    at 10, 55, 115 and 175. The harness's vectors have a third component, which a width of 2 cuts."""

    DOCUMENTS, QUERIES = (0, 60, 120, 180), (10, 55, 115, 175)

    def setUp(self):
        self.harness = {"query": [turned(angle, 5.0) for angle in self.QUERIES], "document": [turned(angle, -7.0) for angle in self.DOCUMENTS]}
        self.places = [0, 1, 2, 3]
        patched = mock.patch.object(student_serving, "NEAREST", 2)
        patched.start()
        self.addCleanup(patched.stop)

    def served(self, queries, documents):
        return {"query": [turned(angle)[:2] for angle in queries], "document": [turned(angle)[:2] for angle in documents]}

    def test_the_harness_s_vector_at_a_width_is_its_first_components_normalised(self):
        self.assertEqual(student_serving.cut([3.0, 4.0, 12.0, 1.0], 2), [0.6, 0.8])
        self.assertAlmostEqual(student_serving.norm(student_serving.cut([3.0, 4.0, 12.0, 1.0], 3)), 1.0, places=15)

    def test_served_vectors_equal_to_the_harness_s_differ_by_nothing_and_rank_the_same(self):
        served = self.served(self.QUERIES, self.DOCUMENTS)
        found = student_serving.figures(self.harness, served, self.places, 2)
        self.assertEqual((found["texts"], found["answered"], found["vectors"], found["dimensions"]), (4, 4, 8, 2))
        self.assertLess(found["largestAbsoluteDifferenceOfAComponent"], 1e-15)
        for name in ("smallestCosineOfOneText", "firstPercentileOfTheCosineOfOneText", "medianCosineOfOneText"):
            self.assertAlmostEqual(found[name], 1.0, places=14)
        whole = {"tenNearestTheSameSet": 4, "tenNearestTheSameOrder": 4, "theNearestTheSame": 4, "meanSharedOfTheTenNearest": 2.0, "fewestSharedOfTheTenNearest": 2}
        self.assertEqual(student_serving.ranking_figures(self.harness, served, self.places, 2), {"queries": 4, **whole, "mixed": whole})

    def test_a_served_space_turned_by_30_degrees_ranks_the_same_by_itself_and_otherwise_against_the_harness_s_documents(self):
        served = self.served([angle + 30 for angle in self.QUERIES], [angle + 30 for angle in self.DOCUMENTS])
        found = student_serving.figures(self.harness, served, self.places, 2)
        for name in ("smallestCosineOfOneText", "firstPercentileOfTheCosineOfOneText", "medianCosineOfOneText"):
            self.assertAlmostEqual(found[name], math.cos(math.radians(30)), places=14)
        largest = max(abs(a - b) for angle in self.QUERIES + self.DOCUMENTS for a, b in zip(turned(angle), turned(angle + 30)))
        self.assertAlmostEqual(found["largestAbsoluteDifferenceOfAComponent"], largest, places=14)
        ranked = student_serving.ranking_figures(self.harness, served, self.places, 2)
        # By themselves the served vectors rank as the harness's do: a turn of the whole space changes no cosine.
        self.assertEqual({name: value for name, value in ranked.items() if name not in ("mixed", "queries")},
                         {"tenNearestTheSameSet": 4, "tenNearestTheSameOrder": 4, "theNearestTheSame": 4, "meanSharedOfTheTenNearest": 2.0, "fewestSharedOfTheTenNearest": 2})
        # Against the harness's documents: the query at 40 has the same two in the other order, those at 85 and 145
        # keep their nearest and get another second, the one at 205 keeps both in their order.
        self.assertEqual(ranked["mixed"],
                         {"tenNearestTheSameSet": 2, "tenNearestTheSameOrder": 1, "theNearestTheSame": 3, "meanSharedOfTheTenNearest": 1.5, "fewestSharedOfTheTenNearest": 1})

    def test_one_served_query_that_moved_changes_its_nearest_and_no_other_query_s(self):
        served = self.served((10, 55, 155, 175), self.DOCUMENTS)
        ranked = student_serving.ranking_figures(self.harness, served, self.places, 2)
        expected = {"tenNearestTheSameSet": 3, "tenNearestTheSameOrder": 3, "theNearestTheSame": 3, "meanSharedOfTheTenNearest": 1.75, "fewestSharedOfTheTenNearest": 1}
        self.assertEqual(ranked, {"queries": 4, **expected, "mixed": expected})
        found = student_serving.figures(self.harness, served, self.places, 2)
        self.assertAlmostEqual(found["smallestCosineOfOneText"], math.cos(math.radians(40)), places=14)
        self.assertAlmostEqual(found["medianCosineOfOneText"], 1.0, places=14)

    def test_the_nearest_are_by_cosine_and_equal_cosines_by_the_document_s_place(self):
        with mock.patch.object(student_serving, "NEAREST", 3):
            documents = [turned(90)[:2], turned(20)[:2], turned(20)[:2], turned(0)[:2], turned(-20)[:2]]
            self.assertEqual(student_serving.nearest([turned(0)[:2], turned(20)[:2]], documents), [[3, 1, 2], [1, 2, 3]])

    def test_the_served_vector_is_taken_as_it_came_for_the_difference_and_its_norm(self):
        served = self.served(self.QUERIES, self.DOCUMENTS)
        served["query"][0] = [2 * value for value in served["query"][0]]
        found = student_serving.figures(self.harness, served, self.places, 2)
        self.assertAlmostEqual(found["smallestCosineOfOneText"], 1.0, places=14)
        self.assertAlmostEqual(found["largestAbsoluteDifferenceOfAComponent"], math.cos(math.radians(10)), places=14)
        self.assertAlmostEqual(found["servedNorms"][0], 1.0, places=14)
        self.assertAlmostEqual(found["servedNorms"][1], 2.0, places=14)

    def test_a_text_the_server_refused_is_left_out_and_counted(self):
        served = self.served(self.QUERIES, self.DOCUMENTS)
        served["document"][1] = None
        found = student_serving.figures(self.harness, served, self.places, 2)
        self.assertEqual((found["texts"], found["answered"], found["vectors"]), (4, 3, 6))
        self.assertEqual(student_serving.ranking_figures(self.harness, served, self.places, 2)["queries"], 3)
        self.assertEqual(student_serving.each_text(self.harness, served, [0, 1], 2, [2100, 90])[1], {"tokens": 90, "query": mock.ANY, "document": None})
        nothing = {"query": [None] * 4, "document": [None] * 4}
        self.assertEqual(student_serving.figures(self.harness, nothing, self.places, 2), {"texts": 4, "answered": 0})
        self.assertEqual(student_serving.ranking_figures(self.harness, nothing, self.places, 2), {})

    def test_text_by_text_the_tokens_and_the_cosine_under_each_prefix(self):
        served = self.served((10, 55, 115, 205), self.DOCUMENTS)
        lines = student_serving.each_text(self.harness, served, [2, 3], 2, None)
        self.assertEqual([line["tokens"] for line in lines], [None, None])
        self.assertAlmostEqual(lines[0]["query"], 1.0, places=14)
        self.assertAlmostEqual(lines[1]["query"], math.cos(math.radians(30)), places=14)
        self.assertAlmostEqual(lines[1]["document"], 1.0, places=14)

    def test_a_percentile_lies_between_the_two_nearest_ranks(self):
        self.assertEqual(student_serving.percentile(list(range(101)), 1), 1.0)
        self.assertAlmostEqual(student_serving.percentile([4.0, 1.0, 3.0, 2.0], 1), 1.03, places=12)
        self.assertEqual(student_serving.percentile([4.0, 1.0, 3.0, 2.0], 50), 2.5)
        self.assertEqual(student_serving.percentile([3.0, 1.0, 2.0], 50), 2.0)
        self.assertEqual((student_serving.percentile([7.0], 1), student_serving.percentile([7.0], 50)), (7.0, 7.0))


def random_unit(generator, width):
    vector = [generator.gauss(0.0, 1.0) for _ in range(width)]
    length = math.sqrt(sum(value * value for value in vector))
    return [value / length for value in vector]


class CompareCommand(unittest.TestCase):
    """The command on files as the other commands write them: twelve texts of the 303's kind, two long and two with a
    placeholder; the vectors of 768 are the harness's own, those of 256 its cut with a little noise, and at 128 the
    server refused one long text."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        generator = random.Random(20261205)
        self.entries = student_serving.entries_of({"303": ["a public text numbered %d" % number for number in range(12)],
                                                   "long": ["a long public text %d" % number for number in range(2)],
                                                   "placeholder": ["a public text <|image|> with a placeholder %d" % number for number in range(2)]})
        self.digest = student_serving.entries_digest(self.entries)
        self.texts = self.write("texts.json", {"commit": "0" * 40, "sha256OfThe303": "x", "sha256OfTheList": self.digest, "texts": self.entries})
        self.vectors = {form: [random_unit(generator, 768) for _ in self.entries] for form in ("query", "document")}
        self.tokens = [20] * 12 + [2049, 2048] + [30, 31]
        self.harness = self.write("harness.json", {"model_path": "/delivered", "self_check_cosine": 0.99999, "sha256OfTheList": self.digest, "tokens": self.tokens, **self.vectors})
        noisy = {form: [[value + generator.gauss(0.0, 1e-4) for value in student_serving.cut(vector, 256)] for vector in self.vectors[form]] for form in ("query", "document")}
        narrow = {form: [student_serving.cut(vector, 128) for vector in self.vectors[form]] for form in ("query", "document")}
        narrow["query"][13] = None
        refused = [{"kind": "long", "form": "query", "place": 13, "status": 400, "message": "too long"}]
        self.served = [self.write("served-768.json", self.start(768, self.vectors)), self.write("served-256.json", self.start(256, noisy)),
                       self.write("served-128.json", {**self.start(128, narrow), "refused": refused, "whole": False})]
        self.out = os.path.join(self.temporary.name, "comparison.json")

    def write(self, name, value):
        path = os.path.join(self.temporary.name, name)
        store.write_json(path, value)
        return path

    def start(self, width, vectors):
        return {"width": width, "dimensionsSent": width < 768, "sha256OfTheList": self.digest, "manifestId": "id-%d" % width, "stamps": {"id-%d" % width: 6}, "runtime": "/runtime",
                "runtimeVersion": "0.34.0", "launcher": "/line/model-runtime.py", "refused": [], "whole": True, **vectors}

    def compare(self, served=None, harness=None):
        return run(student_serving.compare, harness=harness or self.harness, served=served or self.served, texts=self.texts, out=self.out)

    def test_the_comparison_has_the_figures_of_every_width_and_no_text(self):
        printed = self.compare()
        found = store.read_json(self.out)
        self.assertEqual(json.loads(printed), found)
        self.assertEqual((sorted(found["widths"]), found["texts"], found["sha256OfTheList"]), (["128", "256", "768"], {"303": 12, "long": 2, "placeholder": 2}, self.digest))
        self.assertEqual((found["tokensFrom"], found["textsOfMoreThan2048Tokens"]), ("harness", {"303": 0, "long": 1, "placeholder": 0}))
        whole = found["widths"]["768"]
        self.assertEqual((whole["303"]["texts"], whole["303"]["answered"], whole["303"]["vectors"], whole["303"]["queries"], whole["303"]["dimensions"]), (12, 12, 24, 12, 768))
        self.assertLess(whole["303"]["largestAbsoluteDifferenceOfAComponent"], 1e-15)
        self.assertEqual((whole["303"]["tenNearestTheSameSet"], whole["303"]["tenNearestTheSameOrder"], whole["303"]["theNearestTheSame"]), (12, 12, 12))
        self.assertEqual((whole["303"]["mixed"]["tenNearestTheSameSet"], whole["303"]["mixed"]["tenNearestTheSameOrder"], whole["303"]["mixed"]["theNearestTheSame"]), (12, 12, 12))
        self.assertEqual((whole["dimensionsSent"], whole["manifestId"], whole["runtimeVersion"], whole["refused"], whole["whole"]), (False, "id-768", "0.34.0", 0, True))
        cut = found["widths"]["256"]
        self.assertEqual((cut["dimensionsSent"], cut["303"]["dimensions"], cut["long"]["answered"], cut["placeholder"]["answered"]), (True, 256, 2, 2))
        self.assertTrue(1e-5 < cut["303"]["largestAbsoluteDifferenceOfAComponent"] < 1e-3 and 0.9999 < cut["303"]["smallestCosineOfOneText"] < 1.0)
        self.assertTrue(cut["303"]["smallestCosineOfOneText"] <= cut["303"]["firstPercentileOfTheCosineOfOneText"] <= cut["303"]["medianCosineOfOneText"] <= 1.0)
        narrow = found["widths"]["128"]
        self.assertEqual((narrow["long"]["texts"], narrow["long"]["answered"], narrow["long"]["textsOfMoreThan2048Tokens"]), (2, 1, 1))
        self.assertEqual((narrow["refused"], narrow["whole"]), (1, False))
        self.assertEqual([(line["tokens"], line["query"] is None, line["document"] is None) for line in narrow["long"]["each"]], [(2049, False, False), (2048, True, False)])
        self.assertEqual([line["tokens"] for line in narrow["placeholder"]["each"]], [30, 31])
        with open(self.out) as handle:
            written = handle.read()
        self.assertFalse(any(entry["text"] in holder for entry in self.entries for holder in (printed, written)))

    def test_without_the_harness_s_token_counts_the_list_s_are_taken_and_without_any_none(self):
        found = store.read_json(self.harness)
        del found["tokens"]
        harness = self.write("harness-without.json", found)
        self.compare(harness=harness)
        found = store.read_json(self.out)
        self.assertEqual((found["tokensFrom"], found["textsOfMoreThan2048Tokens"]), (None, {"303": None, "long": None, "placeholder": None}))
        for entry in self.entries:
            entry["tokens"] = 3000 if entry["kind"] == "long" else 10
        self.write("texts.json", {"commit": "0" * 40, "sha256OfThe303": "x", "sha256OfTheList": self.digest, "texts": self.entries})
        self.compare(harness=harness)
        self.assertEqual((store.read_json(self.out)["tokensFrom"], store.read_json(self.out)["textsOfMoreThan2048Tokens"]), ("texts", {"303": 0, "long": 2, "placeholder": 0}))

    def test_vectors_of_another_list_a_width_given_twice_and_what_is_no_vector_are_refused(self):
        def changed(path, name, change):
            found = store.read_json(path)
            change(found)
            return self.write(name, found)

        def lacks_one(found):
            found["query"][0] = None

        def short_one(found):
            found["document"][2] = found["document"][2][:100]

        def zero_one(found):
            found["document"][2] = [0.0] * 256

        def other_list(found):
            found["sha256OfTheList"] = "0" * 64

        def not_ready(found):
            found.update({"query": None, "document": None})

        cases = [dict(served=[self.served[0], self.served[0]]), dict(harness=changed(self.harness, "h1.json", lacks_one)),
                 dict(harness=changed(self.harness, "h2.json", other_list)),
                 dict(served=[changed(self.served[1], "s1.json", short_one)]), dict(served=[changed(self.served[1], "s2.json", zero_one)]),
                 dict(served=[changed(self.served[1], "s3.json", other_list)]), dict(served=[changed(self.served[2], "s4.json", not_ready)]),
                 dict(served=[changed(self.served[0], "s5.json", lambda found: found.update({"width": 512}))])]
        for case in cases:
            with self.assertRaises(SystemExit, msg=str(sorted(case))):
                self.compare(**case)
            self.assertFalse(os.path.exists(self.out))
        self.compare(served=[changed(self.served[1], "s6.json", lacks_one)])
        self.assertEqual(store.read_json(self.out)["widths"]["256"]["303"]["answered"], 11)


def vector_of(text):
    """A unit vector of 768 components made of a text alone: what the stand-ins for the harness's encoder and for
    the server both compute, so that the served vectors are the harness's."""
    return random_unit(random.Random(text), 768)


class Encoder:
    """A stand-in for embed.Encoder: no model is loaded."""

    made, agreement = [], 0.99999

    def __init__(self, model_path, family):
        self.width, self.longest = 768, 0
        Encoder.made.append((model_path, family))

    def self_check(self):
        return Encoder.agreement

    def encode(self, texts):
        self.longest = max([self.longest] + [len(text) // 4 for text in texts])
        return types.SimpleNamespace(tolist=lambda: [vector_of(text) for text in texts])

    def tokenizer(self, texts, add_special_tokens):
        return {"input_ids": [list(range(len(text) // 4)) for text in texts]} if add_special_tokens else None


class Process:
    """A stand-in for a process the script starts: nothing is started. The server runs until it is signalled; the
    launcher's `ready` has ended when it is looked at, unless the world says it never ends."""

    def __init__(self, world, command, options):
        self.world, self.command, self.options = world, command, options
        self.pid = 40000 + len(world.processes)
        world.processes.append(self)
        if command[2] == "serve":
            world.at_serve(self)
            self.returncode = world.server_exit
        else:
            self.returncode = world.ready_exit

    def poll(self):
        return self.returncode

    def wait(self, timeout=None):
        if self.returncode is None:
            raise subprocess.TimeoutExpired(self.command, timeout)
        return self.returncode

    def kill(self):
        self.returncode = -signal.SIGKILL

    def communicate(self):
        return "", self.world.ready_line


class World:
    """A stand-in for the host of a start: its processes, the memory of its GPU, its port and the server's answers.
    `memory`: what nvidia-smi shows at each look, the last value from then on."""

    def __init__(self, memory=(0,), port_answers=False, ready_exit=0, ready_line="", server_exit=None, deaf_to_term=False, stamps="the manifest's id"):
        self.memory, self.port_answers, self.ready_exit, self.ready_line = list(memory), port_answers, ready_exit, ready_line
        self.server_exit, self.deaf_to_term = server_exit, deaf_to_term
        # The stamps of the embedding answers: the manifest's id as the middleware computes it, or the list given.
        self.stamps = stamps
        self.processes, self.signals, self.handlers, self.requests, self.looks, self.key, self.arguments = [], [], [], [], 0, None, None

    def popen(self, command, **options):
        return Process(self, command, options)

    def at_serve(self, process):
        """What the launcher would find at its start: the files are read as it reads them, and where the launcher
        is at hand its own checks of the weights and of the manifest are run on them."""
        self.configuration = store.read_json(process.command[3])
        credentials = process.options["env"]["CREDENTIALS_DIRECTORY"]
        with open(os.path.join(credentials, "api-key")) as handle:
            self.key = handle.read()
        self.modes = (stat.S_IMODE(os.stat(credentials).st_mode), stat.S_IMODE(os.stat(os.path.join(credentials, "api-key")).st_mode))
        with open(self.configuration["manifest"]["document"], "rb") as handle:
            self.manifest = handle.read()
        with open(self.configuration["vllmConfig"]) as handle:
            self.vllm = json.load(handle)
        if LAUNCHER:
            spec = self.configuration["weights"]
            LAUNCHER.verify(pathlib.Path(self.configuration["root"]) / LAUNCHER.identity(spec), spec)
            self.arguments, _ = LAUNCHER.manifest_launch(self.configuration, spec)

    def killpg(self, pid, number):
        self.signals.append((pid, number))
        if not (self.deaf_to_term and number == signal.SIGTERM):
            self.processes[pid - 40000].returncode = -number

    def memory_used(self, gpu):
        self.looks += 1
        return self.memory.pop(0) if len(self.memory) > 1 else self.memory[0]

    def listening(self, port):
        return self.port_answers

    def signal(self, number, handler):
        self.handlers.append((number, handler))

    def call(self, url, method, path, key, body):
        """The server's answers: the version, the manifest's bytes, and for every input the vector of its text cut
        to the manifest's dimensions and normalised, under the stamp the middleware gives; a request for another
        width is refused."""
        assert key == self.key and url == self.configuration["url"]
        self.requests.append((method, path, body))
        document = json.loads(self.manifest)
        if (method, path) == ("GET", "/version"):
            return 200, None, b'{"version": "0.34.0"}'
        if (method, path) == ("GET", "/v1/embeddings/manifest"):
            return 200, None, self.manifest
        if body["model"] != self.vllm["served-model-name"] or body.get("dimensions", document["dimensions"]) != document["dimensions"]:
            return 400, None, b'{"error": {"message": "refused"}}'
        stamps = self.stamps if self.stamps != "the manifest's id" else [MANIFESTS.reported(self.manifest).id if MANIFESTS else student_serving.space_id(document)]
        data = [{"index": index, "embedding": student_serving.cut(vector_of(text), document["dimensions"])} for index, text in enumerate(body["input"])]
        return 200, stamps, json.dumps({"data": data}).encode()


class Commands(unittest.TestCase):
    """The commands one after the other on files they write themselves, with stand-ins for the model, the processes,
    the GPU and the server: `provision`, `harness`, `served` for each width, `compare`."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        root = self.temporary.name
        self.delivered, record, _ = fabricated_delivered(root)
        self.spec = os.path.join(root, "spec.json")
        self.weights = os.path.join(root, "weights")
        run(student_serving.provision, delivered=self.delivered, record=record, weights_root=self.weights, out=self.spec)
        self.entries = student_serving.entries_of({"303": ["a public text numbered %d" % number for number in range(20)],
                                                   "long": [("a long public text %d " % number) * 500 for number in range(2)],
                                                   "placeholder": ["a public text <|image|> with a placeholder %d" % number for number in range(2)]})
        self.texts = os.path.join(root, "texts.json")
        store.write_json(self.texts, {"sha256OfTheList": student_serving.entries_digest(self.entries), "texts": self.entries})
        self.work, self.drivers, self.runtime = os.path.join(root, "work"), os.path.join(root, "drivers"), os.path.join(root, "chronicle-embedding-runtime")
        for directory in (self.work, self.drivers):
            os.mkdir(directory)
        for path in [self.runtime] + [os.path.join(self.drivers, name) for name in student_serving.DRIVERS]:
            open(path, "w").close()
        # The launcher's files are named, not run: where the campaign's line is not at hand, two empty files do.
        self.launcher, self.middleware = (os.path.join(LAUNCHER_DIRECTORY or root, name) for name in ("model-runtime.py", "embedding_manifest.py"))
        if not LAUNCHER:
            for path in (self.launcher, self.middleware):
                open(path, "w").close()

    def serve(self, world, width, **other):
        """Runs `served` in the world given and returns what it printed; the output is <root>/served-<width>.json."""
        members = dict(launcher=self.launcher, middleware=self.middleware, runtime=self.runtime, weights_root=self.weights, spec=self.spec, width=width, gpu=5, port=47392,
                       work=self.work, driver_lib=self.drivers, temporary=self.temporary.name, texts=self.texts, out=os.path.join(self.temporary.name, "served-%d.json" % width))
        with contextlib.ExitStack() as stack:
            for name, value in (("memory_used", world.memory_used), ("listening", world.listening), ("call", world.call), ("TEMPORARY_PATH_CHARACTERS", 4096)):
                stack.enter_context(mock.patch.object(student_serving, name, value))
            for module, name, value in ((subprocess, "Popen", world.popen), (os, "killpg", world.killpg), (signal, "signal", world.signal), (time, "sleep", lambda seconds: None)):
                stack.enter_context(mock.patch.object(module, name, value))
            return run(student_serving.served, **{**members, **other})

    def embed(self, out, **environment):
        """Runs `harness` with the stand-in for the encoder and returns what it printed."""
        flags = []
        torch = types.SimpleNamespace(backends=types.SimpleNamespace(cuda=types.SimpleNamespace(enable_cudnn_sdp=flags.append)))
        prompts = {("gemma", "query"): "task: search result | query: ", ("gemma", "document"): "title: none | text: "}
        embed = types.SimpleNamespace(Encoder=Encoder, SELF_CHECK_MIN_COSINE=0.999, PROMPTS=prompts)
        with mock.patch.dict(sys.modules, {"torch": torch, "embed": embed}), mock.patch.dict(os.environ, environment):
            printed = run(student_serving.harness, model_path=self.delivered, texts=self.texts, out=out)
        self.assertEqual(flags, [False])
        return printed

    def left_under(self, directory):
        return sorted(os.path.relpath(os.path.join(root, name), directory) for root, _, names in os.walk(directory) for name in names)

    def test_the_files_of_the_commands_fit_each_other_and_a_server_that_gives_the_harness_s_vectors_differs_by_nothing(self):
        harness = os.path.join(self.temporary.name, "harness.json")
        printed = json.loads(self.embed(harness, CUDA_VISIBLE_DEVICES="5"))
        self.assertEqual((printed["vectors"], printed["moreThan2048Tokens"], printed["texts"], printed["width"]), ({"query": 24, "document": 24}, 2, 24, 768))
        found = store.read_json(harness)
        self.assertEqual(found["query"][3], vector_of("task: search result | query: a public text numbered 3"))
        self.assertEqual(found["document"][3], vector_of("title: none | text: a public text numbered 3"))
        self.assertEqual(found["tokens"], [len("title: none | text: " + entry["text"]) // 4 for entry in self.entries])
        outs = []
        for width in (768, 256, 128):
            world = World()
            shown = json.loads(self.serve(world, width).splitlines()[-1])
            outs.append(shown["out"])
            start = store.read_json(shown["out"])
            self.assertEqual((start["width"], start["dimensionsSent"], start["whole"]), (width, width < 768, True))
            self.assertEqual((start["vectorsGiven"], start["requests"], start["refused"], start["noAnswer"]), (48, 10, [], False))
            self.assertEqual((len(start["query"]), len(start["query"][0]), start["stamps"]), (24, width, {start["manifestId"]: 10}))
            self.assertEqual((start["runtimeVersion"], start["manifestServedAsWritten"], start["ready"]["exit"]), ("0.34.0", True, 0))
            self.assertEqual(start["stopped"], {"killed": False, "exit": -signal.SIGTERM, "memoryMiB": 0, "portAnswers": False})
            self.assertEqual((start["launcher"], start["runtime"], start["gpu"]), (self.launcher, self.runtime, 5))
            self.assertTrue(all(abs(value - 1.0) < 1e-12 for value in start["norms"]))
            # What was started, and how: the launcher's two operations with the start's configuration.
            server, ready = world.processes
            directory = start["directory"]
            self.assertEqual(os.path.dirname(directory), self.work)
            self.assertEqual((server.command, ready.command), ([sys.executable, self.launcher, "serve", os.path.join(directory, "runtime.json")],
                                                               [sys.executable, self.launcher, "ready", os.path.join(directory, "runtime.json")]))
            self.assertEqual((server.options["start_new_session"], server.options["stdin"], server.options["stderr"]), (True, subprocess.DEVNULL, subprocess.STDOUT))
            self.assertEqual(server.options["env"], student_serving.server_environment(os.environ["PATH"], 5, self.drivers, os.path.join(self.work, "cache"), self.temporary.name,
                                                                                         os.path.join(directory, "credentials")))
            self.assertEqual(sorted(ready.options["env"]), ["CREDENTIALS_DIRECTORY", "PATH", "PYTHONDONTWRITEBYTECODE"])
            self.assertEqual(world.signals, [(server.pid, signal.SIGTERM)])
            self.assertEqual(world.handlers[:2], [(signal.SIGTERM, student_serving.ended_by_signal), (signal.SIGHUP, student_serving.ended_by_signal)])
            self.assertEqual(world.handlers[2:], [(number, signal.SIG_IGN) for number in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)])
            written = student_serving.launcher_configuration(self.weights, store.read_json(self.spec), self.runtime, directory, self.middleware, "local/b3-serving-check", 47392)
            self.assertEqual(world.configuration, written)
            if LAUNCHER:
                self.assertEqual(world.arguments[4:], [] if width == 768 else ["--pooler-config", '{"dimensions": %d}' % width])
            # The requests: the version, the manifest, then the texts; `dimensions` exactly below the native width.
            self.assertEqual([(method, path) for method, path, _ in world.requests[:2]], [("GET", "/version"), ("GET", "/v1/embeddings/manifest")])
            self.assertEqual({body.get("dimensions") for _, _, body in world.requests[2:]}, {None if width == 768 else width})
            self.assertEqual([len(body["input"]) for _, _, body in world.requests[2:]], [8, 8, 4, 8, 8, 4, 2, 2, 2, 2])
            # The key: of mode 0600 in a directory of mode 0700 while the server ran, then gone, and written nowhere.
            self.assertEqual(world.modes, (0o700, 0o600))
            self.assertEqual(self.left_under(directory), ["manifest.json", "runtime.json", "server.log", "vllm.yaml"])
            self.assertTrue(len(world.key) >= 32 and "\n" not in world.key)
            for path in [shown["out"]] + [os.path.join(directory, name) for name in self.left_under(directory)]:
                with open(path) as handle:
                    self.assertNotIn(world.key, handle.read())
            self.assertNotIn(world.key, json.dumps(shown))
            self.assertFalse(any(entry["text"] in json.dumps(shown) for entry in self.entries))
        out = os.path.join(self.temporary.name, "comparison.json")
        run(student_serving.compare, harness=harness, served=outs, texts=self.texts, out=out)
        comparison = store.read_json(out)
        self.assertEqual((sorted(comparison["widths"]), comparison["tokensFrom"]), (["128", "256", "768"], "harness"))
        self.assertEqual(comparison["textsOfMoreThan2048Tokens"], {"303": 0, "long": 2, "placeholder": 0})
        for width, of_width in comparison["widths"].items():
            for kind, texts in (("303", 20), ("long", 2), ("placeholder", 2)):
                self.assertEqual((of_width[kind]["texts"], of_width[kind]["answered"], of_width[kind]["dimensions"]), (texts, texts, int(width)))
                self.assertLess(of_width[kind]["largestAbsoluteDifferenceOfAComponent"], 1e-15)
                self.assertAlmostEqual(of_width[kind]["smallestCosineOfOneText"], 1.0, places=14)
            self.assertEqual((of_width["303"]["tenNearestTheSameSet"], of_width["303"]["tenNearestTheSameOrder"], of_width["303"]["theNearestTheSame"]), (20, 20, 20))
            same = {"tenNearestTheSameSet": 20, "tenNearestTheSameOrder": 20, "theNearestTheSame": 20, "meanSharedOfTheTenNearest": 10.0, "fewestSharedOfTheTenNearest": 10}
            self.assertEqual(of_width["303"]["mixed"], same)
            self.assertEqual((of_width["whole"], of_width["refused"], of_width["runtimeVersion"], of_width["dimensionsSent"]), (True, 0, "0.34.0", int(width) < 768))

    def test_a_server_that_does_not_become_ready_is_stopped_and_the_record_says_so(self):
        line = "Chronicle model runtime failed: Model readiness failed: the probe embedding is not answered 200"
        world = World(ready_exit=1, ready_line=line + "\n")
        with self.assertRaises(SystemExit) as failure:
            self.serve(world, 256)
        self.assertIn("not whole", str(failure.exception))
        start = store.read_json(os.path.join(self.temporary.name, "served-256.json"))
        self.assertEqual((start["query"], start["document"], start["whole"], start["vectorsGiven"], start["norms"]), (None, None, False, 0, None))
        self.assertEqual((start["ready"]["exit"], start["ready"]["line"], start["ready"]["serverExit"]), (1, line, None))
        self.assertEqual((world.signals, world.requests), ([(40000, signal.SIGTERM)], []))
        self.assertEqual(self.left_under(start["directory"]), ["manifest.json", "runtime.json", "server.log", "vllm.yaml"])
        harness = os.path.join(self.temporary.name, "harness.json")
        self.embed(harness, CUDA_VISIBLE_DEVICES="5")
        with self.assertRaises(SystemExit) as refusal:
            run(student_serving.compare, harness=harness, served=[os.path.join(self.temporary.name, "served-256.json")], texts=self.texts,
                out=os.path.join(self.temporary.name, "comparison.json"))
        self.assertIn("its server did not become ready", str(refusal.exception))

    def test_a_server_that_ends_before_it_is_ready_is_not_signalled_and_ready_is_ended(self):
        world = World(ready_exit=None, server_exit=1)
        with self.assertRaises(SystemExit):
            self.serve(world, 128)
        start = store.read_json(os.path.join(self.temporary.name, "served-128.json"))
        self.assertEqual((start["ready"]["exit"], start["ready"]["serverExit"], start["stopped"]["exit"], start["stopped"]["killed"]), (-signal.SIGKILL, 1, 1, False))
        self.assertEqual((world.signals, start["whole"], start["query"]), ([], False, None))

    def test_a_server_deaf_to_the_first_signal_is_killed_and_its_vectors_are_kept(self):
        world = World(deaf_to_term=True)
        with self.assertRaises(SystemExit):
            self.serve(world, 768)
        start = store.read_json(os.path.join(self.temporary.name, "served-768.json"))
        self.assertEqual(world.signals, [(40000, signal.SIGTERM), (40000, signal.SIGKILL)])
        self.assertEqual((start["stopped"]["killed"], start["whole"], start["vectorsGiven"], len(start["document"])), (True, False, 48, 24))

    def test_answers_without_the_manifest_s_id_as_their_one_stamp_are_kept_and_the_start_is_not_whole(self):
        for width, stamps, recorded in ((768, None, {"none": 10}), (256, ["0" * 64], {"0" * 64: 10}), (128, ["a", "b"], {"a,b": 10})):
            with self.assertRaises(SystemExit):
                self.serve(World(stamps=stamps), width)
            start = store.read_json(os.path.join(self.temporary.name, "served-%d.json" % width))
            self.assertEqual((start["stamps"], start["whole"], start["vectorsGiven"], start["refused"]), (recorded, False, 48, []))
            self.assertNotIn(start["manifestId"], start["stamps"])

    def test_the_stop_waits_for_the_gpu_s_memory_and_a_gpu_that_stays_taken_is_said(self):
        world = World(memory=(0, 0, 900, 900, 0))
        self.assertEqual(json.loads(self.serve(world, 768).splitlines()[-1])["stopped"]["memoryMiB"], 0)
        os.remove(os.path.join(self.temporary.name, "served-768.json"))
        world = World(memory=(0, 0, 74153))
        with mock.patch.object(student_serving, "RELEASE_SECONDS", 0), self.assertRaises(SystemExit):
            self.serve(world, 256)
        start = store.read_json(os.path.join(self.temporary.name, "served-256.json"))
        self.assertEqual((start["stopped"]["memoryMiB"], start["stopped"]["killed"], start["whole"], start["vectorsGiven"]), (74153, False, False, 48))

    def test_nothing_is_started_on_a_gpu_with_memory_in_use_or_a_port_that_answers(self):
        for world in (World(memory=(11,)), World(port_answers=True)):
            with self.assertRaises(SystemExit) as refusal:
                self.serve(world, 768)
            self.assertIn("nothing is started", str(refusal.exception))
            self.assertEqual((world.processes, os.listdir(self.work), os.path.exists(os.path.join(self.temporary.name, "served-768.json"))), ([], [], False))
        # A GPU that is taken between the look and the start: the start's files are there, no process and no key.
        world = World(memory=(0, 300))
        with self.assertRaises(SystemExit) as refusal:
            self.serve(world, 768)
        self.assertIn("nothing is started", str(refusal.exception))
        (directory,) = [name for name in os.listdir(self.work) if name.startswith("start-768-")]
        self.assertEqual((world.processes, self.left_under(os.path.join(self.work, directory))), ([], ["manifest.json", "runtime.json", "vllm.yaml"]))

    def test_what_a_start_needs_is_required_before_a_gpu_is_looked_at(self):
        taken = os.path.join(self.temporary.name, "taken.json")
        open(taken, "w").close()
        other = os.path.join(self.temporary.name, "other-spec.json")
        store.write_json(other, {**store.read_json(self.spec), "revision": "0" * 40})
        system = os.path.join(self.temporary.name, "system-libraries")
        os.mkdir(system)
        for name in student_serving.DRIVERS + ("libc.so.6",):
            open(os.path.join(system, name), "w").close()
        none = os.path.join(self.temporary.name, "none")
        cases = [dict(launcher=none), dict(runtime=self.work), dict(work=none), dict(driver_lib=self.work), dict(driver_lib=system), dict(temporary="relative"),
                 dict(temporary=none), dict(out=taken), dict(out=os.path.join(none, "out.json")), dict(spec=other), dict(spec=self.texts), dict(texts=self.spec)]
        for case in cases:
            world = World()
            with self.assertRaises(SystemExit, msg=str(case)) as refusal:
                self.serve(world, 768, **case)
            self.assertTrue(str(refusal.exception).startswith("refused: "), str(case))
            self.assertEqual((world.looks, world.processes, os.listdir(self.work)), (0, [], []), str(case))
        # The path of the temporary directory is bounded: vLLM binds a socket in it.
        self.assertEqual(student_serving.TEMPORARY_PATH_CHARACTERS, 40)
        long_path = os.path.join(self.temporary.name, "a" * 41)
        os.mkdir(long_path)
        with mock.patch.object(student_serving, "memory_used", lambda gpu: self.fail("the GPU was looked at")), self.assertRaises(SystemExit) as refusal:
            run(student_serving.served, launcher=self.launcher, middleware=self.middleware, runtime=self.runtime, weights_root=self.weights, spec=self.spec, width=768, gpu=5,
                port=47392, work=self.work, driver_lib=self.drivers, temporary=long_path, texts=self.texts, out=os.path.join(self.temporary.name, "o.json"))
        self.assertIn("at most 40 characters", str(refusal.exception))

    def test_a_signal_ends_the_script_by_an_exit_that_unwinds(self):
        with self.assertRaises(SystemExit):
            student_serving.ended_by_signal(signal.SIGTERM, None)

    def test_the_harness_needs_one_gpu_of_1_to_7_and_a_path_that_agrees_with_sentence_transformers(self):
        out = os.path.join(self.temporary.name, "harness.json")
        Encoder.made.clear()
        for devices in ("", "0", "1,2"):
            with self.assertRaises(SystemExit):
                self.embed(out, CUDA_VISIBLE_DEVICES=devices)
        self.assertEqual(Encoder.made, [])
        with mock.patch.object(Encoder, "agreement", 0.9989), self.assertRaises(SystemExit):
            self.embed(out, CUDA_VISIBLE_DEVICES="3")
        self.assertEqual((Encoder.made, os.path.exists(out)), ([(self.delivered, "gemma")], False))
        with self.assertRaises(SystemExit):
            run(student_serving.harness, model_path=self.delivered, texts=self.texts, out=os.path.join(self.temporary.name, "none", "harness.json"))


if __name__ == "__main__":
    unittest.main()

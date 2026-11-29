"""Blabber's credential helper (nix/hm/agentic-services-blabber-credentials.py) on a real filesystem with synthetic
values. A temporary directory named by NIX_STORE_DIR stands for the Nix store."""
import base64
import hashlib
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

HELPER = Path(os.environ["BLABBER_CREDENTIALS_HELPER"])
SHARED = Path(os.environ["AGENTIC_CREDENTIALS_HELPER"])
TOKEN = "B" * 42 + "A"
OTHER_TOKEN = "C" * 42 + "A"
TIMEOUT = 30


class BlabberCredentialsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.store = self.root / "store"
        self.store.mkdir()
        self.directory = self.root / "credentials"

    def tearDown(self):
        self.temporary.cleanup()

    def run_helper(self, *arguments):
        return subprocess.run([sys.executable, "-I", str(HELPER), str(SHARED), str(self.directory), *map(str, arguments)],
                              capture_output=True, text=True, timeout=TIMEOUT,
                              env={**os.environ, "NIX_STORE_DIR": str(self.store)})

    def succeeds(self, *arguments):
        result = self.run_helper(*arguments)
        self.assertEqual(result.returncode, 0, result.stderr)
        return result

    def refused(self, message, *arguments):
        result = self.run_helper(*arguments)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn(message, result.stderr)
        return result

    def snapshot(self):
        return {p.name: (p.read_bytes(), p.stat().st_mode, p.stat().st_ino) for p in self.directory.iterdir()}

    def write(self, name, content):
        path = self.root / name
        path.write_text(content)
        return path

    def password_hash(self, password):
        salt = bytes(range(16))
        key = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 600000, dklen=32)
        return "$".join(("pbkdf2-sha256", "600000", base64.b64encode(salt).decode(), base64.b64encode(key).decode()))

    def test_operator_password_is_generated_once_hashed_and_kept(self):
        self.succeeds()
        self.assertEqual(sorted(p.name for p in self.directory.iterdir()), ["blabber-operator.password", "blabber-operator.pbkdf2"])
        password = (self.directory / "blabber-operator.password").read_text().removesuffix("\n")
        self.assertRegex(password, r"\A[0-9a-f]{64}\Z")
        _, rounds, salt, key = (self.directory / "blabber-operator.pbkdf2").read_text().removesuffix("\n").split("$")
        self.assertEqual(hashlib.pbkdf2_hmac("sha256", password.encode(), base64.b64decode(salt), int(rounds), dklen=32),
                         base64.b64decode(key))
        before = self.snapshot()
        self.assertTrue(all(mode & 0o777 == 0o600 for _, mode, _ in before.values()))
        self.assertEqual(self.directory.stat().st_mode & 0o777, 0o700)
        self.succeeds()
        self.assertEqual(before, self.snapshot())

    def test_operator_hash_is_derived_once_when_created_and_checked_at_every_later_start(self):
        spec = importlib.util.spec_from_file_location("blabber_credentials", HELPER)
        helper = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(helper)
        shared = helper.load_shared(SHARED)
        derive = hashlib.pbkdf2_hmac
        with mock.patch.object(hashlib, "pbkdf2_hmac", wraps=derive) as derivations:
            helper.provision(shared, self.directory, None, None, False, [])
            self.assertEqual(derivations.call_count, 1)
            helper.provision(shared, self.directory, None, None, False, [])
            self.assertEqual(derivations.call_count, 2)

    def test_operator_hash_mismatch_refuses_rotation(self):
        self.succeeds()
        (self.directory / "blabber-operator.password").write_text("0" * 64 + "\n")
        before = self.snapshot()
        self.refused("operator password hash mismatch: blabber; refusing rotation")
        self.assertEqual(before, self.snapshot())

    def test_operator_password_of_token_form_is_refused(self):
        self.directory.mkdir(mode=0o700)
        (self.directory / "blabber-operator.password").write_text(TOKEN + "\n")
        self.refused("invalid credential encoding: blabber-operator.password")
        self.assertFalse((self.directory / "blabber-operator.pbkdf2").exists())

    def test_explicit_operator_hash_is_checked_and_nothing_is_generated(self):
        explicit = self.write("operator.pbkdf2", self.password_hash("synthetic operator password") + "\n")
        self.succeeds("--operator-password-hash-file", explicit)
        self.assertEqual(list(self.directory.iterdir()), [])
        explicit.write_text("plaintext-password-CANARY\n")
        self.directory.rmdir()
        result = self.refused("operator.passwordHashFile: invalid operator password hash", "--operator-password-hash-file", explicit)
        self.assertNotIn("CANARY", result.stdout + result.stderr)
        self.assertFalse(self.directory.exists())

    def test_explicit_operator_hash_linked_into_the_store_is_refused(self):
        target = self.store / "0000-operator.pbkdf2"
        target.write_text(self.password_hash("synthetic operator password") + "\n")
        link = self.root / "managed-operator.pbkdf2"
        link.symlink_to(target)
        self.refused("operator.passwordHashFile: credential file resolves into the Nix store", "--operator-password-hash-file", link)
        self.assertFalse(self.directory.exists())

    def test_agent_token_is_copied_with_its_digest(self):
        source = self.write("agent.token", TOKEN + "\n")
        self.succeeds("--agent-file", source)
        self.assertEqual((self.directory / "blabber-agent.token").read_text(), TOKEN + "\n")
        self.assertEqual((self.directory / "blabber-agent.sha256").read_text(), hashlib.sha256(TOKEN.encode()).hexdigest() + "\n")
        self.assertFalse((self.directory / "blabber-operator.token").exists())

    def test_changed_or_missing_source_with_an_old_digest_is_refused_without_rotation(self):
        source = self.write("agent.token", TOKEN + "\n")
        self.succeeds("--agent-file", source)
        before = self.snapshot()
        source.write_text(OTHER_TOKEN + "\n")
        self.refused("agent token source mismatch: blabber; refusing rotation", "--agent-file", source)
        self.assertEqual(before, self.snapshot())
        source.unlink()
        self.refused("agentTokenFile: credential file not readable", "--agent-file", source)
        self.assertEqual(before, self.snapshot())

    def test_agent_source_linked_into_the_store_is_refused_before_it_is_read(self):
        target = self.store / "0000-agent.token"
        target.write_text(TOKEN + "\n")
        link = self.root / "managed-agent.token"
        link.symlink_to(target)
        self.refused("agentTokenFile: credential file resolves into the Nix store", "--agent-file", link)
        self.assertFalse(self.directory.exists())

    def test_agent_source_linked_to_a_private_file_is_accepted(self):
        target = self.write("private-agent.token", TOKEN + "\n")
        link = self.root / "managed-agent.token"
        link.symlink_to(target)
        self.succeeds("--agent-file", link)
        self.assertEqual((self.directory / "blabber-agent.token").read_text(), TOKEN + "\n")

    def test_agent_source_special_oversized_or_malformed_is_refused(self):
        fifo = self.root / "agent.fifo"
        os.mkfifo(fifo)
        self.refused("agentTokenFile: credential file is not a regular file", "--agent-file", fifo)
        for content in (TOKEN + "\n" + "x" * 100, TOKEN + "\n\n", "B" * 43 + "\n", TOKEN[:-1] + "\n", "\u00e9" * 43):
            with self.subTest(length=len(content)):
                self.refused("agentTokenFile: ", "--agent-file", self.write("agent.token", content))
        self.assertFalse(self.directory.exists())

    def test_checked_files_must_be_regular_and_outside_the_store(self):
        regular = self.write("database-password", "synthetic\n")
        self.succeeds("--check", "database.passwordFile", regular)
        stored = self.store / "0000-digest"
        stored.write_text("0" * 64 + "\n")
        link = self.root / "digest-link"
        link.symlink_to(stored)
        fifo = self.root / "digest.fifo"
        os.mkfifo(fifo)
        before = self.snapshot()
        self.refused("users.alice.tokens.laptop.tokenHashFile: credential file resolves into the Nix store",
                     "--check", "database.passwordFile", regular, "--check", "users.alice.tokens.laptop.tokenHashFile", link)
        self.refused("retrieval.embedding.credentialFile: credential file is not a regular file",
                     "--check", "retrieval.embedding.credentialFile", fifo)
        self.refused("accounts.keyFile: credential file not readable", "--check", "accounts.keyFile", self.root / "missing")
        self.assertEqual(before, self.snapshot())

    def test_a_refused_input_writes_nothing(self):
        source = self.write("agent.token", TOKEN + "\n")
        self.refused("accounts.keyFile: credential file not readable",
                     "--agent-file", source, "--accounts-key", "--check", "accounts.keyFile", self.root / "missing")
        self.assertFalse(self.directory.exists())

    def test_accounts_key_is_provisioned_once(self):
        self.succeeds("--accounts-key")
        key = self.directory / "blabber-accounts.key"
        first = (key.read_bytes(), key.stat().st_ino)
        self.assertRegex(key.read_text(), r"\A[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]\n\Z")
        self.succeeds("--accounts-key")
        self.assertEqual(first, (key.read_bytes(), key.stat().st_ino))


if __name__ == "__main__":
    unittest.main()

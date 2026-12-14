"""Expired-token refresh over a synthetic pi auth.json and a scripted token endpoint (BA).

The token-endpoint payloads are synthetic, built from the request/response
handling of pi's own xAI refresh (pi-ai auth/oauth/xai.ts).
"""

from __future__ import annotations

import base64
import json
import os
import stat
import tempfile
import time
import unittest
import urllib.parse
from datetime import datetime, timedelta, timezone
from pathlib import Path

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature

from dummy_transport import ScriptedTransport, json_response
from test_adapters import fixture
from tokemon.adapters import TOKEN_ENDPOINTS
from tokemon.adapters.claude import CLAUDE_OAUTH_CLIENT_ID, CLAUDE_OAUTH_SCOPES, CLAUDE_OAUTH_TOKEN_URL
from tokemon.adapters.google_ai_ultra import (
    GOOGLE_OAUTH_TOKEN_URL,
    GoogleAiUltraTokenEndpoint,
    GoogleOAuthClient,
    load_pi_google_oauth_client,
)
from tokemon.adapters.kimi import KIMI_OAUTH_CLIENT_ID, KIMI_OAUTH_HOST, KIMI_OAUTH_TOKEN_PATH
from tokemon.adapters.meta import MUSE_KEY_URL
from tokemon.discovery import discover_targets
from tokemon.main import _parse_args, token_policy
from tokemon.polling import query_target
from tokemon.token_refresh import KeepExpiredTokens, RefreshExpiredTokens, TokenRefreshError

TOKEN_URL = "https://auth.x.ai/oauth2/token"
USER_URL = "https://cli-chat-proxy.grok.com/v1/user?include=subscription"
BILLING_URL = "https://cli-chat-proxy.grok.com/v1/billing?format=credits"
NOW = datetime(2026, 10, 1, 12, 0, tzinfo=timezone.utc)
EXPIRED_MS = int((NOW - timedelta(days=60)).timestamp() * 1000)
VALID_MS = int((NOW + timedelta(hours=1)).timestamp() * 1000)
LOCK_WAIT_SECONDS = 0.2
ROTATED = {"access_token": "new-access", "refresh_token": "new-refresh", "expires_in": 7200}


def _entry(expires_ms: int) -> dict:
    return {"type": "oauth", "access": "old-access", "refresh": "old-refresh", "expires": expires_ms, "source": "kept"}


class TokenRefreshTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name)
        self.auth_path = self.home / ".pi" / "agent" / "auth.json"
        self.policy = RefreshExpiredTokens(TOKEN_ENDPOINTS, LOCK_WAIT_SECONDS)

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, path: Path, auth: dict) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(auth), encoding="utf-8")

    def _target(self, provider: str):
        (target,) = [t for t in discover_targets(self.home, {}) if t.provider == provider]
        return target

    def _current(self, provider: str, token_response: object):
        transport = ScriptedTransport({("POST", TOKEN_URL): token_response})
        target = self._target(provider)
        return self.policy.current(provider, target.credential, transport, NOW), transport

    def test_expired_token_is_refreshed_and_written_back(self):
        other = {"type": "api_key", "key": "or-key"}
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS), "openrouter": other})
        credential, transport = self._current("xai", json_response(200, ROTATED))

        self.assertEqual((credential.secret, credential.refresh_token), ("new-access", "new-refresh"))
        self.assertEqual(credential.expires_at, NOW + timedelta(seconds=7200) - timedelta(minutes=5))
        self.assertEqual(
            urllib.parse.parse_qs(transport.bodies[0].decode("ascii")),
            {
                "grant_type": ["refresh_token"],
                "client_id": ["b1a00492-073a-47ea-816f-4c329264a828"],
                "refresh_token": ["old-refresh"],
            },
        )
        stored = json.loads(self.auth_path.read_text(encoding="utf-8"))
        self.assertEqual(
            stored["xai"],
            {
                "type": "oauth",
                "access": "new-access",
                "refresh": "new-refresh",
                "expires": int(credential.expires_at.timestamp() * 1000),
                "source": "kept",
            },
        )
        self.assertEqual(stored["openrouter"], other)
        self.assertEqual(stat.S_IMODE(self.auth_path.stat().st_mode), 0o600)
        self.assertEqual(sorted(p.name for p in self.auth_path.parent.iterdir()), ["auth.json"])

    def test_unrotated_refresh_token_and_default_lifetime(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        credential, _ = self._current("xai", json_response(200, {"access_token": "new-access"}))
        self.assertEqual(credential.refresh_token, "old-refresh")
        self.assertEqual(credential.expires_at, NOW + timedelta(hours=1) - timedelta(minutes=5))
        self.assertEqual(json.loads(self.auth_path.read_text(encoding="utf-8"))["xai"]["refresh"], "old-refresh")

    def test_rejected_refresh_raises_and_leaves_the_file_untouched(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        rejected = json_response(400, {"error": "invalid_grant", "error_description": "token expired"})
        with self.assertRaises(TokenRefreshError) as caught:
            self._current("xai", rejected)
        self.assertIn("HTTP 400: invalid_grant: token expired", str(caught.exception))
        self.assertEqual(self.auth_path.read_bytes(), before)
        self.assertFalse((self.auth_path.parent / "auth.json.lock").exists())

    def test_response_without_access_token_raises(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        with self.assertRaises(TokenRefreshError):
            self._current("xai", json_response(200, {"refresh_token": "new-refresh"}))

    def test_valid_token_is_left_alone(self):
        self._write(self.auth_path, {"xai": _entry(VALID_MS)})
        credential, transport = self._current("xai", json_response(200, ROTATED))
        self.assertEqual(credential.secret, "old-access")
        self.assertEqual(transport.calls, [])

    def test_provider_without_token_endpoint_is_left_alone(self):
        self._write(self.auth_path, {"minimax": _entry(EXPIRED_MS)})
        credential, transport = self._current("minimax", json_response(200, ROTATED))
        self.assertEqual(credential.secret, "old-access")
        self.assertEqual(transport.calls, [])

    def test_refresh_is_the_default_and_can_be_disabled(self):
        self.assertIsInstance(token_policy(True), RefreshExpiredTokens)
        self.assertIsInstance(token_policy(False), KeepExpiredTokens)
        self.assertTrue(_parse_args([]).refresh_tokens)
        self.assertTrue(_parse_args(["--refresh-tokens"]).refresh_tokens)
        self.assertFalse(_parse_args(["--no-refresh-tokens"]).refresh_tokens)

    def test_keep_policy_never_refreshes(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        target = self._target("xai")
        transport = ScriptedTransport({})
        self.assertIs(KeepExpiredTokens().current("xai", target.credential, transport, NOW), target.credential)
        self.assertEqual(transport.calls, [])

    def test_login_refreshed_by_pi_since_discovery_is_used_as_stored(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        target = self._target("xai")
        by_pi = {"type": "oauth", "access": "pi-access", "refresh": "pi-refresh", "expires": VALID_MS}
        self._write(self.auth_path, {"xai": by_pi})
        transport = ScriptedTransport({})
        credential = self.policy.current("xai", target.credential, transport, NOW)
        self.assertEqual((credential.secret, credential.refresh_token), ("pi-access", "pi-refresh"))
        self.assertEqual(transport.calls, [])

    def test_identical_copies_in_other_agent_dirs_receive_the_new_token(self):
        copy_path = self.home / ".pi" / "other" / "auth.json"
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        self._write(copy_path, {"xai": _entry(EXPIRED_MS)})
        _, transport = self._current("xai", json_response(200, ROTATED))
        self.assertEqual(len(transport.calls), 1)
        for path in (self.auth_path, copy_path):
            self.assertEqual(json.loads(path.read_text(encoding="utf-8"))["xai"]["refresh"], "new-refresh")

    def test_lock_held_by_another_process_fails_without_refreshing(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        lock = self.auth_path.parent / "auth.json.lock"
        lock.mkdir()
        with self.assertRaises(TokenRefreshError) as caught:
            self._current("xai", TokenRefreshError("token endpoint must not be reached"))
        self.assertIn("locked", str(caught.exception))
        self.assertTrue(lock.is_dir())

    def test_stale_lock_is_taken_over(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        lock = self.auth_path.parent / "auth.json.lock"
        lock.mkdir()
        abandoned = time.time() - 60
        os.utime(lock, (abandoned, abandoned))
        credential, _ = self._current("xai", json_response(200, ROTATED))
        self.assertEqual(credential.secret, "new-access")
        self.assertFalse(lock.exists())

    def test_query_uses_the_refreshed_token_and_reports_it_unexpired(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        transport = ScriptedTransport(
            {
                ("POST", TOKEN_URL): json_response(200, ROTATED),
                ("GET", USER_URL): json_response(200, {"userId": "u-1"}),
                ("GET", BILLING_URL): json_response(200, fixture("grok_billing_credits.json")),
            }
        )
        result = query_target(self._target("xai"), transport, self.policy)
        self.assertIsNone(result.error)
        self.assertEqual(transport.headers[1]["Authorization"], "Bearer new-access")
        self.assertFalse(result.target.credential.is_expired(datetime.now(timezone.utc)))

    def test_failed_refresh_becomes_the_row_error(self):
        self._write(self.auth_path, {"xai": _entry(EXPIRED_MS)})
        transport = ScriptedTransport({("POST", TOKEN_URL): json_response(400, {"error": "invalid_grant"})})
        result = query_target(self._target("xai"), transport, self.policy)
        self.assertIn("log in to xAI again", result.error)
        self.assertEqual(transport.calls, [("POST", TOKEN_URL)])


class ClaudeTokenRefreshTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name)
        self.credentials = self.home / ".claude" / ".credentials.json"
        self.policy = RefreshExpiredTokens(TOKEN_ENDPOINTS, LOCK_WAIT_SECONDS)

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, payload: dict) -> None:
        self.credentials.parent.mkdir(parents=True, exist_ok=True)
        self.credentials.write_text(json.dumps(payload), encoding="utf-8")

    def _oauth(self, expires_ms: int, access: str = "old-access", refresh: str = "old-refresh") -> dict:
        return {
            "claudeAiOauth": {
                "accessToken": access,
                "refreshToken": refresh,
                "expiresAt": expires_ms,
                "scopes": ["user:inference"],
                "subscriptionType": "max",
            },
            "trustedDeviceToken": "keep-me",
        }

    def test_expired_token_is_refreshed_and_other_fields_kept(self):
        self._write(self._oauth(EXPIRED_MS))
        transport = ScriptedTransport(
            {("POST", CLAUDE_OAUTH_TOKEN_URL): json_response(200, {**ROTATED, "expires_in": 3600})}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "anthropic"][0]
        credential = self.policy.current("anthropic", target.credential, transport, NOW)

        self.assertEqual((credential.secret, credential.refresh_token), ("new-access", "new-refresh"))
        self.assertEqual(credential.expires_at, NOW + timedelta(seconds=3600))
        body = json.loads(transport.bodies[0])
        self.assertEqual(body["grant_type"], "refresh_token")
        self.assertEqual(body["client_id"], CLAUDE_OAUTH_CLIENT_ID)
        self.assertEqual(body["refresh_token"], "old-refresh")
        self.assertEqual(body["scope"], " ".join(CLAUDE_OAUTH_SCOPES))
        self.assertEqual(transport.headers[0]["Content-Type"], "application/json")
        stored = json.loads(self.credentials.read_text(encoding="utf-8"))
        self.assertEqual(stored["trustedDeviceToken"], "keep-me")
        self.assertEqual(stored["claudeAiOauth"]["scopes"], ["user:inference"])
        self.assertEqual(stored["claudeAiOauth"]["subscriptionType"], "max")
        self.assertEqual(stored["claudeAiOauth"]["accessToken"], "new-access")
        self.assertEqual(stat.S_IMODE(self.credentials.stat().st_mode), 0o600)

    def test_rejected_refresh_leaves_the_file_untouched(self):
        self._write(self._oauth(EXPIRED_MS))
        before = self.credentials.read_bytes()
        transport = ScriptedTransport(
            {("POST", CLAUDE_OAUTH_TOKEN_URL): json_response(403, {"error": "access_denied"})}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "anthropic"][0]
        with self.assertRaises(TokenRefreshError) as caught:
            self.policy.current("anthropic", target.credential, transport, NOW)
        self.assertIn("HTTP 403: access_denied", str(caught.exception))
        self.assertEqual(self.credentials.read_bytes(), before)

    def test_login_refreshed_since_discovery_is_adopted(self):
        self._write(self._oauth(EXPIRED_MS))
        target = [t for t in discover_targets(self.home, {}) if t.provider == "anthropic"][0]
        self._write(self._oauth(VALID_MS, access="claude-access", refresh="claude-refresh"))
        transport = ScriptedTransport({})
        credential = self.policy.current("anthropic", target.credential, transport, NOW)
        self.assertEqual((credential.secret, credential.refresh_token), ("claude-access", "claude-refresh"))
        self.assertEqual(transport.calls, [])

    def test_unrotated_refresh_token_is_kept(self):
        self._write(self._oauth(EXPIRED_MS))
        transport = ScriptedTransport(
            {
                ("POST", CLAUDE_OAUTH_TOKEN_URL): json_response(
                    200, {"access_token": "new-access", "expires_in": 3600}
                )
            }
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "anthropic"][0]
        credential = self.policy.current("anthropic", target.credential, transport, NOW)
        self.assertEqual(credential.refresh_token, "old-refresh")
        self.assertEqual(
            json.loads(self.credentials.read_text(encoding="utf-8"))["claudeAiOauth"]["refreshToken"],
            "old-refresh",
        )


class KimiTokenRefreshTests(unittest.TestCase):
    TOKEN_URL = f"{KIMI_OAUTH_HOST}{KIMI_OAUTH_TOKEN_PATH}"

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name)
        self.auth_path = self.home / ".pi" / "agent" / "auth.json"
        self.policy = RefreshExpiredTokens(TOKEN_ENDPOINTS, LOCK_WAIT_SECONDS)

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, auth: dict) -> None:
        self.auth_path.parent.mkdir(parents=True, exist_ok=True)
        self.auth_path.write_text(json.dumps(auth), encoding="utf-8")

    def test_expired_token_is_refreshed_the_way_pi_does(self):
        self._write({"kimi-coding": _entry(EXPIRED_MS), "openrouter": {"type": "api_key", "key": "kept"}})
        transport = ScriptedTransport({("POST", self.TOKEN_URL): json_response(200, ROTATED)})
        target = [t for t in discover_targets(self.home, {}) if t.provider == "kimi-coding"][0]
        credential = self.policy.current("kimi-coding", target.credential, transport, NOW)

        self.assertEqual((credential.secret, credential.refresh_token), ("new-access", "new-refresh"))
        self.assertEqual(credential.expires_at, NOW + timedelta(seconds=7200))
        self.assertEqual(
            urllib.parse.parse_qs(transport.bodies[0].decode("ascii")),
            {
                "client_id": [KIMI_OAUTH_CLIENT_ID],
                "grant_type": ["refresh_token"],
                "refresh_token": ["old-refresh"],
            },
        )
        stored = json.loads(self.auth_path.read_text(encoding="utf-8"))
        self.assertEqual(stored["kimi-coding"]["access"], "new-access")
        self.assertEqual(stored["kimi-coding"]["refresh"], "new-refresh")
        self.assertEqual(stored["kimi-coding"]["source"], "kept")
        self.assertEqual(stored["openrouter"]["key"], "kept")

    def test_response_without_rotated_refresh_token_leaves_the_file_untouched(self):
        self._write({"kimi-coding": _entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        transport = ScriptedTransport(
            {("POST", self.TOKEN_URL): json_response(200, {"access_token": "new-access", "expires_in": 3600})}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "kimi-coding"][0]
        with self.assertRaises(TokenRefreshError):
            self.policy.current("kimi-coding", target.credential, transport, NOW)
        self.assertEqual(self.auth_path.read_bytes(), before)

    def test_rejected_refresh_leaves_the_file_untouched(self):
        self._write({"kimi-coding": _entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        transport = ScriptedTransport(
            {("POST", self.TOKEN_URL): json_response(401, {"error": "invalid_grant", "error_description": "revoked"})}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "kimi-coding"][0]
        with self.assertRaises(TokenRefreshError) as caught:
            self.policy.current("kimi-coding", target.credential, transport, NOW)
        self.assertIn("HTTP 401: invalid_grant: revoked", str(caught.exception))
        self.assertEqual(self.auth_path.read_bytes(), before)


def _meta_entry(expires_ms: int) -> dict:
    return {
        "type": "oauth",
        "access": "LLM|muse|old-inference-key",
        "refresh": "dca:identity-token",
        "expires": expires_ms,
    }


class MetaTokenRefreshTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name)
        self.auth_path = self.home / ".pi" / "agent" / "auth.json"
        self.policy = RefreshExpiredTokens(TOKEN_ENDPOINTS, LOCK_WAIT_SECONDS)

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, auth: dict) -> None:
        self.auth_path.parent.mkdir(parents=True, exist_ok=True)
        self.auth_path.write_text(json.dumps(auth), encoding="utf-8")

    def test_expired_key_is_reminted_the_way_pi_does(self):
        self._write({"meta": _meta_entry(EXPIRED_MS), "openrouter": {"type": "api_key", "key": "kept"}})
        transport = ScriptedTransport(
            {("POST", MUSE_KEY_URL): json_response(200, fixture("meta_muse_key.json"))}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "meta"][0]
        credential = self.policy.current("meta", target.credential, transport, NOW)

        # the identity token is kept; only the inference key rotates
        self.assertEqual(
            (credential.secret, credential.refresh_token),
            ("LLM|muse|synthetic-inference-key", "dca:identity-token"),
        )
        self.assertEqual(credential.expires_at, NOW + timedelta(hours=24))
        self.assertEqual(transport.calls, [("POST", MUSE_KEY_URL)])
        self.assertEqual(transport.headers[0]["Authorization"], "Bearer dca:identity-token")
        self.assertEqual(transport.bodies[0], b"{}")
        stored = json.loads(self.auth_path.read_text(encoding="utf-8"))
        self.assertEqual(stored["meta"]["access"], "LLM|muse|synthetic-inference-key")
        self.assertEqual(stored["meta"]["refresh"], "dca:identity-token")
        self.assertEqual(stored["openrouter"]["key"], "kept")

    def test_response_without_api_key_leaves_the_file_untouched(self):
        self._write({"meta": _meta_entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        transport = ScriptedTransport({("POST", MUSE_KEY_URL): json_response(200, {"is_subs_active": True})})
        target = [t for t in discover_targets(self.home, {}) if t.provider == "meta"][0]
        with self.assertRaises(TokenRefreshError):
            self.policy.current("meta", target.credential, transport, NOW)
        self.assertEqual(self.auth_path.read_bytes(), before)

    def test_rejected_mint_leaves_the_file_untouched(self):
        self._write({"meta": _meta_entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        transport = ScriptedTransport({("POST", MUSE_KEY_URL): json_response(401, {"status": 401})})
        target = [t for t in discover_targets(self.home, {}) if t.provider == "meta"][0]
        with self.assertRaises(TokenRefreshError) as caught:
            self.policy.current("meta", target.credential, transport, NOW)
        self.assertIn("/login meta", str(caught.exception))
        self.assertEqual(self.auth_path.read_bytes(), before)


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(value: str) -> bytes:
    return base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))


def _generate_dpop_jwk() -> tuple[ec.EllipticCurvePrivateKey, dict[str, str]]:
    private_key = ec.generate_private_key(ec.SECP256R1())
    numbers = private_key.private_numbers()
    pub = numbers.public_numbers
    return private_key, {
        "kty": "EC",
        "crv": "P-256",
        "x": _b64url(pub.x.to_bytes(32, "big")),
        "y": _b64url(pub.y.to_bytes(32, "big")),
        "d": _b64url(numbers.private_value.to_bytes(32, "big")),
    }


def _decode_and_verify_dpop(proof: str, public_key: ec.EllipticCurvePublicKey) -> tuple[dict, dict]:
    header_b64, payload_b64, sig_b64 = proof.split(".")
    raw_sig = _b64url_decode(sig_b64)
    assert len(raw_sig) == 64, f"expected raw 64-byte R||S signature, got {len(raw_sig)}"
    der_sig = encode_dss_signature(int.from_bytes(raw_sig[:32], "big"), int.from_bytes(raw_sig[32:], "big"))
    public_key.verify(der_sig, f"{header_b64}.{payload_b64}".encode("ascii"), ec.ECDSA(hashes.SHA256()))
    return json.loads(_b64url_decode(header_b64)), json.loads(_b64url_decode(payload_b64))


TEST_GOOGLE_CLIENT = GoogleOAuthClient(client_id="test-client-id", client_secret="test-client-secret")


class GoogleAiUltraTokenRefreshTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.home = Path(self._tmp.name)
        self.auth_path = self.home / ".pi" / "agent" / "auth.json"
        self.policy = RefreshExpiredTokens(
            {**TOKEN_ENDPOINTS, "google-ai-ultra": GoogleAiUltraTokenEndpoint(lambda: TEST_GOOGLE_CLIENT)},
            LOCK_WAIT_SECONDS,
        )
        self.private_key, self.dpop_jwk = _generate_dpop_jwk()

    def tearDown(self):
        self._tmp.cleanup()

    def _write(self, auth: dict, path: Path | None = None) -> None:
        target = path or self.auth_path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(auth), encoding="utf-8")

    def _google_entry(self, expires_ms: int, dpop_nonce: str | None = None) -> dict:
        entry = {
            "type": "oauth",
            "access": "old-access",
            "refresh": "old-refresh",
            "expires": expires_ms,
            "dpopKey": dict(self.dpop_jwk),
            "source": "kept",
        }
        if dpop_nonce is not None:
            entry["dpopNonce"] = dpop_nonce
        return entry

    def test_expired_token_is_refreshed_with_valid_dpop_proof_and_persisted(self):
        copy_path = self.home / ".pi" / "other" / "auth.json"
        self._write({"google-ai-ultra": self._google_entry(EXPIRED_MS, dpop_nonce="n0"), "openrouter": {"type": "api_key", "key": "kept"}})
        self._write({"google-ai-ultra": self._google_entry(EXPIRED_MS, dpop_nonce="n0")}, path=copy_path)
        transport = ScriptedTransport(
            {
                ("POST", GOOGLE_OAUTH_TOKEN_URL): json_response(
                    200,
                    {"access_token": "new-access", "expires_in": 3599},
                    headers={"DPoP-Nonce": "n1"},
                )
            }
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "google-ai-ultra"][0]
        credential = self.policy.current("google-ai-ultra", target.credential, transport, NOW)

        self.assertEqual((credential.secret, credential.refresh_token), ("new-access", "old-refresh"))
        self.assertEqual(credential.expires_at, NOW + timedelta(seconds=3599))
        self.assertEqual(credential.dpop_nonce, "n1")
        self.assertEqual(
            urllib.parse.parse_qs(transport.bodies[0].decode("ascii")),
            {
                "grant_type": ["refresh_token"],
                "refresh_token": ["old-refresh"],
                "client_id": [TEST_GOOGLE_CLIENT.client_id],
                "client_secret": [TEST_GOOGLE_CLIENT.client_secret],
            },
        )
        header, payload = _decode_and_verify_dpop(transport.headers[0]["DPoP"], self.private_key.public_key())
        self.assertEqual(header["typ"], "dpop+jwt")
        self.assertEqual(header["alg"], "ES256")
        self.assertEqual(header["jwk"], {k: self.dpop_jwk[k] for k in ("kty", "crv", "x", "y")})
        self.assertNotIn("d", header["jwk"])
        self.assertEqual(payload["htm"], "POST")
        self.assertEqual(payload["htu"], GOOGLE_OAUTH_TOKEN_URL)
        self.assertEqual(payload["iat"], int(NOW.timestamp()))
        self.assertEqual(payload["nonce"], "n0")
        self.assertTrue(payload["jti"])

        for path in (self.auth_path, copy_path):
            stored = json.loads(path.read_text(encoding="utf-8"))["google-ai-ultra"]
            self.assertEqual(stored["access"], "new-access")
            self.assertEqual(stored["refresh"], "old-refresh")
            self.assertEqual(stored["dpopKey"], self.dpop_jwk)
            self.assertEqual(stored["dpopNonce"], "n1")
            self.assertEqual(stored["source"], "kept")
        self.assertEqual(json.loads(self.auth_path.read_text(encoding="utf-8"))["openrouter"]["key"], "kept")

    def test_retries_on_use_dpop_nonce_and_invalid_dpop_proof_clock_skew(self):
        self._write({"google-ai-ultra": self._google_entry(EXPIRED_MS)})
        server_time = NOW - timedelta(minutes=5)
        transport = ScriptedTransport(
            {
                ("POST", GOOGLE_OAUTH_TOKEN_URL): [
                    json_response(400, {"error": "use_dpop_nonce"}, headers={"DPoP-Nonce": "fresh-nonce"}),
                    json_response(
                        400,
                        {"error": "invalid_dpop_proof"},
                        headers={"Date": "Thu, 01 Oct 2026 11:55:00 GMT"},
                    ),
                    json_response(200, {"access_token": "new-access"}),
                ]
            }
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "google-ai-ultra"][0]
        credential = self.policy.current("google-ai-ultra", target.credential, transport, NOW)

        self.assertEqual(credential.secret, "new-access")
        self.assertEqual(credential.expires_at, NOW + timedelta(seconds=3599))
        self.assertEqual(credential.dpop_nonce, "fresh-nonce")
        self.assertEqual(len(transport.calls), 3)
        payloads = [_decode_and_verify_dpop(h["DPoP"], self.private_key.public_key())[1] for h in transport.headers]
        self.assertNotIn("nonce", payloads[0])
        self.assertEqual(payloads[1]["nonce"], "fresh-nonce")
        self.assertEqual(payloads[1]["iat"], int(NOW.timestamp()))
        self.assertEqual(payloads[2]["nonce"], "fresh-nonce")
        self.assertEqual(payloads[2]["iat"], int(server_time.timestamp()))
        self.assertEqual(len({p["jti"] for p in payloads}), 3)
        stored = json.loads(self.auth_path.read_text(encoding="utf-8"))["google-ai-ultra"]
        self.assertEqual(stored["dpopNonce"], "fresh-nonce")

    def test_missing_or_invalid_dpop_key_raises_without_network(self):
        _, other_jwk = _generate_dpop_jwk()
        cases = [
            {k: v for k, v in self._google_entry(EXPIRED_MS).items() if k != "dpopKey"},
            {**self._google_entry(EXPIRED_MS), "dpopKey": {**self.dpop_jwk, "crv": "P-384"}},
            {**self._google_entry(EXPIRED_MS), "dpopKey": {**self.dpop_jwk, "x": other_jwk["x"], "y": other_jwk["y"]}},
        ]
        for entry in cases:
            with self.subTest(keys=sorted(entry.keys())):
                self._write({"google-ai-ultra": entry})
                before = self.auth_path.read_bytes()
                transport = ScriptedTransport({})
                target = [t for t in discover_targets(self.home, {}) if t.provider == "google-ai-ultra"][0]
                with self.assertRaises(TokenRefreshError):
                    self.policy.current("google-ai-ultra", target.credential, transport, NOW)
                self.assertEqual(transport.calls, [])
                self.assertEqual(self.auth_path.read_bytes(), before)

    def test_invalid_grant_leaves_file_untouched(self):
        self._write({"google-ai-ultra": self._google_entry(EXPIRED_MS)})
        before = self.auth_path.read_bytes()
        transport = ScriptedTransport(
            {("POST", GOOGLE_OAUTH_TOKEN_URL): json_response(400, {"error": "invalid_grant"})}
        )
        target = [t for t in discover_targets(self.home, {}) if t.provider == "google-ai-ultra"][0]
        with self.assertRaises(TokenRefreshError) as caught:
            self.policy.current("google-ai-ultra", target.credential, transport, NOW)
        self.assertIn("/login", str(caught.exception))
        self.assertEqual(self.auth_path.read_bytes(), before)

    def test_loads_oauth_client_from_pi_installation(self):
        sdk = self.home / "pi-pkg" / "lib" / "node_modules" / "pi-monorepo"
        identity_file = sdk / "dist" / "core" / "client-identity.js"
        identity_file.parent.mkdir(parents=True, exist_ok=True)
        identity_file.write_text(
            'export const PI_GOOGLE_AI_ULTRA_CLIENT = {\n'
            '    clientId: "example-pi-client-id",\n'
            '    clientSecret: "example-pi-client-secret",\n'
            '};\n',
            encoding="utf-8",
        )
        from_env = load_pi_google_oauth_client(environ={"PI_SUBAGENTS_SDK_ROOT": str(sdk)}, which=lambda _: None)
        self.assertEqual(from_env, GoogleOAuthClient("example-pi-client-id", "example-pi-client-secret"))

        pi_bin = self.home / "pi-pkg" / "bin" / "pi"
        pi_bin.parent.mkdir(parents=True, exist_ok=True)
        pi_bin.write_text("#!/bin/sh\n", encoding="utf-8")
        from_which = load_pi_google_oauth_client(environ={}, which=lambda name: str(pi_bin) if name == "pi" else None)
        self.assertEqual(from_which, GoogleOAuthClient("example-pi-client-id", "example-pi-client-secret"))

        with self.assertRaises(TokenRefreshError):
            load_pi_google_oauth_client(environ={}, which=lambda _: None)

        identity_file.write_text("export const OTHER = {};\n", encoding="utf-8")
        with self.assertRaises(TokenRefreshError):
            load_pi_google_oauth_client(environ={"PI_SUBAGENTS_SDK_ROOT": str(sdk)}, which=lambda _: None)


if __name__ == "__main__":
    unittest.main()

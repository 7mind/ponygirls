"""Google AI Ultra plan pooled monthly allowance via the Gemini per-user quota endpoint.

Schema pinned against a live response (2026-12-14):

    GET https://generativelanguage.googleapis.com/v1alpha:getUsagePerUserQuota
        Authorization: Bearer <access_token>, Accept: application/json
        {remainingPercentage: 0..100, resetTime?: "<RFC3339>",
         modelUsages?: [{modelId: "<id>", usedPercentage: 0..100}, ...]}

    GET https://openidconnect.googleapis.com/v1/userinfo
        Authorization: Bearer <access_token>, Accept: application/json
        {sub, email?, name?, ...}

``remainingPercentage`` is the remaining share of the shared monthly third-party
coding-agent allowance, so ``used = 100 - remainingPercentage``.  Entries in
``modelUsages`` are each model's share of already-consumed allowance (not
independent per-model limits) and are surfaced in ``note`` when total usage is
above zero.  The per-model path ``/v1alpha/models/{model}:getUsagePerUserQuota``
returned ``200 {}`` on the same live login and is not queried.

OAuth access tokens are refreshed the way pi does it (pi-ai
auth/oauth/google-ai-ultra.ts):

    POST https://oauth2.googleapis.com/token
        DPoP: <ES256 JWT signed with auth.json dpopKey, raw R||S signature>
        form: grant_type=refresh_token, refresh_token, client_id, client_secret
        {access_token, refresh_token?, expires_in?}

Pi's installed Desktop app OAuth client credentials are read at runtime from
pi's ``dist/core/client-identity.js`` (via ``PI_SUBAGENTS_SDK_ROOT`` or the
``pi`` binary on ``PATH``) rather than duplicated here.

Two DPoP rejections are retried once each, in either order: ``use_dpop_nonce``
adopts the ``DPoP-Nonce`` header, and ``invalid_dpop_proof`` adopts the
``Date`` header's Unix seconds as ``iat``.  The stored expiry is the server's
without skew (pi subtracts 5 minutes on its own read path), and the newest
``dpopNonce`` is written back alongside ``access`` and ``expires``.
"""

from __future__ import annotations

import base64
import json
import os
import re
import shutil
import urllib.parse
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from math import isfinite
from pathlib import Path
from typing import Any, Callable, Mapping

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

from tokemon.adapters.common import (
    bearer_headers,
    get_json,
    optional_float,
    parse_datetime_string,
    require_object,
    top_level_keys,
)
from tokemon.credentials import Credential, CredentialKind, DpopKey
from tokemon.quota import QuotaFetchError, QuotaSnapshot, QuotaWindow
from tokemon.token_refresh import RefreshedToken, TokenRefreshError
from tokemon.transport import Transport, TransportError

GOOGLE_AI_ULTRA_USAGE_URL = "https://generativelanguage.googleapis.com/v1alpha:getUsagePerUserQuota"
GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token"
DEFAULT_ACCESS_LIFETIME_SECONDS = 3599
P256_COORDINATE_BYTES = 32
DPOP_JTI_BYTES = 24
MAX_DPOP_RETRIES = 2
WINDOW_LABEL = "monthly (1mo)"
PERCENT_MAX = 100.0
CLIENT_IDENTITY_RELPATH = Path("dist") / "core" / "client-identity.js"

_CLIENT_BLOCK_RE = re.compile(r"PI_GOOGLE_AI_ULTRA_CLIENT\s*=\s*\{(?P<body>[^}]*)\}", re.DOTALL)
_CLIENT_ID_RE = re.compile(r"""\bclientId\s*:\s*["']([^"']+)["']""")
_CLIENT_SECRET_RE = re.compile(r"""\bclientSecret\s*:\s*["']([^"']+)["']""")


@dataclass(frozen=True)
class GoogleOAuthClient:
    client_id: str
    client_secret: str


def _strict_percent(value: Any) -> float | None:
    """A finite JSON number in [0, 100]; booleans and strings are rejected."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    parsed = float(value)
    if not isfinite(parsed) or parsed < 0.0 or parsed > PERCENT_MAX:
        return None
    return parsed


def _format_share(share: float) -> str:
    return f"{int(share)}%" if share.is_integer() else f"{share:.1f}%"


def _model_usage_note(raw: Any, used: float) -> str | None:
    """Per-model share of consumed allowance, omitted when total usage is 0%."""
    if used <= 0.0 or not isinstance(raw, list):
        return None
    shares: list[tuple[str, float]] = []
    for item in raw:
        if not isinstance(item, Mapping):
            continue
        model_id = item.get("modelId")
        share = _strict_percent(item.get("usedPercentage"))
        if not isinstance(model_id, str) or not model_id.strip() or share is None:
            continue
        rounded = round(share, 1)
        if rounded > 0.0:
            shares.append((model_id.strip(), rounded))
    if not shares:
        return None
    shares.sort(key=lambda pair: (-pair[1], pair[0]))
    return ", ".join(f"{model_id} {_format_share(share)}" for model_id, share in shares)


def _identity(headers: Mapping[str, str], transport: Transport) -> str | None:
    """Account email/name from Google OIDC userinfo; failures must not hide usage."""
    try:
        _, payload = get_json(transport, GOOGLE_USERINFO_URL, headers)
    except (QuotaFetchError, TransportError):
        return None
    if not isinstance(payload, Mapping):
        return None
    email = payload.get("email")
    name = payload.get("name")
    if isinstance(email, str) and email:
        return email
    if isinstance(name, str) and name:
        return name
    return None


class GoogleAiUltraQuota:
    def fetch(self, credential: Credential, transport: Transport) -> QuotaSnapshot:
        if credential.kind is not CredentialKind.OAUTH:
            return QuotaSnapshot(plan_name=None, identity=None, windows=(), note="API key: no plan quota endpoint")
        headers = {**bearer_headers(credential), "Accept": "application/json"}
        _, payload = get_json(transport, GOOGLE_AI_ULTRA_USAGE_URL, headers)
        body = require_object(payload, "google-ai-ultra usage")

        if "remainingPercentage" not in body:
            raise QuotaFetchError(
                f"google-ai-ultra usage: no recognizable quota data (top-level keys: {top_level_keys(body)})"
            )
        remaining = _strict_percent(body.get("remainingPercentage"))
        if remaining is None:
            raise QuotaFetchError(
                f"google-ai-ultra usage: invalid remainingPercentage: {body.get('remainingPercentage')!r}"
            )
        used = round(PERCENT_MAX - remaining, 1)
        if used == 0.0:
            used = 0.0
        window = QuotaWindow(
            name=WINDOW_LABEL,
            used=used,
            limit=PERCENT_MAX,
            unit="%",
            resets_at=parse_datetime_string(body.get("resetTime")),
        )
        return QuotaSnapshot(
            plan_name=None,
            identity=_identity(headers, transport),
            windows=(window,),
            note=_model_usage_note(body.get("modelUsages"), used),
        )


def _b64url_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(value: str) -> bytes:
    raw = value.encode("ascii")
    padding = b"=" * (-len(raw) % 4)
    return base64.b64decode(raw + padding, altchars=b"-_", validate=True)


def _load_dpop_private_key(key: DpopKey) -> ec.EllipticCurvePrivateKey:
    if key.kty != "EC" or key.crv != "P-256":
        raise TokenRefreshError(
            f"Google AI Ultra DPoP key must be EC P-256 (got {key.kty}/{key.crv}) — run /login in pi"
        )
    try:
        x_bytes = _b64url_decode(key.x)
        y_bytes = _b64url_decode(key.y)
        d_bytes = _b64url_decode(key.d)
        if (
            len(x_bytes) != P256_COORDINATE_BYTES
            or len(y_bytes) != P256_COORDINATE_BYTES
            or len(d_bytes) != P256_COORDINATE_BYTES
        ):
            raise ValueError("P-256 JWK coordinate must be 32 bytes")
        numbers = ec.EllipticCurvePrivateNumbers(
            private_value=int.from_bytes(d_bytes, "big"),
            public_numbers=ec.EllipticCurvePublicNumbers(
                x=int.from_bytes(x_bytes, "big"),
                y=int.from_bytes(y_bytes, "big"),
                curve=ec.SECP256R1(),
            ),
        )
        private_key = numbers.private_key()
        derived = private_key.public_key().public_numbers()
        if (derived.x, derived.y) != (numbers.public_numbers.x, numbers.public_numbers.y):
            raise ValueError("DPoP public coordinates do not match private key")
        return private_key
    except (ValueError, UnicodeEncodeError) as exc:
        raise TokenRefreshError(f"Google AI Ultra sign-in has an invalid DPoP key ({exc}) — run /login in pi") from exc


def _create_dpop_proof(
    key: DpopKey,
    private_key: ec.EllipticCurvePrivateKey,
    iat: int,
    nonce: str | None,
) -> str:
    header = {
        "typ": "dpop+jwt",
        "alg": "ES256",
        "jwk": {"kty": key.kty, "crv": key.crv, "x": key.x, "y": key.y},
    }
    payload: dict[str, Any] = {
        "jti": _b64url_encode(os.urandom(DPOP_JTI_BYTES)),
        "htm": "POST",
        "htu": GOOGLE_OAUTH_TOKEN_URL,
        "iat": iat,
    }
    if nonce is not None:
        payload["nonce"] = nonce
    signing_input = (
        f"{_b64url_encode(json.dumps(header, separators=(',', ':')).encode('utf-8'))}"
        f".{_b64url_encode(json.dumps(payload, separators=(',', ':')).encode('utf-8'))}"
    )
    der_signature = private_key.sign(signing_input.encode("ascii"), ec.ECDSA(hashes.SHA256()))
    r, s = decode_dss_signature(der_signature)
    raw_signature = r.to_bytes(P256_COORDINATE_BYTES, "big") + s.to_bytes(P256_COORDINATE_BYTES, "big")
    return f"{signing_input}.{_b64url_encode(raw_signature)}"


def _parse_server_time(date_header: str | None) -> int | None:
    if not date_header:
        return None
    try:
        parsed = parsedate_to_datetime(date_header.strip())
    except (TypeError, ValueError):
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return int(parsed.timestamp())


def _oauth_error(body: Any) -> str:
    if not isinstance(body, Mapping):
        return ""
    parts = [body.get("error"), body.get("error_description")]
    present = [part for part in parts if isinstance(part, str) and part]
    return ": " + ": ".join(present) if present else ""


def _parse_pi_oauth_client(source: str, origin: Path) -> GoogleOAuthClient:
    block = _CLIENT_BLOCK_RE.search(source)
    if block is None:
        raise TokenRefreshError(f"Google AI Ultra token refresh: PI_GOOGLE_AI_ULTRA_CLIENT not found in {origin}")
    body = block.group("body")
    client_id = _CLIENT_ID_RE.search(body)
    client_secret = _CLIENT_SECRET_RE.search(body)
    if client_id is None or client_secret is None:
        raise TokenRefreshError(f"Google AI Ultra token refresh: incomplete PI_GOOGLE_AI_ULTRA_CLIENT in {origin}")
    return GoogleOAuthClient(client_id=client_id.group(1), client_secret=client_secret.group(1))


def _locate_pi_client_identity(
    environ: Mapping[str, str] | None = None,
    which: Callable[[str], str | None] = shutil.which,
) -> Path | None:
    env = os.environ if environ is None else environ
    candidates: list[Path] = []
    sdk_root = env.get("PI_SUBAGENTS_SDK_ROOT")
    if sdk_root:
        candidates.append(Path(sdk_root) / CLIENT_IDENTITY_RELPATH)
    pi_path = which("pi")
    if pi_path:
        resolved = Path(os.path.realpath(pi_path))
        prefix = resolved.parent.parent
        candidates.extend(
            (
                prefix / "lib" / "node_modules" / "pi-monorepo" / CLIENT_IDENTITY_RELPATH,
                prefix / "lib" / "node_modules" / "@earendil-works" / "pi-coding-agent" / CLIENT_IDENTITY_RELPATH,
                resolved.parent / "core" / "client-identity.js",
            )
        )
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def load_pi_google_oauth_client(
    environ: Mapping[str, str] | None = None,
    which: Callable[[str], str | None] = shutil.which,
) -> GoogleOAuthClient:
    """Read Pi's Google AI Ultra Desktop OAuth client from the installed pi package."""
    path = _locate_pi_client_identity(environ=environ, which=which)
    if path is None:
        raise TokenRefreshError(
            "Google AI Ultra token refresh: cannot locate pi's client-identity.js (pi not found on PATH)"
        )
    try:
        source = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise TokenRefreshError(f"Google AI Ultra token refresh: unreadable {path}: {exc}") from exc
    return _parse_pi_oauth_client(source, path)


def _post_refresh(
    refresh_token: str,
    client: GoogleOAuthClient,
    key: DpopKey,
    private_key: ec.EllipticCurvePrivateKey,
    iat: int,
    nonce: str | None,
    transport: Transport,
) -> tuple[int, Any, str | None, int | None]:
    proof = _create_dpop_proof(key, private_key, iat=iat, nonce=nonce)
    form = {
        "grant_type": "refresh_token",
        "refresh_token": refresh_token,
        "client_id": client.client_id,
        "client_secret": client.client_secret,
    }
    headers = {
        "Content-Type": "application/x-www-form-urlencoded",
        "Accept": "application/json",
        "DPoP": proof,
    }
    response = transport.request(
        "POST", GOOGLE_OAUTH_TOKEN_URL, headers, urllib.parse.urlencode(form).encode("ascii")
    )
    try:
        body = response.json()
    except TransportError:
        body = None
    return response.status, body, response.header("dpop-nonce"), _parse_server_time(response.header("date"))


class GoogleAiUltraTokenEndpoint:
    def __init__(self, client_loader: Callable[[], GoogleOAuthClient] = load_pi_google_oauth_client) -> None:
        self._client_loader = client_loader

    def refresh(self, credential: Credential, transport: Transport, now: datetime) -> RefreshedToken:
        if not credential.refresh_token:
            raise TokenRefreshError("Google AI Ultra sign-in has no refresh token — run /login in pi")
        if credential.dpop_key is None:
            raise TokenRefreshError("Google AI Ultra sign-in has no DPoP key — run /login in pi")
        key = credential.dpop_key
        private_key = _load_dpop_private_key(key)
        client = self._client_loader()
        nonce = credential.dpop_nonce
        iat = int(now.timestamp())
        used_server_time = False

        status, body, resp_nonce, server_time = _post_refresh(
            credential.refresh_token, client, key, private_key, iat, nonce, transport
        )
        for _ in range(MAX_DPOP_RETRIES):
            error = body.get("error") if isinstance(body, Mapping) else None
            if error == "use_dpop_nonce" and resp_nonce and nonce != resp_nonce:
                nonce = resp_nonce
            elif error == "invalid_dpop_proof" and not used_server_time and server_time is not None:
                iat = server_time
                used_server_time = True
            else:
                break
            status, body, resp_nonce, server_time = _post_refresh(
                credential.refresh_token, client, key, private_key, iat, nonce, transport
            )

        error = body.get("error") if isinstance(body, Mapping) else None
        if status != 200 or not isinstance(body, Mapping) or not isinstance(body.get("access_token"), str) or not body["access_token"]:
            if error in ("invalid_grant", "unauthorized_client"):
                raise TokenRefreshError("Google AI Ultra sign-in is no longer valid — run /login in pi")
            raise TokenRefreshError(
                f"Google AI Ultra token refresh rejected (HTTP {status}{_oauth_error(body)}) — run /login in pi"
            )

        seconds = float(DEFAULT_ACCESS_LIFETIME_SECONDS)
        if "expires_in" in body:
            parsed_seconds = optional_float(body["expires_in"])
            if parsed_seconds is None or not isfinite(parsed_seconds) or parsed_seconds <= 0:
                raise TokenRefreshError(f"Google AI Ultra token refresh: invalid expires_in {body['expires_in']!r}")
            seconds = parsed_seconds
        rotated = body.get("refresh_token")
        next_refresh = rotated if isinstance(rotated, str) and rotated else credential.refresh_token
        return RefreshedToken(
            access=body["access_token"],
            refresh=next_refresh,
            expires_at=now + timedelta(seconds=seconds),
            dpop_nonce=resp_nonce or nonce,
        )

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

Google binds refresh tokens to a per-machine DPoP key and approves each OAuth
client per app, so standalone tokemon queries read-only with the stored access
token and leaves renewal to pi (which refreshes through its approved client).
"""

from __future__ import annotations

from math import isfinite
from typing import Any, Mapping

from tokemon.adapters.common import (
    bearer_headers,
    get_json,
    parse_datetime_string,
    require_object,
    top_level_keys,
)
from tokemon.credentials import Credential, CredentialKind
from tokemon.quota import QuotaFetchError, QuotaSnapshot, QuotaWindow
from tokemon.transport import Transport, TransportError

GOOGLE_AI_ULTRA_USAGE_URL = "https://generativelanguage.googleapis.com/v1alpha:getUsagePerUserQuota"
GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
WINDOW_LABEL = "monthly (1mo)"
PERCENT_MAX = 100.0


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

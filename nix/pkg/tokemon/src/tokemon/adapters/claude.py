"""Claude subscription (Claude Code / claude.ai OAuth) quota via the OAuth usage endpoint.

Only OAuth access tokens work here; Anthropic API keys have no plan quota and
are reported with a note.  Schemas pinned against live responses (2026-09-29):

    GET /api/oauth/usage:
        limits: [{kind: "session" | "weekly_all" | "weekly_scoped",
                  group, percent, severity, resets_at, is_active,
                  scope: {model: {id, display_name}, surface} | null}, ...]
        five_hour, seven_day, seven_day_opus, ...: {utilization, resets_at, ...} | null
        spend: {enabled, disabled_reason,
                used: {amount_minor, currency, exponent}, limit: <same> | null, ...}
        extra_usage, ...
    GET /api/oauth/profile:
        account: {email, ...}
        organization: {organization_type, rate_limit_tier, ...}

The ``limits`` list names rolling windows explicitly. When it yields no
windows, legacy ``five_hour`` / ``seven_day`` and Opus/Sonnet fields are used.
Enabled ``spend`` is extra usage billed in the account's currency; legacy
``extra_usage`` (cents) is a fallback, never an additional spend row. Enterprise
profiles without monetary spend receive an explicit unavailable note, not an
invented zero or unlimited allowance.
"""

from __future__ import annotations

import json
from datetime import datetime, timedelta
from typing import Any, Mapping

from tokemon.adapters.common import (
    bearer_headers,
    get_json,
    optional_float,
    optional_nonnegative_float,
    parse_datetime_string,
    require_object,
    top_level_keys,
)
from tokemon.credentials import Credential, CredentialKind
from tokemon.quota import QuotaFetchError, QuotaSnapshot, QuotaWindow, RateLimitedError
from tokemon.token_refresh import RefreshedToken, TokenRefreshError
from tokemon.transport import Transport, TransportError

ANTHROPIC_OAUTH_API = "https://api.anthropic.com/api/oauth"
USAGE_PATH = "/usage"
PROFILE_PATH = "/profile"

# Claude Code 2.1.285 refreshes with JSON POST to TOKEN_URL (function Gce):
# {grant_type, refresh_token, client_id, scope}. The scope list is HXe() with
# PLUGINS_SCOPE_REGISTERED set. expires_in is seconds; a missing refresh_token
# means the old one was not rotated. The stored expiry is the server's, not
# skewed: writing an early expiry would make Claude Code refresh early too.
CLAUDE_OAUTH_TOKEN_URL = "https://platform.claude.com/v1/oauth/token"
CLAUDE_OAUTH_CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"
CLAUDE_OAUTH_SCOPES = (
    "user:profile",
    "user:inference",
    "user:sessions:claude_code",
    "user:mcp_servers",
    "user:file_upload",
    "user:plugins",
)

CENTS_PER_UNIT = 100.0
ENTERPRISE_ORGANIZATION_TYPES = {"enterprise", "claude_enterprise"}

LIMIT_KIND_LABELS: Mapping[str, str] = {
    "session": "session (5h)",
    "weekly_all": "weekly (7d)",
    "weekly_scoped": "weekly (7d)",
}


def _scope_label(scope: Any) -> str | None:
    if not isinstance(scope, Mapping):
        return None
    model = scope.get("model")
    if isinstance(model, Mapping) and isinstance(model.get("display_name"), str):
        return model["display_name"]
    surface = scope.get("surface")
    return surface if isinstance(surface, str) else None


def _limit_window(node: Any) -> QuotaWindow | None:
    if not isinstance(node, Mapping):
        return None
    percent = optional_float(node.get("percent"))
    kind = node.get("kind")
    if percent is None or not isinstance(kind, str):
        return None
    name = LIMIT_KIND_LABELS.get(kind, kind)
    scope = _scope_label(node.get("scope"))
    if scope is not None:
        name = f"{name} {scope}"
    return QuotaWindow(
        name=name,
        used=percent,
        limit=100.0,
        unit="%",
        resets_at=parse_datetime_string(node.get("resets_at")),
    )


def _money(node: Any) -> tuple[float, str] | None:
    if not isinstance(node, Mapping):
        return None
    amount_minor = optional_nonnegative_float(node.get("amount_minor"))
    exponent = optional_nonnegative_float(node.get("exponent"))
    currency = node.get("currency")
    if (
        amount_minor is None or exponent is None or not exponent.is_integer()
        or not isinstance(currency, str) or not currency
    ):
        return None
    try:
        return amount_minor / 10**exponent, currency
    except OverflowError:
        return None


def _extra_usage(spend: Any) -> tuple[QuotaWindow | None, str | None]:
    """Return (window, note) for the extra-usage spend object."""
    if not isinstance(spend, Mapping):
        return None, None
    if spend.get("enabled") is not True:
        return None, None
    used = _money(spend.get("used"))
    if used is None:
        return None, None
    limit = _money(spend.get("limit"))
    window = QuotaWindow(
        name="extra usage",
        used=used[0],
        limit=limit[0] if limit is not None and limit[1] == used[1] else None,
        unit=used[1],
        resets_at=parse_datetime_string(spend.get("resets_at")),
    )
    return window, None


def _legacy_extra_usage(extra: Any) -> QuotaWindow | None:
    if not isinstance(extra, Mapping) or extra.get("is_enabled") is not True:
        return None
    used = optional_nonnegative_float(extra.get("used_credits"))
    if used is None:
        return None
    limit = optional_nonnegative_float(extra.get("monthly_limit"))
    currency = extra.get("currency")
    return QuotaWindow(
        name="extra usage",
        used=used / CENTS_PER_UNIT,
        limit=limit / CENTS_PER_UNIT if limit is not None else None,
        unit=currency if isinstance(currency, str) and currency else "USD",
        resets_at=parse_datetime_string(extra.get("resets_at")),
    )


class ClaudeQuota:
    def fetch(self, credential: Credential, transport: Transport) -> QuotaSnapshot:
        if credential.kind is not CredentialKind.OAUTH:
            return QuotaSnapshot(plan_name=None, identity=None, windows=(), note="API key: no plan quota endpoint")
        headers = bearer_headers(credential)
        usage_response, usage_payload = get_json(transport, f"{ANTHROPIC_OAUTH_API}{USAGE_PATH}", headers)
        usage = require_object(usage_payload, "claude usage")
        profile: Mapping[str, Any] = {}
        profile_note = None
        try:
            _, profile_payload = get_json(transport, f"{ANTHROPIC_OAUTH_API}{PROFILE_PATH}", headers)
            profile = require_object(profile_payload, "claude profile")
        except (QuotaFetchError, RateLimitedError, TransportError) as exc:
            profile_note = f"profile unavailable: {exc}"

        limits = usage.get("limits")
        parsed = [_limit_window(node) for node in limits] if isinstance(limits, list) else []
        present = tuple(window for window in parsed if window is not None)
        if not present:
            legacy_limits = []
            for key, kind, model in (
                ("five_hour", "session", None),
                ("seven_day", "weekly_all", None),
                ("seven_day_opus", "weekly_scoped", "Opus"),
                ("seven_day_sonnet", "weekly_scoped", "Sonnet"),
            ):
                node = usage.get(key)
                if isinstance(node, Mapping):
                    legacy_limits.append(_limit_window({
                        "kind": kind,
                        "percent": optional_nonnegative_float(node.get("utilization")),
                        "resets_at": node.get("resets_at"),
                        "scope": {"model": {"display_name": model}} if model is not None else None,
                    }))
            present = tuple(window for window in legacy_limits if window is not None)
        extra_window, note = _extra_usage(usage.get("spend"))
        if extra_window is None:
            extra_window = _legacy_extra_usage(usage.get("extra_usage"))
        if extra_window is not None:
            present = (*present, extra_window)

        account = profile.get("account")
        organization = profile.get("organization")
        email = account.get("email") if isinstance(account, Mapping) else None
        plan = organization.get("organization_type") if isinstance(organization, Mapping) else None
        enterprise = isinstance(plan, str) and plan in ENTERPRISE_ORGANIZATION_TYPES
        if enterprise and extra_window is None:
            note = "enterprise spend unavailable through OAuth"
        if not present and not enterprise:
            raise QuotaFetchError(f"claude usage: no recognizable quota data (top-level keys: {top_level_keys(usage)})")
        return QuotaSnapshot(
            plan_name=plan if isinstance(plan, str) else None,
            identity=email if isinstance(email, str) else None,
            windows=present,
            note=" · ".join(part for part in (note, profile_note) if part) or None,
            fetched_at=usage_response.fetched_at,
            cached=usage_response.cached,
        )


def _oauth_error(body: Any) -> str:
    if not isinstance(body, Mapping):
        return ""
    error = body.get("error")
    if isinstance(error, str) and error:
        description = body.get("error_description")
        if isinstance(description, str) and description:
            return f": {error}: {description}"
        return f": {error}"
    if isinstance(error, Mapping):
        message = error.get("message")
        if isinstance(message, str) and message:
            return f": {message}"
    return ""


class ClaudeTokenEndpoint:
    def refresh(self, credential: Credential, transport: Transport, now: datetime) -> RefreshedToken:
        if not credential.refresh_token:
            raise TokenRefreshError("Claude token refresh: credential has no refresh token")
        refresh_token = credential.refresh_token
        payload = {
            "grant_type": "refresh_token",
            "refresh_token": refresh_token,
            "client_id": CLAUDE_OAUTH_CLIENT_ID,
            "scope": " ".join(CLAUDE_OAUTH_SCOPES),
        }
        headers = {"Accept": "application/json", "Content-Type": "application/json"}
        response = transport.request(
            "POST", CLAUDE_OAUTH_TOKEN_URL, headers, json.dumps(payload).encode("utf-8")
        )
        try:
            body = response.json()
        except TransportError:
            body = None
        if response.status != 200:
            detail = _oauth_error(body)
            raise TokenRefreshError(
                f"Claude token refresh rejected (HTTP {response.status}{detail}) — log in to Claude Code again"
            )
        if not isinstance(body, Mapping):
            raise TokenRefreshError("Claude token refresh: response is not a JSON object")
        access = body.get("access_token")
        if not isinstance(access, str) or not access:
            raise TokenRefreshError(f"Claude token refresh: no access_token (keys: {top_level_keys(body)})")
        seconds = optional_float(body.get("expires_in"))
        if seconds is None or seconds <= 0:
            raise TokenRefreshError(f"Claude token refresh: invalid expires_in {body.get('expires_in')!r}")
        rotated = body.get("refresh_token")
        return RefreshedToken(
            access=access,
            refresh=rotated if isinstance(rotated, str) and rotated else refresh_token,
            expires_at=now + timedelta(seconds=seconds),
        )

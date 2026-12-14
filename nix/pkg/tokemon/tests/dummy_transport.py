"""Hand-written dummy Transport (dual-tests pattern) with a routing table."""

from __future__ import annotations

from typing import Mapping

from tokemon.transport import HttpResponse, TransportError


class ScriptedTransport:
    """In-memory Transport: routes (method, url) -> HttpResponse or exception."""

    def __init__(self, routes: Mapping[tuple[str, str], object]) -> None:
        self._routes = dict(routes)
        self.calls: list[tuple[str, str]] = []
        self.headers: list[dict[str, str]] = []
        self.bodies: list[bytes | None] = []

    def request(self, method: str, url: str, headers: Mapping[str, str], body: bytes | None) -> HttpResponse:
        self.calls.append((method, url))
        self.headers.append(dict(headers))
        self.bodies.append(body)
        outcome = self._routes.get((method, url))
        if outcome is None:
            raise TransportError(f"no scripted route for {method} {url}")
        if isinstance(outcome, list):
            if not outcome:
                raise TransportError(f"no remaining scripted responses for {method} {url}")
            outcome = outcome.pop(0)
        if isinstance(outcome, Exception):
            raise outcome
        assert isinstance(outcome, HttpResponse)
        return outcome


def json_response(
    status: int,
    payload: object,
    headers: Mapping[str, str] | tuple[tuple[str, str], ...] = (),
) -> HttpResponse:
    import json

    header_items = tuple(headers.items()) if isinstance(headers, Mapping) else tuple(headers)
    return HttpResponse(
        status=status,
        body=json.dumps(payload).encode("utf-8"),
        retry_after=None,
        headers=header_items,
    )

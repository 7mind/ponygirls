"""An internal artifact's own address, and an address of the old form, in real Chromium against the real server
(CONTRACT §7.3.2). What the flow rests on is observed, request by request, in the browser's own network capture: the
session cookie withheld from the navigation to the dashboard that another site started and sent with the dashboard's
own requests; the grant cookie set by the answer to the dashboard's form and sent with the navigations after it; the
form's target, origin and referrer. "separate" has the artifacts on another site than the API origin, "sibling" on
the same site."""
import base64
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import unittest
import urllib.parse

import browser_fixtures as bf

PAGE = b"<!doctype html><title>loading</title><script>document.title='LINK-OK:'+location.pathname</script>"
FILES = {"index.html": PAGE, "nested/page.html": PAGE}
NESTED = "/nested/page.html"
SESSION = "manure-dev"
GRANT = "mgrant-dev"
ARRIVED = "t => location.href === t && document.title === 'LINK-OK:' + location.pathname"
ADD_LINK = ("url => { const a = document.createElement('a'); a.id = 'link'; a.href = url; a.textContent = 'Open';"
            " document.body.appendChild(a); return location.origin; }")
SIGN_IN_SHOWN = "() => document.querySelector('[data-account-login] input[name=login]') !== null"


def origin_of(url):
    parts = urllib.parse.urlsplit(url)
    return parts.scheme + "://" + parts.netloc


def sign_in(fix):
    return [{"op": "fill", "selector": "[data-account-login] input[name=login]", "value": fix.identity.login},
            {"op": "fill", "selector": "[data-account-login] input[name=password]", "value": fix.identity.password},
            {"op": "click", "selector": "[data-account-login] button[type=submit]"}]


def signed_in(fix):
    return [{"op": "goto", "url": fix.api_base + "/"}] + sign_in(fix) + [
        {"op": "waitForText", "selector": "#list-status", "contains": "loaded"}]


def third_site(fix):
    """A document of a site that is neither the API origin's nor an artifact's: the server's refusal of a host it does
    not serve, as the path-mode case uses it."""
    return "http://localhost:%d/" % urllib.parse.urlsplit(fix.api_base).port


def clicked_on(page, target):
    return [{"op": "goto", "url": page}, {"op": "eval", "fn": ADD_LINK, "arg": target}, {"op": "click", "selector": "#link"}]


def arrived(target):
    return {"op": "waitForEval", "fn": ARRIVED, "arg": target}


def open_address(fix, artifact_id, continuation):
    return fix.api_base + "/?open=" + artifact_id + "&next=" + urllib.parse.quote(continuation, safe="")


def responses_log(out):
    return next(entry["responses"] for entry in out if entry.get("op") == "responses")


class Links:
    suffix_mode = "separate"

    @classmethod
    def setUpClass(cls):
        cls.fix = bf.start_server(suffix_mode=cls.suffix_mode)
        cls.api = cls.fix.api_base

    @classmethod
    def tearDownClass(cls):
        cls.fix.close()

    def artifact(self, visibility="internal", files=FILES):
        created = bf.upload_fixture(self.fix, name="linked", kind="dir", visibility=visibility, files=files)
        created["origin"] = origin_of(bf.content_url_for(self.fix, created["artifact_id"]))
        return created

    def run_checked(self, steps, **options):
        out = bf.run_steps(steps, **options)
        failed = [entry for entry in out if not entry["ok"]]
        self.assertEqual(failed, [], [entry for entry in out if entry["op"] in ("console", "pageerrors")])
        return out

    def flow_from(self, out, first_url):
        """The captured requests from the first one for `first_url` on."""
        requests = bf.requests_log(out)
        start = next(index for index, request in enumerate(requests) if request["url"] == first_url)
        return requests[start:]

    def commands(self, requests, name):
        return [request for request in requests if request.get("command") == name]

    def assert_flow(self, out, item, first_url, *, initiated_elsewhere, loads=1):
        """The requests of one flow to the page NESTED of `item`, as the design has them. loads: how often the
        dashboard's page is loaded at the open address (a password sign-in loads it again)."""
        fix, api, host = self.fix, self.api, item["origin"]
        target = host + NESTED
        flow = self.flow_from(out, first_url)
        # The flow ends with the page: the second request for it (the first is led to the dashboard).
        flow = flow[:[index for index, request in enumerate(flow) if request["url"] == target][1] + 1]
        opened = [request for request in flow if request["url"].startswith(api + "/?")]
        self.assertEqual([request["url"] for request in opened], [open_address(fix, item["artifact_id"], NESTED)] * loads)
        if initiated_elsewhere:
            # A signed-in browser, and a navigation that another site started: the session cookie exists and is withheld.
            self.assertNotIn(SESSION, opened[0]["cookieNames"])
            self.assertIn(SESSION, opened[0].get("blockedCookieNames", []), opened[0])
        granted = self.commands(flow, "CreateGrant")
        self.assertEqual(len(granted), 1, [request["url"] for request in flow])
        # The dashboard's own request carries the session cookie that its navigation did not.
        self.assertIn(SESSION, granted[0]["cookieNames"])
        forms = [request for request in flow if request["method"] == "POST" and request["url"].startswith(host)]
        self.assertEqual([request["url"] for request in forms], [host + "/__manure/grant"])
        self.assertEqual(forms[0]["origin"], api)
        referer = next((value for name, value in forms[0]["headers"].items() if name.lower() == "referer"), None)
        self.assertIn(referer, (None, api + "/"))
        # The cookie that the form's answer set is sent with the two navigations after it.
        after = flow[flow.index(forms[0]) + 1:]
        continued = [request for request in after if request["url"] == host + "/__manure/continue" + NESTED]
        landed = [request for request in after if request["url"] == target]
        self.assertEqual((len(continued), len(landed)), (1, 1), [request["url"] for request in after])
        self.assertIn(GRANT, continued[0]["cookieNames"])
        self.assertIn(GRANT, landed[0]["cookieNames"])
        statuses = {(response["method"], response["url"]): response["status"] for response in responses_log(out)
                    if response["requestId"] in {request["requestId"] for request in flow}}
        self.assertEqual((statuses[("POST", host + "/__manure/grant")], statuses[("GET", host + "/__manure/continue" + NESTED)],
                          statuses[("GET", target)]), (303, 303, 200))
        # No address of the flow holds anything but the id and the path; no secret can be in one.
        for request in flow:
            address = urllib.parse.urlsplit(request["url"])
            self.assertTrue(address.query == "" or request["url"] == opened[0]["url"], request["url"])
            sent_from = next((value for name, value in request["headers"].items() if name.lower() == "referer"), "")
            self.assertNotIn("?", sent_from, request["url"])
        # The session cookie goes to no request of an artifact's host.
        for request in bf.requests_log(out):
            if request["url"].startswith(host):
                self.assertNotIn(SESSION, request["cookieNames"], request["url"])
        cookies = next(entry["cookies"] for entry in out if entry.get("op") == "cookies")
        grant = next(cookie for cookie in cookies if cookie["name"] == GRANT)
        self.assertEqual((grant["domain"], grant["path"], grant["httpOnly"], grant["sameSite"]),
                         (urllib.parse.urlsplit(host).hostname, "/", True, "Lax"))
        bf.assert_no_secrets_in_request_urls(self, out, [grant["value"], fix.identity.token])
        blocked = [message for entry in out if entry.get("op") == "console" for message in entry["messages"]
                   if "Content Security Policy" in message]
        self.assertEqual(blocked, [])
        return opened[0]

    def test_signed_in_link_clicked_on_a_third_site(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        out = self.run_checked(signed_in(self.fix) + clicked_on(third_site(self.fix), target) + [
            arrived(target), {"op": "cookies", "urls": [target]}])
        self.assert_flow(out, item, target, initiated_elsewhere=True)

    def test_signed_in_address_without_an_initiator(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        out = self.run_checked(signed_in(self.fix) + [{"op": "goto", "url": target}, arrived(target),
                                                      {"op": "cookies", "urls": [target]}])
        opened = self.assert_flow(out, item, target, initiated_elsewhere=False)
        print("# %s: the navigation to the open address of a typed address %s the session cookie"
              % (self.suffix_mode, "carried" if SESSION in opened["cookieNames"] else "did not carry"))

    def test_signed_out_then_password(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        out = self.run_checked(clicked_on(third_site(self.fix), target) + [{"op": "waitForEval", "fn": SIGN_IN_SHOWN}] +
                               sign_in(self.fix) + [arrived(target), {"op": "cookies", "urls": [target]}])
        flow = self.flow_from(out, target)
        login = next(index for index, request in enumerate(flow) if request["url"] == self.api + "/api/account/v1/login")
        # Before a session exists nothing is asked about the artifact.
        self.assertEqual([request["command"] for request in flow[:login] if request.get("command") in ("GetArtifact", "CreateGrant")], [])
        self.assertEqual([request["url"] for request in flow[1:login] if item["artifact_id"] in request["url"]],
                         [open_address(self.fix, item["artifact_id"], NESTED)])
        # The sign-in loads the page again, at the address that kept the request.
        self.assert_flow(out, item, target, initiated_elsewhere=False, loads=2)


class SeparateLinks(Links, unittest.TestCase):
    suffix_mode = "separate"

    def test_open_link_of_the_dashboard_is_as_it_was(self):
        item = self.artifact()
        out = self.run_checked(signed_in(self.fix) + [
            {"op": "clickPopup", "selector": '[data-action=open][data-artifact-id="%s"]' % item["artifact_id"]},
            arrived(item["origin"] + "/")])
        to_host = [(request["method"], urllib.parse.urlsplit(request["url"]).path) for request in bf.requests_log(out)
                   if request["url"].startswith(item["origin"])]
        # The form without `next` is answered with the root: nothing passes the continuation route.
        self.assertEqual(to_host[:2], [("POST", "/__manure/grant"), ("GET", "/")])
        self.assertEqual([path for _, path in to_host if path.startswith("/__manure/continue")], [])

    def test_grant_cookie_withheld_ends_on_the_page_of_the_continuation_route(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        stopped = ("() => location.pathname === '/__manure/continue" + NESTED + "' && document.querySelectorAll('a').length === 1"
                   " && document.querySelector('a').getAttribute('href') === '" + NESTED + "'")
        out = self.run_checked(signed_in(self.fix) + [{"op": "withholdCookie", "name": GRANT, "urlPart": "/__manure/continue/"}] +
                               clicked_on(third_site(self.fix), target) + [
            {"op": "waitForEval", "fn": stopped},
            # The page's own link starts one more round, which ends on a new document of the same page.
            {"op": "eval", "fn": "() => { window.firstRound = true; return null; }"},
            {"op": "click", "selector": "a"},
            {"op": "waitForEval", "fn": "() => window.firstRound === undefined && (" + stopped + ")()"},
        ])
        flow = self.flow_from(out, target)
        rounds = [index for index, request in enumerate(flow) if request["url"] == target]
        self.assertEqual(len(rounds), 2, [request["url"] for request in flow])
        self.assertEqual((len(self.commands(flow[:rounds[1]], "CreateGrant")), len(self.commands(flow[rounds[1]:], "CreateGrant"))), (1, 1))
        continued = [response["status"] for response in responses_log(out)
                     if response["url"] == item["origin"] + "/__manure/continue" + NESTED]
        self.assertEqual(continued, [401, 401])
        self.assertEqual([request["cookieNames"] for request in flow if "/__manure/continue/" in request["url"]], [[], []])

    def test_open_addresses_that_open_nothing(self):
        gone = self.artifact()
        deleted = self.fix.http.current(self.api, bf.cp.Command_DeleteArtifact(gone["artifact_id"]),
                                        headers={"Authorization": "Bearer " + self.fix.identity.token})
        self.assertEqual(deleted.status, 200)
        item = self.artifact()
        refused = "() => location.search === '' && location.hash === '' && document.querySelector('dialog[open]') !== null"
        steps = signed_in(self.fix) + [
            {"op": "goto", "url": open_address(self.fix, gone["artifact_id"], NESTED)},
            {"op": "waitForEval", "fn": "id => location.search === '' && location.hash === '#/artifact/' + id"
                                        " && document.querySelector('#detail-section').dataset.state === 'not-found'", "arg": gone["artifact_id"]},
        ]
        # Not exactly an id and a path: each is refused where a reader that took what it knew would open the artifact.
        for query in ("?open=" + item["artifact_id"], "?open=" + item["artifact_id"] + "&next=%2F&next=%2Fnested%2Fpage.html",
                      "?open=" + item["artifact_id"] + "&next=%2F&utm_source=mail", "?open=" + item["artifact_id"] + "&next=nested",
                      "?open=" + item["artifact_id"] + "&next=https%3A%2F%2Fevil.example%2F", "?open=" + item["artifact_id"][1:] + "&next=%2F"):
            steps += [{"op": "goto", "url": self.api + "/" + query}, {"op": "waitForEval", "fn": refused}]
        out = self.run_checked(steps)
        requests = bf.requests_log(out)
        self.assertEqual(self.commands(requests, "CreateGrant"), [])
        self.assertEqual([request["url"] for request in requests if not request["url"].startswith(self.api + "/")], [])

    def test_next_cannot_lead_to_another_origin(self):
        internal, public = self.artifact(), self.artifact("public")
        steps = signed_in(self.fix)
        for item in (internal, public):
            for hostile in ("//evil.example/", "/\\evil.example/", "/@evil.example/x/"):
                steps += [{"op": "goto", "url": open_address(self.fix, item["artifact_id"], hostile)},
                          {"op": "waitForEval", "fn": "origin => location.origin === origin", "arg": item["origin"]},
                          {"op": "goto", "url": self.api + "/"}, {"op": "waitForText", "selector": "#list-status", "contains": "loaded"}]
        out = self.run_checked(steps)
        hosts = {urllib.parse.urlsplit(request["url"]).hostname for request in bf.requests_log(out)}
        self.assertEqual(hosts, {urllib.parse.urlsplit(self.api).hostname, urllib.parse.urlsplit(internal["origin"]).hostname,
                                 urllib.parse.urlsplit(public["origin"]).hostname})
        # The internal artifact's host refused the two forms whose `next` is no path, and took the third as a path of its own.
        forms = [response["status"] for response in responses_log(out) if response["url"] == internal["origin"] + "/__manure/grant"]
        self.assertEqual(forms, [400, 400, 303])

    def test_public_page_is_opened_without_the_query_and_fragment_of_next(self):
        public = self.artifact("public")
        target = public["origin"] + NESTED
        out = self.run_checked(signed_in(self.fix) + [
            {"op": "goto", "url": open_address(self.fix, public["artifact_id"], NESTED + "?run=17#fig3")}, arrived(target)])
        self.assertEqual(self.commands(bf.requests_log(out), "CreateGrant"), [])

    def test_fragment_of_another_artifact_and_back(self):
        item, other = self.artifact(), self.artifact()
        target = item["origin"] + NESTED
        shown = ("id => location.origin === %s && location.search === '' && location.hash === '#/artifact/' + id"
                 " && document.querySelector('#detail-section').dataset.state !== 'loading'" % json.dumps(self.api))
        out = self.run_checked(signed_in(self.fix) + [
            {"op": "goto", "url": open_address(self.fix, item["artifact_id"], NESTED) + "#/artifact/" + other["artifact_id"] + "?open"},
            arrived(target),
            {"op": "eval", "fn": "() => { history.back(); return null; }"},
            {"op": "waitForEval", "fn": shown, "arg": item["artifact_id"]},
        ])
        flow = self.flow_from(out, open_address(self.fix, item["artifact_id"], NESTED))
        self.assertEqual(len(self.commands(flow, "CreateGrant")), 1)
        self.assertEqual([request["url"] for request in flow if request["url"].startswith(other["origin"])], [])

    def test_old_address_leads_to_the_page(self):
        item, public = self.artifact(), self.artifact("public")
        old = self.api + "/view/" + item["artifact_id"] + NESTED
        target = item["origin"] + NESTED
        moved = public["origin"] + NESTED + "?x=1#fig3"
        out = self.run_checked(signed_in(self.fix) + clicked_on(third_site(self.fix), old) + [
            arrived(target), {"op": "cookies", "urls": [target]}] +
            clicked_on(third_site(self.fix), self.api + "/view/" + public["artifact_id"] + NESTED + "?x=1#fig3") + [
            {"op": "waitForEval", "fn": "t => location.href === t && document.title === 'LINK-OK:' + location.pathname", "arg": moved}])
        self.assertEqual([response["status"] for response in responses_log(out) if response["url"] == old], [308])
        self.assert_flow(out, item, target, initiated_elsewhere=True)
        # Through the server's socket the query arrives as it came.
        raw = "/x?a=%2F&b=c+d&e=%20"
        answer = bf.TestHttp().request("GET", self.api + "/view/" + item["artifact_id"] + raw)
        self.assertEqual((answer.status, answer.header("Location")), (308, item["origin"] + raw))

    def test_artifact_that_turns_internal_is_opened_after_one_more_round(self):
        item = self.artifact("public")
        target = item["origin"] + NESTED
        patch = bf.browser_post(bf.patch_command(item["artifact_id"], {"visibility": "internal"}))
        # The dashboard's first read of the artifact is answered, then the artifact is made internal, then the
        # dashboard gets its answer.
        turning = """() => {
          const send = window.fetch.bind(window);
          window.fetch = async (url, init) => {
            const answer = await send(url, init);
            if (init?.body && new URL(url, location.href).pathname === '/api/current' && sessionStorage.getItem('turned') === null) {
              const { decodeUeba } = await import('/current/BaboonSharedRuntime.js');
              const { ClientEnvelope, Command_GetArtifact } = await import('/current/manure/api/index.js');
              const request = decodeUeba(ClientEnvelope.binCodec(), new Uint8Array(init.body));
              if (request.command instanceof Command_GetArtifact) {
                sessionStorage.setItem('turned', '1');
                await send('/api/current', %s);
              }
            }
            return answer;
          };
        }""" % patch
        address = open_address(self.fix, item["artifact_id"], NESTED)
        out = self.run_checked(signed_in(self.fix) + [{"op": "addInitScript", "fn": turning}, {"op": "goto", "url": address},
                                                      arrived(target)])
        flow = self.flow_from(out, address)
        self.assertEqual([request["url"] for request in flow if request["url"].startswith(self.api + "/?")], [address, address])
        self.assertEqual(len(self.commands(flow, "CreateGrant")), 1)
        self.assertEqual([response["status"] for response in responses_log(out) if response["url"] == target], [303, 200])


class SiblingLinks(Links, unittest.TestCase):
    suffix_mode = "sibling"

    def test_signed_in_link_clicked_on_a_same_site_page(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        page = self.artifact("public", {"index.html": ("<!doctype html><title>links</title><a id='go' href='%s'>go</a>" % target).encode()})
        out = self.run_checked(signed_in(self.fix) + [{"op": "goto", "url": page["origin"] + "/"}, {"op": "click", "selector": "#go"},
                                                      arrived(target), {"op": "cookies", "urls": [target]}])
        self.assert_flow(out, item, target, initiated_elsewhere=False)

    def test_another_artifact_can_open_but_neither_frame_nor_read(self):
        item = self.artifact()
        target = item["origin"] + NESTED
        hostile = self.artifact("public", {"index.html": (
            "<!doctype html><title>hostile</title><iframe id='f' src='%s'></iframe><button id='open'>open</button>"
            "<script>document.getElementById('open').onclick = () => { window.opened = window.open('%s'); }</script>" % (target, target)).encode()})
        reads = "() => { try { return 'read:' + window.opened.document.title; } catch (error) { return 'refused'; } }"
        out = self.run_checked(signed_in(self.fix) + [
            {"op": "networkPhase", "phase": "hostile-clean"},
            {"op": "goto", "url": hostile["origin"] + "/"},
            {"op": "networkPhase", "phase": "hostile-auth"},
            {"op": "clickPopup", "selector": "#open"},
            arrived(target),
            {"op": "usePage", "index": 0},
            {"op": "eval", "fn": reads},
        ])
        framed = [request for request in bf.requests_log(out) if request["phase"] == "hostile-clean"]
        # The frame was asked for and refused; nothing of the dashboard was asked for in it.
        self.assertEqual([response["status"] for response in responses_log(out) if response["phase"] == "hostile-clean" and response["url"] == target], [401])
        self.assertEqual([request["url"] for request in framed if request["url"].startswith(self.api)], [])
        self.assertEqual([entry["value"] for entry in out if entry["op"] == "eval"], ["refused"])


class ProviderSignIn(unittest.TestCase):
    """Signed out, a link on a third site, then sign-in by a provider: the dashboard's address is the return path."""

    def test_signed_out_then_provider(self):
        work = tempfile.TemporaryDirectory(prefix="manure-links-")
        self.addCleanup(work.cleanup)
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        origin = "http://127.0.0.1:%d" % port
        secret = secrets.token_urlsafe(24)
        secret_file = Path(work.name) / "client-secret"
        secret_file.write_text(secret)
        secret_file.chmod(0o600)
        issuer = subprocess.Popen([bf.node_bin(), str(Path(__file__).resolve().parent / "browser/issuer.mjs")],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.addCleanup(issuer.wait, 20)
        self.addCleanup(issuer.stdin.close)
        issuer.stdin.write((json.dumps({
            "directory": work.name, "host": "localhost", "address": "127.0.0.1",
            "client": {"id": "links", "secret": secret, "redirect": origin + "/api/account/v1/sso/people/callback"},
            "person": {"subject": "subject-amber", "claims": {"preferred_username": "amber", "name": "Amber Example",
                                                               "email": "amber@example.org", "team": "staff"}}}) + "\n").encode())
        issuer.stdin.flush()
        provider = json.loads(issuer.stdout.readline())
        admin = bf._make_identity(work.name)
        key_file = Path(work.name) / "accounts.key"
        key_file.write_text(base64.urlsafe_b64encode(secrets.token_bytes(32)).decode("ascii").rstrip("="))
        key_file.chmod(0o600)
        block = {"otherwise": "deny",
                 "providers": [{"name": "people", "kind": "oidc", "enabled": True, "label": "People", "settings": {
                     "issuer": provider["origin"], "clientId": "links", "clientSecretFile": str(secret_file),
                     "caFile": provider["anchors"], "asserted": {"team": "team"}}}],
                 "rules": [{"name": "staff", "provider": "people", "asserted": {"team": ["staff"]}, "outcome": "admit"}]}
        fix = bf.start_server(suffix_mode="separate", config_overrides={
            "port": port, "api_origin": origin,
            "users": [{"id": "operator", "type": "human", "displayName": "Operator", "enabled": True, "login": "operator",
                       "passwordHashFile": admin.password_hash_file, "admin": True,
                       "tokens": [{"id": admin.token_id, "hashFile": admin.hash_file}]}],
            "accounts": {"enabled": True, "key_file": str(key_file), "issuer": "Manure (127.0.0.1)", "sso": block}})
        self.addCleanup(fix.close)
        fix.identity = admin
        created = bf.upload_fixture(fix, name="linked", kind="dir", visibility="internal", files=FILES)
        host = origin_of(bf.content_url_for(fix, created["artifact_id"]))
        target = host + NESTED
        out = bf.run_steps(clicked_on(third_site(fix), target) + [
            {"op": "click", "selector": "button[data-account-provider=people]"},
            {"op": "click", "selector": "a[data-issuer-continue]"},
            arrived(target),
        ], ignore_https_errors=True)
        self.assertEqual([entry for entry in out if not entry["ok"]], [])
        requests = bf.requests_log(out)
        address = open_address(fix, created["artifact_id"], NESTED)
        callback = [response for response in responses_log(out) if response["url"].startswith(origin + "/api/account/v1/sso/people/callback")]
        self.assertEqual([response["status"] for response in callback], [303])
        # The return is a navigation that the provider's site started: no session cookie comes with it, and the
        # address it returns to is the open address.
        returned = [request for request in requests if request["url"] == address]
        self.assertEqual(len(returned), 2, [request["url"] for request in requests if request["url"].startswith(origin + "/?")])
        self.assertNotIn(SESSION, returned[1]["cookieNames"])
        self.assertEqual(len([request for request in requests if request.get("command") == "CreateGrant"]), 1)


if __name__ == "__main__":
    unittest.main()

"""The masthead's navigation at 390 px in real Chromium against the real server, where it is a strip that scrolls sideways:
the current entry stands inside the part of the strip that shows after a load, when another entry becomes current and when
the strip's own box changes its size (the window becomes that narrow), and only the strip is scrolled for it; nothing else
moves the strip: a navigation that keeps the entry current leaves it where the reader scrolled it; at 360 px, where the
strip is narrower than an entry, the entry shows from its start. With path-mode hosting, in a window of 1100 px and narrower,
the hosting chip shows its warning icon and the connection pill its dot without their labels: the end group is then no
wider than with subdomain hosting for the same user (browser/masthead-hostings.mjs), the masthead fits the window for
the fixture's user and at 390 px the strip has room; above that width, and with subdomain hosting, the labels show and
the boxes that the cases compare are a desktop's; for the chip of unknown isolation the labels show, and its case
checks nothing else: the geometry of that state is not compared (browser/masthead-nav.mjs)."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import browser_fixtures as bf

# A catalogue taller than a phone's window, complete on its first page: the document scrolls and loads nothing more.
RECORDS = 20
# The checks of browser/masthead-nav.mjs under each hosting. Under both: a load at each of the four entries, the changes of
# entry, a navigation that keeps the entry, the phone turned, and the chip of unknown isolation. With subdomain hosting
# also the strip narrower than an entry and the masthead that does not change; with path-mode hosting the chip and the
# pill without their labels at two widths, the masthead that fits for the fixture's user, and the labels above 1100 px.
CHECKS = {"separate": 10, "path": 12}
# A user whose name is as wide as the masthead lets a name be: the longest id an account may have
# (manure/docs/account-auth.md), in a wide letter.
WIDE_USER = "w" * 32
# The checks of browser/masthead-hostings.mjs: the fixture's user and the user of the wide name.
HOSTINGS_CHECKS = 2


class MastheadNavigationTests(unittest.TestCase):
    def test_current_entry_stays_in_view(self):
        self.current_entry_stays_in_view("separate")

    def test_current_entry_stays_in_view_with_path_mode_hosting(self):
        self.current_entry_stays_in_view("path")

    def current_entry_stays_in_view(self, suffix_mode):
        fix = bf.start_server(suffix_mode=suffix_mode, config_overrides={"rate_limit_per_min": 10000, "login_rate_per_min_per_ip": 1000})
        self.addCleanup(fix.close)
        for index in range(RECORDS):
            bf.upload_fixture(fix, name=f"masthead-record-{index:02}", kind="file", visibility="internal", files={"note.txt": b"x"})
        payload = {"base": fix.api_base, "login": fix.identity.login, "loginPassword": fix.identity.password, "userId": fix.identity.user_id,
                   "records": RECORDS, "hosting": suffix_mode, "core": bf.playwright_core_path(), "browser": bf.chromium_bin(),
                   "resolver": bf.HOST_RESOLVER_RULES}
        self.run_checks("browser/masthead-nav.mjs", payload, CHECKS[suffix_mode])

    def test_end_group_with_path_mode_hosting_is_no_wider_than_with_subdomain_hosting(self):
        work = tempfile.TemporaryDirectory(prefix="manure-masthead-")
        self.addCleanup(work.cleanup)
        credentials = bf._make_identity(work.name)
        users = {"fixture": credentials.user_id, "wide": WIDE_USER}
        declared = [{"id": user_id, "type": "human", "tokens": [], "displayName": "masthead test human", "enabled": True, "login": user_id,
                     "passwordHashFile": credentials.password_hash_file} for user_id in users.values()]
        bases = {}
        for suffix_mode in ("separate", "path"):
            fix = bf.start_server(suffix_mode=suffix_mode, config_overrides={"users": declared, "rate_limit_per_min": 10000, "login_rate_per_min_per_ip": 1000})
            self.addCleanup(fix.close)
            bases[suffix_mode] = fix.api_base
        payload = {"bases": bases, "users": users, "loginPassword": credentials.password,
                   "core": bf.playwright_core_path(), "browser": bf.chromium_bin(), "resolver": bf.HOST_RESOLVER_RULES}
        self.run_checks("browser/masthead-hostings.mjs", payload, HOSTINGS_CHECKS)

    def run_checks(self, script, payload, expected):
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / script)],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=240)
        report = json.loads(result.stdout or b"[]")
        self.assertEqual(result.returncode, 0, [check for check in report if not check["ok"]] or result.stderr.decode()[-2000:])
        self.assertEqual(len(report), expected)
        for check in report:
            print("ok - " + check["name"])

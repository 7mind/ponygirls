"""The masthead's navigation at 390 px in real Chromium against the real server, where it is a strip that scrolls sideways:
the current entry stands inside the part of the strip that shows after a load, when another entry becomes current and when
the strip's own box changes its size (the window becomes that narrow), and only the strip is scrolled for it; nothing else
moves the strip: a navigation that keeps the entry current leaves it where the reader scrolled it; at 360 px, where the
strip is narrower than an entry, the entry shows from its start. With path-mode hosting, in a window of 1100 px and narrower,
the hosting chip shows its warning icon and the connection pill its dot without their labels, so that the masthead fits
the window and the strip has room; above that width, with subdomain hosting and for the chip of unknown isolation the
labels show (browser/masthead-nav.mjs)."""
import json
from pathlib import Path
import subprocess
import unittest

import browser_fixtures as bf

# A catalogue taller than a phone's window, complete on its first page: the document scrolls and loads nothing more.
RECORDS = 20
# The checks of browser/masthead-nav.mjs under each hosting. Under both: a load at each of the four entries, the changes of
# entry, a navigation that keeps the entry, the phone turned, and the chip of unknown isolation. With subdomain hosting
# also the strip narrower than an entry and the masthead that does not change; with path-mode hosting the chip and the
# pill without their labels at two widths, the masthead that fits, and the labels above 1100 px.
CHECKS = {"separate": 10, "path": 12}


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
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / "browser/masthead-nav.mjs")],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=240)
        report = json.loads(result.stdout or b"[]")
        self.assertEqual(result.returncode, 0, [check for check in report if not check["ok"]] or result.stderr.decode()[-2000:])
        self.assertEqual(len(report), CHECKS[suffix_mode])
        for check in report:
            print("ok - " + check["name"])

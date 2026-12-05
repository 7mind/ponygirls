"""An answer of the dashboard and the route it was asked for, in real Chromium against the actual server: an answer
released in the task that changes the address is not rendered under the new address, an answer discarded because the
address left its view settles nothing, and an answer that arrives while an account page is open is there on return."""
import hashlib
import json
from pathlib import Path
import subprocess
import unittest
import urllib.parse

import browser_fixtures as bf

CHECKS = 20
# More artifacts of one name than the list's page of 25, so that their list has a further page.
PAGED = 30


class ResponseAddressTests(unittest.TestCase):
    def test_an_answer_is_rendered_only_under_the_route_it_was_asked_for(self):
        fix = bf.start_server(suffix_mode="separate", config_overrides={"rate_limit_per_min": 10000, "login_rate_per_min_per_ip": 1000})
        self.addCleanup(fix.close)

        def put(name, files):
            return bf.upload_fixture(fix, name=name, kind="dir", visibility="internal", files=files)["artifact_id"]

        alpha = {name: put(name, {"alpha-notes.txt": b"alpha"}) for name in ("address alpha one", "address alpha two", "address alpha three")}
        beta = {name: put(name, {"beta-notes.txt": b"beta"}) for name in ("address beta one", "address beta two")}
        for index in range(PAGED):
            put(f"address gamma {index:02}", {"note.txt": b"x"})
        doomed = put("address doomed", {"note.txt": b"x"})
        # One artifact for each case that deletes one, or tries to.
        staying, vanishing, fading = (put("address " + name, {"note.txt": b"x"}) for name in ("staying", "vanishing", "fading"))
        removed = {name: put(name, {"note.txt": b"x"}) for name in ("address removed one", "address removed two")}
        public = bf.upload_fixture(fix, name="address public", kind="dir", visibility="public", files={"index.html": b"<h1>public</h1>"})["artifact_id"]
        folders = put("address folders", {"docs/guide.md": b"guide", "top.txt": b"top"})
        # An unfinished upload: one of its two files received.
        auth = {"Authorization": f"Bearer {fix.identity.token}"}
        blobs = {"part-a.bin": b"aaaa", "part-b.bin": b"bbbb"}
        init = fix.http.current(fix.api_base, bf.init_command({"name": "address uploading", "kind": "dir", "visibility": "internal", "files": [
            {"kind": "file", "path": path, "size": len(blob), "sha256": hashlib.sha256(blob).hexdigest()} for path, blob in blobs.items()]}), headers=auth)
        self.assertEqual(init.status, 200)
        uploading = init.json()["artifact_id"]
        chunk = fix.http.request("PUT", f"{fix.api_base}/api/current/artifacts/{uploading}/chunks?" + urllib.parse.urlencode({"path": "part-a.bin", "offset": 0}),
                                 body=blobs["part-a.bin"], content_type="application/octet-stream",
                                 headers={**auth, "X-Chunk-Sha256": hashlib.sha256(blobs["part-a.bin"]).hexdigest()})
        self.assertEqual(chunk.status, 200)
        payload = {"base": fix.api_base, "login": fix.identity.login, "loginPassword": fix.identity.password, "userId": fix.identity.user_id,
                   "alpha": alpha, "beta": beta, "paged": PAGED, "uploading": uploading, "doomed": doomed,
                   "staying": staying, "vanishing": vanishing, "fading": fading, "removed": removed, "public": public, "folders": folders, "suffix": fix.suffix,
                   "core": bf.playwright_core_path(), "browser": bf.chromium_bin(), "resolver": bf.HOST_RESOLVER_RULES}
        result = subprocess.run([bf.node_bin(), str(Path(__file__).resolve().parent / "browser/response-address.mjs")],
                                input=json.dumps(payload).encode(), capture_output=True, timeout=300)
        report = json.loads(result.stdout or b"[]")
        self.assertEqual(result.returncode, 0, [check for check in report if not check["ok"]] or result.stderr.decode()[-2000:])
        self.assertEqual(len(report), CHECKS)
        for check in report:
            print("ok - " + check["name"])

"""A page of an artifact cannot install a service worker, in real Chromium against the real server (CONTRACT §7.3):
the browser asks for a worker's script with the header field `Service-Worker`, the server refuses that request, and
the registration rejects. The same scripts are served to the page's own requests, and a dedicated and a shared
worker of the artifact start: their requests carry no such field. On the artifact's own host (the "separate"
placement) and under the path-mode mount. Every worker here does nothing: the two scripts offered as service workers
are a comment each, the other two answer one message."""
import unittest

import browser_fixtures as bf

FILES = {
    "index.html": b"<!doctype html><title>workers</title>",
    "sw.js": b"/* a worker that does nothing */\n",
    "sw-module.js": b"/* a worker that does nothing */\n",
    "w.js": b"onmessage = () => postMessage('answer');\n",
    "shared.js": b"onconnect = event => event.ports[0].postMessage('answer');\n",
}
# What a page of the artifact finds. A worker that cannot start fires `error`.
OBSERVED = """async () => {
  const settled = promise => promise.then(() => "resolved", () => "rejected");
  const answered = (worker, port) => new Promise(resolve => {
    worker.onerror = () => resolve(false);
    port.onmessage = () => resolve(true);
  });
  const out = {secure: window.isSecureContext, hasInterface: "serviceWorker" in navigator};
  out.served = [(await fetch("sw.js")).status, (await fetch("sw-module.js")).status];
  out.classic = await settled(navigator.serviceWorker.register("sw.js"));
  out.module = await settled(navigator.serviceWorker.register("sw-module.js", {type: "module"}));
  out.registrations = (await navigator.serviceWorker.getRegistrations()).length;
  const dedicated = new Worker("w.js");
  const reply = answered(dedicated, dedicated);
  dedicated.postMessage("ask");
  out.dedicated = await reply;
  const shared = new SharedWorker("shared.js");
  out.shared = await answered(shared, shared.port);
  return out;
}"""


class ServiceWorkerTests(unittest.TestCase):
    def assert_none_installed(self, mode):
        fix = bf.start_server(suffix_mode=mode)
        self.addCleanup(fix.close)
        item = bf.upload_fixture(fix, name="workers", kind="dir", visibility="public", files=FILES)
        out = bf.run_steps([{"op": "goto", "url": item["content_url"].rstrip("/") + "/"}, {"op": "eval", "fn": OBSERVED}])
        self.assertEqual([step for step in out if not step["ok"]], [])
        observed = next(step["value"] for step in out if step["op"] == "eval")
        self.assertEqual(observed, {"secure": True, "hasInterface": True, "served": [200, 200], "classic": "rejected",
                                    "module": "rejected", "registrations": 0, "dedicated": True, "shared": True})

    def test_on_the_artifacts_own_host(self):
        self.assert_none_installed("separate")

    def test_under_the_path_mode_mount(self):
        self.assert_none_installed("path")


if __name__ == "__main__":
    unittest.main()

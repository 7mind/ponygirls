"""A search service on the loopback interface for the capture of the web search pane: it answers as SearXNG
(GET /search) and as fastCRW (POST /v1/search) with invented results. A query with the word "nothing" gets an
empty answer from both; one with "broken" gets status 500 from fastCRW.
usage: fake_search.py PORT (listens on 127.0.0.1)."""
import json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

def hits(query, source):
    if "nothing" in query: return []
    return [{"title": f"{source} result {n} for {query}", "url": f"https://example.org/{source}/{n}", "content": "An invented passage.", "description": "An invented passage."} for n in (1, 2, 3)]

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def answer(self, status, value):
        data = json.dumps(value).encode()
        self.send_response(status); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        query = parse_qs(urlparse(self.path).query).get("q", [""])[0]
        self.answer(200, {"results": hits(query, "searxng")})
    def do_POST(self):
        query = json.loads(self.rfile.read(int(self.headers["Content-Length"]))).get("query", "")
        if "broken" in query: self.answer(500, {"error": "invented failure"})
        else: self.answer(200, {"data": hits(query, "fastcrw")})

ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()

#!/usr/bin/env python3
"""A deterministic stand-in for an embedding model, for the disposable Haystack servers of the pilot.

Usage: embed_stub.py PORT_FILE
Listens on a free loopback port (written to PORT_FILE) and answers OpenAI-style embedding requests
({"input": [...]} -> {"data": [{"index", "embedding"}]}) with hashed bags of words: lower-cased words without
stop words, crudely stemmed, hashed with a sign into DIMENSIONS dimensions and normalised. Texts that share content
words are near each other; nothing else is. It makes ranked retrieval tolerant of extra query words, as a real model
is; it does not understand paraphrase, so recall in the pilot is a lower bound for a deployment with a real model.
"""
import hashlib
import json
import math
import re
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DIMENSIONS = 256
STOP = frozenset('a an and are as at be but by for from has have how i in into is it its of on or that the their this to was we what '
                 'when where which who will with you your our my me do does did not no so if then than there these those can could '
                 'should would about after before again any all some up out over under very just also'.split())
SUFFIXES = ('ing', 'ed', 'es', 's')
MIN_STEM = 4


def stem(word):
    for suffix in SUFFIXES:
        if word.endswith(suffix) and len(word) - len(suffix) >= MIN_STEM: return word[:-len(suffix)]
    return word


def vector(text):
    values = [0.0] * DIMENSIONS
    for raw in re.findall(r'[a-z0-9]+', text.lower()):
        if raw in STOP: continue
        digest = hashlib.sha256(stem(raw).encode()).digest()
        index = int.from_bytes(digest[:4], 'big') % DIMENSIONS
        values[index] += 1.0 if digest[4] & 1 else -1.0
    norm = math.sqrt(sum(value * value for value in values))
    if norm == 0.0:
        values[0], norm = 1.0, 1.0
    return [value / norm for value in values]


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        try:
            body = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))))
            texts = body['input']
            if not isinstance(texts, list) or not all(isinstance(text, str) for text in texts): raise ValueError
        except (ValueError, KeyError, TypeError):
            self.send_response(400); self.end_headers(); return
        payload = json.dumps({'data': [{'index': index, 'embedding': vector(text)} for index, text in enumerate(texts)]}).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *arguments):
        pass


if __name__ == '__main__':
    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    with open(sys.argv[1], 'w') as port_file: port_file.write(str(server.server_address[1]))
    server.serve_forever()

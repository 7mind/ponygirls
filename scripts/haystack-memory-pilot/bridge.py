"""The bridge between a run's sandbox and the stand-in tools whose logic runs on the host.

One bridge per run, on a loopback port, in the run's own process. A command of the sandbox (tools/gh, tools/bridged)
posts its arguments and the contents of the files they name to the path of its own name; the bridge hands the
request to the stand-in of that name and returns the answer: output, exit status and, for tools/bridged, the files to
write into the working copy. Every invocation is appended to `<name>.log.jsonl` in the run's record, which the
subject cannot read.
A stand-in is an object that serves one run: `answer(request)` returns {'stdout', 'stderr', 'code', ...}, and `LOGGED`
names the members of an answer that go into the log, beside argv, code and defect, instead of going to the sandbox.
"""
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Bridge:
    def __init__(self, log_directory, stand_ins):
        self.log_directory, self.stand_ins = log_directory, stand_ins
        self.lock = threading.Lock()
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), self._handler())
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def url(self):
        return f'http://127.0.0.1:{self.port}/'

    def start(self):
        self.thread.start()
        return self

    def stop(self):
        self.server.shutdown()
        self.server.server_close()

    def _handler(self):
        bridge = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                name = self.path.strip('/')
                request = json.loads(self.rfile.read(int(self.headers.get('Content-Length', '0'))))
                if name not in bridge.stand_ins:
                    self.send_error(404)
                    return
                stand_in = bridge.stand_ins[name]
                with bridge.lock:
                    try:
                        answer = stand_in.answer(request)
                    except Exception as error:  # the stand-in's own defect: visible in the log, generic to the subject
                        answer = {'stdout': '', 'stderr': f'{name}: unexpected error\n', 'code': 1, 'jq': None, 'files': {}, 'defect': repr(error)}
                    with open(bridge.log_directory / f'{name}.log.jsonl', 'a') as log:
                        log.write(json.dumps({'argv': request['argv'], 'code': answer['code'], 'defect': answer.get('defect'),
                                              **{member: answer.get(member) for member in stand_in.LOGGED}}) + '\n')
                payload = json.dumps({key: value for key, value in answer.items() if key != 'defect' and key not in stand_in.LOGGED}).encode()
                self.send_response(200)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def log_message(self, *arguments):
                pass

        return Handler

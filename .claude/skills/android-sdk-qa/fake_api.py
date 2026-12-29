"""A fake Radar API for the example app. Usage: fake_api.py <port> <fixtures folder> <work folder>

Answers /v1/<route> with the unit tests' fixture for that route, and logs every request to requests.jsonl in the
work folder. To change an answer, save it as <work folder>/override/<route>.<status>.json, such as track.500.json.
"""

import gzip
import json
import pathlib
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

FIXTURE_NAMES = {"geocode_forward": "geocode", "geocode_reverse": "geocode", "events": "conversion_event"}
DEFAULT_REPLY = b'{"meta": {"code": 200, "sdkConfiguration": {"logLevel": "debug"}}}'

port, fixtures, work = int(sys.argv[1]), pathlib.Path(sys.argv[2]), pathlib.Path(sys.argv[3])


class Handler(BaseHTTPRequestHandler):
    def read_body(self):
        if self.headers.get("Transfer-Encoding") != "chunked":
            return self.rfile.read(int(self.headers.get("Content-Length") or 0))
        body = b""
        while size := int(self.rfile.readline(), 16):
            body += self.rfile.read(size)
            self.rfile.readline()
        self.rfile.readline()
        return body

    def reply_to(self, route):
        for override in (work / "override").glob(f"{route}.*.json"):
            return int(override.name.split(".")[1]), override.read_bytes()
        fixture = fixtures / f"{FIXTURE_NAMES.get(route, route)}.json"
        return 200, fixture.read_bytes() if fixture.exists() else DEFAULT_REPLY

    def answer(self):
        body = self.read_body()
        if self.headers.get("Content-Encoding") == "gzip":
            body = gzip.decompress(body)
        status, reply = self.reply_to(self.path.split("?")[0].removeprefix("/v1/").replace("/", "_"))
        entry = {"method": self.command, "path": self.path, "status": status, "body": body.decode(errors="replace")}
        with open(work / "requests.jsonl", "a") as log:
            log.write(json.dumps(entry) + "\n")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = answer


ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()

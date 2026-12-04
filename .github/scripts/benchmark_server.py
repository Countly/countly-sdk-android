"""Answers the benchmark host's SDK requests at once, as a Countly server would, and logs what each request was.

Answers as every SDK's benchmarks do: behavior settings with no overrides, remote config with two values, the feedback
widget list with one widget of each type, content with nothing to show, and every other request with success. The
host's prefill requests (benchmark=request) are dropped unanswered, as a device without a network would, so they stay in
the SDK's stored queue. Each request adds one line to the log: the kinds it carries, or "other".
  usage: benchmark_server.py PORT LOG
"""
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KINDS = (("method=sc", "sbs"), ("method=rc", "remote_config"), ("method=feedback", "feedback"),
         ("method=queue", "content"), ("hc=", "health_check"), ("apm=", "apm"), ("begin_session=1", "begin_session"),
         ("token_session=1", "push_token"), ("location=", "location"), ("campaign_id=", "attribution"),
         ("aid=", "attribution"), ("benchmark=request", "prefill"))
ANSWERS = {"sbs": b"{}", "remote_config": b'{"benchmark_key":"value","benchmark_flag":true}',
           "feedback": b'{"result":[{"_id":"benchmark-nps","type":"nps","name":"NPS","tg":[]},'
                       b'{"_id":"benchmark-survey","type":"survey","name":"Survey","tg":[]},'
                       b'{"_id":"benchmark-rating","type":"rating","name":"Rating","tg":[]}]}',
           "content": b'{"html":"","geo":{}}'}


class Handler(BaseHTTPRequestHandler):
    """Answers one SDK request and logs its kinds."""

    disable_nagle_algorithm = True

    def do_GET(self):
        """Answers a request whose parameters are in the URL."""
        self.answer(b"")

    def do_POST(self):
        """Answers a request whose parameters are in the body, or in the URL as well."""
        self.answer(self.rfile.read(int(self.headers.get("Content-Length", 0))))

    def answer(self, body):
        """Logs the request's kinds, then answers it, or leaves a prefill request unanswered."""
        text = urllib.parse.unquote(self.path + "&" + body.decode("utf-8", "replace"))
        kinds = sorted({name for marker, name in KINDS if marker in text}) or ["other"]
        with open(sys.argv[2], "a") as log:
            log.write(" ".join(kinds) + "\n")
        if "prefill" in kinds:
            self.close_connection = True
            return
        payload = next((ANSWERS[kind] for kind in kinds if kind in ANSWERS), b'{"result":"Success"}')
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):
        """Keeps the job output free of one line per request."""


ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()

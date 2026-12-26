"""Loopback-only ESP provisioning fixture. Never connects to real hardware."""
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlsplit


class Fixture(BaseHTTPRequestHandler):
    events = []

    def log_message(self, *_):
        pass

    def reply(self, body, code=200, location=None):
        body = body.encode()
        self.send_response(code)
        if location:
            self.send_header("Location", location)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        url = urlsplit(self.path)
        if url.path == "/function":
            data = json.loads(parse_qs(url.query)["data"][0])
            if data.get("get_device_id"):
                return self.reply("AABBCCDDEEFF")
            if data.get("reboot"):
                self.events.append("reboot")
                return self.reply("Rebooting", 302, "/must-not-follow")
        if url.path == "/result":
            return self.reply(json.dumps({"ok": self.events == ["save", "reboot"]}))
        self.events.append("unexpected")
        self.reply("Unexpected request", 400)

    def do_POST(self):
        data = parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode())
        if self.path != "/wifisave" or data != {"n": ["Test & Garden"], "p": ["test&pass+"], "mode": ["3"]}:
            self.events.append("bad form")
            return self.reply("Invalid form", 400)
        self.events.append("save")
        self.reply("Saved")


if __name__ == "__main__":
    print("EcoLogic test fixture ready on 127.0.0.1:19099", flush=True)
    HTTPServer(("127.0.0.1", 19099), Fixture).serve_forever()

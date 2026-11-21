#!/usr/bin/env python3
"""Tiny receiver for the phone relay's alerts, e.g. on the totem (Raspberry Pi).

    python3 relay_webhook.py --port 8080
then set the app's webhook to  http://<pi-ip>:8080/alert

Each alert is printed and appended to alerts.jsonl. Plug your own action
(dashboard, Twilio call, ...) into on_alert().
"""
import argparse
import json
import time
from http.server import BaseHTTPRequestHandler, HTTPServer


def on_alert(a: dict) -> None:
    where = f", phone at {a['lat']:.5f},{a['lon']:.5f}" if "lat" in a else ""
    batt = f", battery {a['battery_pct']}%" if "battery_pct" in a else ""
    print(f"{time.strftime('%H:%M:%S')} {a.get('type', '?').upper()}: {a.get('kind')} from "
          f"wearable {a.get('wearable')} (company {a.get('company')}, rssi {a.get('rssi')}"
          f"{batt}{where})", flush=True)


class Handler(BaseHTTPRequestHandler):
    log_file = "alerts.jsonl"

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        try:
            a = json.loads(self.rfile.read(min(n, 65536)))
            if not isinstance(a, dict):
                raise ValueError("not an object")
        except ValueError:
            self.send_response(400)
            self.end_headers()
            return
        with open(self.log_file, "a") as f:
            f.write(json.dumps(a) + "\n")
        on_alert(a)
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--log", default="alerts.jsonl")
    args = ap.parse_args()
    Handler.log_file = args.log
    print(f"listening on :{args.port} (POST /alert)")
    HTTPServer(("", args.port), Handler).serve_forever()

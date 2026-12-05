#!/usr/bin/env python3
"""Pretends to be api.brevo.com for BrevoClientTest. The api-key header picks the scenario."""
import base64, json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

hits = {}
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def reply(self, code, obj, headers=None):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        for k, v in (headers or {}).items(): self.send_header(k, v)
        self.end_headers(); self.wfile.write(b)
    def do_POST(self):
        key = self.headers.get("api-key") or ""
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        hits[key] = hits.get(key, 0) + 1
        if self.path != "/v3/smtp/email": return self.reply(404, {"code": "not_found", "message": "not found"})
        if key == "xkeysib-badkey": return self.reply(401, {"code": "unauthorized", "message": "Key not found"})
        if key == "xkeysib-ip": return self.reply(401, {"code": "unauthorized", "message": "We have detected you are using an unrecognised IP address 203.0.113.9. If you performed this action make sure to add the new IP address in https://app.brevo.com/security/authorised_ips"})
        if key == "xkeysib-account": return self.reply(403, {"code": "permission_denied", "message": "Your account is not yet activated"})
        if key == "xkeysib-sender": return self.reply(400, {"code": "invalid_parameter", "message": "Sender is invalid or not validated"})
        if key == "xkeysib-quota": return self.reply(429, {"code": "too_many_requests", "message": "You have reached your daily sending limit"})
        if key == "xkeysib-always429": return self.reply(429, {"code": "too_many_requests", "message": "The expected rate limit is exceeded."}, {"retry-after": "0.2"})
        if key == "xkeysib-ratelimit" and hits[key] == 1: return self.reply(429, {"code": "too_many_requests", "message": "The expected rate limit is exceeded."}, {"x-sib-ratelimit-reset": "1"})
        if key == "xkeysib-server500": return self.reply(500, {"code": "internal_error", "message": "oops"})
        if key == "xkeysib-invalid": return self.reply(400, {"code": "invalid_parameter", "message": "valid email address required for to"})
        body = json.loads(raw.decode("utf-8"))
        if self.headers.get("Content-Type") != "application/json": return self.reply(400, {"code": "bad", "message": "bad content type"})
        for f in ("sender", "to", "subject", "htmlContent"):
            if f not in body: return self.reply(400, {"code": "missing_parameter", "message": "missing " + f})
        if "cc" in body:   # the full-featured test email
            ok = (body["to"] == [{"email": "parent@x.com"}] and body["cc"] == [{"email": "admin@x.com"}]
                  and body["replyTo"] == {"email": "school@x.com"}
                  and body["sender"] == {"name": "Green School", "email": "noreply@school.in"}
                  and body["subject"] == "Fee receipt ₹500"
                  and "नमस्ते" in body["htmlContent"]
                  and body["attachment"][0]["name"] == "receipt.pdf"
                  and base64.b64decode(body["attachment"][0]["content"]).decode("utf-8") == "%PDF-1.4 test é")
            if not ok: return self.reply(400, {"code": "invalid_parameter", "message": "payload not as expected: " + json.dumps(body)[:300]})
        self.reply(201, {"messageId": "<mock-id-1@brevo>"})

HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()

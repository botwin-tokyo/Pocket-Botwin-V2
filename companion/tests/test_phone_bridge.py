import copy
import hashlib
import http.client
import json
import os
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch
from pocket_sync.phone_bridge import ApiError, PhoneAuthorizationFile, PhoneHttpServer, PhoneQueue, PREFIX

class PhoneBridgeTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="phone-bridge-fixture-"); self.directory = Path(self.temp.name); self.now = 1000
        self.tokens = {role: "synthetic-phone-fixture-token-" + role for role in ["phone", "orchestrator"]}
        self.principal = {"nodeId": "node-a", "remoteProfile": "profile-a", "remoteSessionId": "session-a"}
        self.destination = {"origin": "https://phone.example", "pathScope": PREFIX, "remoteProfile": None}
        self.config = {"schemaVersion": 1, "principals": [{"tokenSha256": hashlib.sha256(token.encode()).hexdigest(), "role": role,
            "deviceId": "phone-a", "connectionId": "connection-a", "principal": self.principal, "destination": self.destination, "validUntilEpochMillis": 100_000} for role, token in self.tokens.items()]}
        self.authfile = self.directory / "phone-auth.json"; self.save_auth()
        self.queue = PhoneQueue(self.directory / "phone.sqlite", lambda: self.now)
        self.server = PhoneHttpServer(("127.0.0.1", 0), self.queue, PhoneAuthorizationFile(self.authfile, lambda: self.now))
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True); self.thread.start()
    def tearDown(self):
        self.server.shutdown(); self.server.server_close(); self.thread.join(); self.queue.close(); self.temp.cleanup()
    def save_auth(self): self.authfile.write_text(json.dumps(self.config)); os.chmod(self.authfile, 0o600)
    def request(self, route, body=None, role="orchestrator", raw=None, token=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        data = raw if raw is not None else json.dumps(body).encode() if body is not None else None
        conn.request("POST" if data is not None else "GET", PREFIX + "/" + route, data, {"Authorization": "Bearer " + (token or self.tokens[role]), "Content-Type": "application/json"})
        response = conn.getresponse(); result = response.status, json.loads(response.read()); conn.close(); return result
    def proposal(self):
        return {"schemaVersion": 1, "deviceId": "phone-a", "proposal": {"schemaVersion": 1, "actionId": "action-a", "requestId": "request-a", "connectionId": "connection-a", "principal": self.principal,
            "operation": "READ_SELECTED_RECORDS", "scope": {"records": [{"kind": "NOTE", "id": "selected-note"}], "fields": ["title"], "maxBytes": 1000},
            "purpose": "Read this selected note title", "destination": self.destination, "expiresAtEpochMillis": 20_000, "immutableDigest": "", "expectedRevision": 1}}
    def receipt(self, request_digest, output=None):
        return {"schemaVersion": 1, "deviceId": "phone-a", "requestDigest": request_digest, "receipt": {"actionId": "action-a", "status": "COMPLETED", "recordedAtEpochMillis": 1500,
            "immutableDigest": "a" * 64, "outputRefs": [{"kind": "NOTE", "id": "selected-note"}], "error": None}, "selectedOutput": output}
    def test_round_trip_and_idempotent_reopen(self):
        submitted = self.request("requests", self.proposal()); self.assertEqual(200, submitted[0])
        self.assertEqual(submitted, self.request("requests", self.proposal()))
        pending = self.request("pending", role="phone")[1]["items"]
        self.assertEqual(1, len(pending)); self.assertFalse(pending[0]["cancelled"])
        output = json.dumps({"kind": "NOTE", "id": "selected-note", "revision": 1, "fields": {"title": "Reviewed title"}})
        receipt = self.receipt(submitted[1]["requestDigest"], output)
        self.assertEqual((200, {"accepted": True}), self.request("receipts", receipt, role="phone"))
        self.queue.close(); self.queue = PhoneQueue(self.directory / "phone.sqlite", lambda: self.now); self.server.queue = self.queue
        self.assertEqual((200, {"accepted": True}), self.request("receipts", receipt, role="phone"))
        self.assertEqual(receipt, self.request("result?actionId=action-a")[1]["result"])
        self.assertEqual([], self.request("pending", role="phone")[1]["items"])
    def test_forged_identity_scope_and_destination_rejected(self):
        for key, value in [("connectionId", "forged"), ("principal", {**self.principal, "remoteSessionId": "forged"}), ("destination", {**self.destination, "origin": "https://evil.example"})]:
            request = copy.deepcopy(self.proposal()); request["proposal"][key] = value
            self.assertEqual(403, self.request("requests", request)[0])
        request = self.proposal(); request["deviceId"] = "other"; self.assertEqual(403, self.request("requests", request)[0])
        request = self.proposal(); request["proposal"]["operation"] = "RECORD_AUDIO"; self.assertEqual(422, self.request("requests", request)[0])
    def test_role_isolation_revocation_and_expiry(self):
        self.assertEqual(403, self.request("requests", self.proposal(), role="phone")[0])
        self.assertEqual(403, self.request("pending")[0])
        self.assertEqual(401, self.request("capabilities", token="wrong-synthetic-token-1234")[0])
        self.config["principals"][0]["revoked"] = True; self.save_auth()
        self.assertEqual(401, self.request("capabilities", role="phone")[0])
        request = self.proposal(); request["proposal"]["expiresAtEpochMillis"] = self.now
        self.assertEqual(410, self.request("requests", request)[0])
    def test_changed_ids_receipts_and_cancel_digest_fail(self):
        accepted = self.request("requests", self.proposal())[1]
        altered = self.proposal(); altered["proposal"]["purpose"] = "Changed"
        self.assertEqual(409, self.request("requests", altered)[0])
        self.assertEqual(409, self.request("cancel", {"actionId": "action-a", "requestDigest": "b" * 64})[0])
        self.assertTrue(self.request("cancel", {"actionId": "action-a", "requestDigest": accepted["requestDigest"]})[1]["cancellationRequested"])
        self.assertTrue(self.request("pending", role="phone")[1]["items"][0]["cancelled"])
        receipt = self.receipt(accepted["requestDigest"]); receipt["receipt"]["status"] = "CANCELLED"
        self.assertEqual(200, self.request("receipts", receipt, role="phone")[0])
        receipt["receipt"]["status"] = "COMPLETED"
        self.assertEqual(409, self.request("receipts", receipt, role="phone")[0])
    def test_output_cannot_widen_selected_record_fields_or_limit(self):
        accepted = self.request("requests", self.proposal())[1]
        for content in [{"kind": "NOTE", "id": "other", "revision": 1, "fields": {"title": "x"}},
            {"kind": "NOTE", "id": "selected-note", "revision": 1, "fields": {"title": "x", "body": "private"}},
            {"kind": "NOTE", "id": "selected-note", "revision": 1, "fields": {"title": "x" * 1001}}]:
            self.assertEqual(403, self.request("receipts", self.receipt(accepted["requestDigest"], json.dumps(content)), role="phone")[0])
    def test_malformed_duplicate_json_and_private_auth_permissions(self):
        self.assertEqual(400, self.request("requests", raw=b'{"schemaVersion":1,"schemaVersion":1}')[0])
        self.assertEqual(400, self.request("requests", raw=b'\xff')[0])
        self.assertEqual(404, self.request("invented-hermes-route")[0])
        os.chmod(self.authfile, 0o644); self.assertEqual(503, self.request("capabilities")[0])
    def test_queue_capacity_keeps_prior_receipts_and_refuses_new_ids(self):
        with patch("pocket_sync.phone_bridge.MAX_ROWS", 1):
            accepted = self.request("requests", self.proposal())
            self.assertEqual(200, accepted[0])
            second = self.proposal(); second["proposal"]["actionId"] = "new-action"
            self.assertEqual(503, self.request("requests", second)[0])
            self.assertEqual(accepted, self.request("requests", self.proposal()))
            self.assertEqual(1, len(self.request("pending", role="phone")[1]["items"]))
    def test_database_and_listener_are_bounded_and_local(self):
        with self.assertRaises(ApiError): PhoneHttpServer(("0.0.0.0", 0), self.queue, self.server.auth)
        self.assertEqual(400, self.request("pending?limit=21", role="phone")[0])
        self.request("requests", self.proposal()); self.now = 20_001
        self.assertEqual([], self.request("pending", role="phone")[1]["items"])
        self.assertTrue(self.request("result?actionId=action-a")[1]["expired"])

if __name__ == "__main__": unittest.main()

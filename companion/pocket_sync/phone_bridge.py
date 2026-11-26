"""Optional Pocket phone-bridge/1 queue. Separate process, credentials and database from sync.
Importing this module never provisions credentials or starts a listener. TLS is terminated by an
owner-configured reverse proxy; the built-in HTTP listener refuses non-loopback addresses.
"""
from __future__ import annotations
import argparse
import hashlib
import hmac
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import sqlite3
import threading
import time
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from .protocol_utils import ApiError, check, encoded, exact_keys, integer, opaque

PROTOCOL = "pocket-phone-bridge/1"
PREFIX = "/pocket/v1/phone"
MAX_BODY = 1_100_000
MAX_ROWS = 1_000
OPERATIONS = {"READ_SELECTED_RECORDS", "CREATE_RECORD", "UPDATE_RECORD", "DELETE_RECORD"}
KINDS = {"NOTE", "CALENDAR_EVENT", "TASK_LIST", "LIST_ITEM", "CONTACT", "MEETING", "CONVERSATION"}
STATUSES = {"COMPLETED", "DENIED", "EXPIRED", "FAILED", "UNKNOWN_OUTCOME", "CANCELLED"}


def digest(value): return hashlib.sha256(encoded(value)).hexdigest()
def sha(value): return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def destination(value):
    exact_keys(value, {"origin", "pathScope"}, {"remoteProfile"})
    origin, path = value["origin"], value["pathScope"]
    check(isinstance(origin, str) and isinstance(path, str))
    parsed = urlsplit(origin)
    check(parsed.port is None or 1 <= parsed.port <= 65535)
    check(parsed.scheme == "https" and parsed.hostname and not parsed.username and not parsed.password and not parsed.query and not parsed.fragment and not parsed.path)
    check(path.startswith("/") and not any(c in path for c in "?#\\%") and ".." not in path and "//" not in path and (path == "/" or not path.endswith("/")))
    check(len(origin) <= 300 and len(path) <= 500 and not any(ord(c) < 33 for c in origin + path))
    check(value.get("remoteProfile") is None or opaque(value["remoteProfile"]))


@dataclass(frozen=True)
class PhonePrincipal:
    role: str
    device: str
    connection: str
    principal: dict
    destination: dict
    valid_until: int
    @property
    def scope(self): return digest({"deviceId": self.device, "connectionId": self.connection, "principal": self.principal, "destination": self.destination})


class PhoneAuthorizationFile:
    """Reread on each request. A sync collection token is never phone authority."""
    def __init__(self, path, now=lambda: int(time.time() * 1000)):
        self.path, self.now = Path(path).resolve(), now
        check(not self.path.is_relative_to(Path(__file__).resolve().parents[2]), "AUTH_FILE_INSIDE_CHECKOUT", 500)
    def authenticate(self, token):
        check(isinstance(token, str) and 20 <= len(token) <= 8192, "UNAUTHENTICATED", 401)
        try:
            stat = self.path.stat()
            check(stat.st_size <= 128_000 and (os.name != "posix" or stat.st_mode & 0o077 == 0 and stat.st_uid == os.getuid()), "AUTH_CONFIG_PERMISSIONS", 503)
            config = json.loads(self.path.read_text("utf-8"))
            exact_keys(config, {"schemaVersion", "principals"})
            check(config["schemaVersion"] == 1 and isinstance(config["principals"], list) and len(config["principals"]) <= 1000, "AUTH_CONFIG_INVALID", 503)
            token_hash = hashlib.sha256(token.encode()).hexdigest()
            matches = [p for p in config["principals"] if isinstance(p, dict) and sha(p.get("tokenSha256")) and hmac.compare_digest(p["tokenSha256"], token_hash)]
            check(len(matches) == 1, "UNAUTHENTICATED", 401)
            p = matches[0]
            check(not p.get("revoked", False) and integer(p.get("validUntilEpochMillis")) and p["validUntilEpochMillis"] > self.now(), "AUTH_REVOKED", 401)
            check(p.get("role") in {"phone", "orchestrator"} and opaque(p.get("deviceId")) and opaque(p.get("connectionId")), "AUTH_CONFIG_INVALID", 503)
            exact_keys(p.get("principal"), {"nodeId", "remoteProfile", "remoteSessionId"})
            check(all(opaque(v) for v in p["principal"].values()), "AUTH_CONFIG_INVALID", 503)
            destination(p.get("destination"))
            return PhonePrincipal(p["role"], p["deviceId"], p["connectionId"], p["principal"], p["destination"], p["validUntilEpochMillis"])
        except ApiError: raise
        except (OSError, ValueError, TypeError, AttributeError, KeyError): raise ApiError(503, "AUTH_CONFIG_UNAVAILABLE") from None


class PhoneQueue:
    def __init__(self, path, now=lambda: int(time.time() * 1000)):
        self.path, self.now, self.lock = str(path), now, threading.RLock()
        self.db = sqlite3.connect(self.path, check_same_thread=False, isolation_level=None)
        os.chmod(self.path, 0o600)
        self.db.execute("PRAGMA journal_mode=WAL"); self.db.execute("PRAGMA synchronous=FULL")
        self.db.execute("CREATE TABLE IF NOT EXISTS requests(scope TEXT NOT NULL, action TEXT NOT NULL, digest TEXT NOT NULL, request TEXT NOT NULL, expiry INTEGER NOT NULL, cancelled INTEGER NOT NULL DEFAULT 0, result TEXT, PRIMARY KEY(scope,action))")
    def close(self): self.db.close()
    def _role(self, p, role): check(p.role == role and p.valid_until > self.now(), "ROLE_DENIED", 403)
    def enqueue(self, p, value):
        self._role(p, "orchestrator")
        exact_keys(value, {"schemaVersion", "deviceId", "proposal"})
        check(value["schemaVersion"] == 1 and value["deviceId"] == p.device, "AUTHORITY_MISMATCH", 403)
        proposal = value["proposal"]
        exact_keys(proposal, {"schemaVersion", "actionId", "requestId", "connectionId", "principal", "operation", "scope", "purpose", "destination", "expiresAtEpochMillis", "immutableDigest"}, {"expectedRevision"})
        check(proposal["schemaVersion"] == 1 and proposal["connectionId"] == p.connection and proposal["principal"] == p.principal and proposal["destination"] == p.destination, "AUTHORITY_MISMATCH", 403)
        check(proposal["operation"] in OPERATIONS, "UNSUPPORTED_OPERATION", 422)
        check(opaque(proposal["actionId"]) and opaque(proposal["requestId"]) and isinstance(proposal["immutableDigest"], str) and len(proposal["immutableDigest"]) <= 128)
        check(isinstance(proposal["purpose"], str) and 0 < len(proposal["purpose"].strip()) <= 2000)
        check(proposal.get("expectedRevision") is None or integer(proposal["expectedRevision"]))
        scope = proposal["scope"]
        exact_keys(scope, {"records", "fields", "maxBytes"})
        check(isinstance(scope["records"], list) and 1 <= len(scope["records"]) <= 100 and isinstance(scope["fields"], list) and 1 <= len(scope["fields"]) <= 100)
        for ref in scope["records"]:
            exact_keys(ref, {"kind", "id"}); check(ref["kind"] in KINDS and opaque(ref["id"]))
        check(len({encoded(r) for r in scope["records"]}) == len(scope["records"]))
        check(all(isinstance(f, str) and re.fullmatch(r"[A-Za-z][A-Za-z0-9]{0,63}", f) for f in scope["fields"]) and len(set(scope["fields"])) == len(scope["fields"]))
        check(integer(scope["maxBytes"], 1) and scope["maxBytes"] <= 1_000_000)
        check(integer(proposal["expiresAtEpochMillis"]) and self.now() < proposal["expiresAtEpochMillis"] <= self.now() + 900_000, "EXPIRED", 410)
        request = dict(value); request["requestDigest"] = digest(value)
        check(len(encoded(request)) <= 64_000, "REQUEST_TOO_LARGE", 413)
        with self.lock:
            self.db.execute("BEGIN IMMEDIATE")
            try:
                old = self.db.execute("SELECT digest,request FROM requests WHERE scope=? AND action=?", (p.scope, proposal["actionId"])).fetchone()
                if old:
                    check(old[0] == request["requestDigest"] and json.loads(old[1]) == request, "OPERATION_CHANGED", 409)
                    self.db.execute("COMMIT"); return {"accepted": True, "requestDigest": old[0]}
                check(self.db.execute("SELECT COUNT(*) FROM requests").fetchone()[0] < MAX_ROWS, "QUEUE_FULL", 503)
                self.db.execute("INSERT INTO requests(scope,action,digest,request,expiry) VALUES(?,?,?,?,?)", (p.scope, proposal["actionId"], request["requestDigest"], encoded(request).decode(), proposal["expiresAtEpochMillis"]))
                self.db.execute("COMMIT"); return {"accepted": True, "requestDigest": request["requestDigest"]}
            except Exception: self.db.execute("ROLLBACK"); raise
    def pending(self, p, limit=20):
        self._role(p, "phone"); check(type(limit) is int and 1 <= limit <= 20)
        with self.lock:
            rows = self.db.execute("SELECT request,cancelled FROM requests WHERE scope=? AND result IS NULL AND expiry>? ORDER BY rowid LIMIT ?", (p.scope, self.now(), limit)).fetchall()
            page = {"schemaVersion": 1, "items": []}
            for row in rows:
                item = {"request": json.loads(row[0]), "cancelled": bool(row[1])}
                if len(encoded({"schemaVersion": 1, "items": page["items"] + [item]})) > MAX_BODY: break
                page["items"].append(item)
            return page
    def cancel(self, p, value):
        self._role(p, "orchestrator"); exact_keys(value, {"actionId", "requestDigest"})
        check(opaque(value["actionId"]) and sha(value["requestDigest"]))
        with self.lock:
            row = self.db.execute("SELECT digest,result FROM requests WHERE scope=? AND action=?", (p.scope, value["actionId"])).fetchone()
            check(row is not None, "REQUEST_MISSING", 404); check(row[0] == value["requestDigest"], "OPERATION_CHANGED", 409)
            if row[1] is None: self.db.execute("UPDATE requests SET cancelled=1 WHERE scope=? AND action=?", (p.scope, value["actionId"]))
            return {"cancellationRequested": row[1] is None, "result": json.loads(row[1]) if row[1] else None}
    def receipt(self, p, value):
        self._role(p, "phone")
        exact_keys(value, {"schemaVersion", "deviceId", "requestDigest", "receipt"}, {"selectedOutput"})
        check(value["schemaVersion"] == 1 and value["deviceId"] == p.device and sha(value["requestDigest"]), "AUTHORITY_MISMATCH", 403)
        receipt = value["receipt"]
        exact_keys(receipt, {"actionId", "status", "recordedAtEpochMillis", "immutableDigest"}, {"outputRefs", "error"})
        check(opaque(receipt["actionId"]) and receipt["status"] in STATUSES and sha(receipt["immutableDigest"]) and integer(receipt["recordedAtEpochMillis"]) and receipt["recordedAtEpochMillis"] <= self.now() + 60_000)
        refs = receipt.get("outputRefs", []); check(isinstance(refs, list) and len(refs) <= 100)
        for ref in refs: exact_keys(ref, {"kind", "id"}); check(ref["kind"] in KINDS and opaque(ref["id"]))
        error = receipt.get("error")
        if error is not None:
            exact_keys(error, {"feature", "operation", "code", "userMessage"}, {"retryable", "traceId", "requestId", "remediation"})
            check(all(isinstance(error[k], str) and len(error[k]) <= (1000 if k == "userMessage" else 200) for k in {"feature", "operation", "code", "userMessage"}))
        check(len(encoded(receipt)) <= 32_000, "RECEIPT_TOO_LARGE", 413)
        with self.lock:
            self.db.execute("BEGIN IMMEDIATE")
            try:
                row = self.db.execute("SELECT digest,request,result FROM requests WHERE scope=? AND action=?", (p.scope, receipt["actionId"])).fetchone()
                check(row is not None, "REQUEST_MISSING", 404); check(row[0] == value["requestDigest"], "OPERATION_CHANGED", 409)
                request = json.loads(row[1]); proposal = request["proposal"]
                check(all(ref in proposal["scope"]["records"] for ref in refs), "OUTPUT_SCOPE_MISMATCH", 403)
                output = value.get("selectedOutput")
                if output is not None:
                    check(proposal["operation"] == "READ_SELECTED_RECORDS" and receipt["status"] == "COMPLETED" and isinstance(output, str) and len(output.encode()) <= proposal["scope"]["maxBytes"], "OUTPUT_SCOPE_MISMATCH", 403)
                    self._selected_output(output, proposal)
                if row[2]: check(json.loads(row[2]) == value, "RECEIPT_CHANGED", 409)
                else: self.db.execute("UPDATE requests SET result=? WHERE scope=? AND action=?", (encoded(value).decode(), p.scope, receipt["actionId"]))
                self.db.execute("COMMIT"); return {"accepted": True}
            except Exception: self.db.execute("ROLLBACK"); raise
    def _selected_output(self, output, proposal):
        try: data = json.loads(output)
        except (ValueError, TypeError): raise ApiError(400, "INVALID_OUTPUT") from None
        exact_keys(data, {"kind", "id", "revision", "fields"})
        check({"kind": data["kind"], "id": data["id"]} in proposal["scope"]["records"] and integer(data["revision"]) and isinstance(data["fields"], dict) and set(data["fields"]) == set(proposal["scope"]["fields"]), "OUTPUT_SCOPE_MISMATCH", 403)
    def result(self, p, action):
        self._role(p, "orchestrator"); check(opaque(action))
        with self.lock:
            row = self.db.execute("SELECT cancelled,result,expiry,digest FROM requests WHERE scope=? AND action=?", (p.scope, action)).fetchone()
            check(row is not None, "REQUEST_MISSING", 404)
            return {"requestDigest": row[3], "cancelled": bool(row[0]), "expired": row[2] <= self.now(), "result": json.loads(row[1]) if row[1] else None}


class PhoneHttpServer(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, address, queue, auth):
        check(ipaddress.ip_address(address[0]).is_loopback, "LOOPBACK_REQUIRED", 500)
        self.queue, self.auth, self.slots = queue, auth, threading.BoundedSemaphore(8)
        super().__init__(address, PhoneHandler)
    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False): self.shutdown_request(request); return
        try: super().process_request(request, client_address)
        except Exception: self.slots.release(); raise
    def process_request_thread(self, request, client_address):
        try: super().process_request_thread(request, client_address)
        finally: self.slots.release()


class PhoneHandler(BaseHTTPRequestHandler):
    server_version = "PocketPhone/1"
    def log_message(self, format, *args): pass
    def setup(self): super().setup(); self.connection.settimeout(10)
    def do_GET(self): self.handle_api()
    def do_POST(self): self.handle_api()
    def handle_api(self):
        try:
            check(len(self.path) <= 2048, "INVALID_REQUEST")
            headers = self.headers.get_all("Authorization", [])
            check(len(headers) == 1 and headers[0].startswith("Bearer "), "UNAUTHENTICATED", 401)
            p = self.server.auth.authenticate(headers[0][7:])
            parsed = urlsplit(self.path); route = parsed.path
            check(not parsed.scheme and not parsed.netloc and route.startswith(PREFIX + "/"), "ROUTE_NOT_FOUND", 404)
            query = parse_qs(parsed.query, keep_blank_values=True, strict_parsing=True)
            if self.command == "GET":
                if route == PREFIX + "/capabilities" and not query: result = {"protocolVersion": PROTOCOL, "schemaVersion": 1, "operations": sorted(OPERATIONS), "sensorRequests": False, "role": p.role, "deviceId": p.device, "connectionId": p.connection, "principal": p.principal, "destination": p.destination, "validUntilEpochMillis": p.valid_until}
                elif route == PREFIX + "/pending" and set(query) <= {"limit"} and all(len(v) == 1 for v in query.values()): result = self.server.queue.pending(p, int(query.get("limit", ["20"])[0]))
                elif route == PREFIX + "/result" and set(query) == {"actionId"} and len(query["actionId"]) == 1: result = self.server.queue.result(p, query["actionId"][0])
                else: raise ApiError(404, "ROUTE_NOT_FOUND")
            else:
                check(not query and route in {PREFIX + "/requests", PREFIX + "/receipts", PREFIX + "/cancel"}, "ROUTE_NOT_FOUND", 404)
                check(not self.headers.get("Transfer-Encoding"))
                lengths = self.headers.get_all("Content-Length", [])
                check(len(lengths) == 1 and lengths[0].isdigit()); length = int(lengths[0]); check(0 < length <= MAX_BODY, "BODY_TOO_LARGE", 413)
                check(self.headers.get("Content-Type", "").split(";")[0] == "application/json", "CONTENT_TYPE", 415)
                body = self.rfile.read(length); check(len(body) == length)
                def unique(pairs):
                    result = {}
                    for key, value in pairs: check(key not in result, "DUPLICATE_FIELD"); result[key] = value
                    return result
                value = json.loads(body.decode("utf-8"), object_pairs_hook=unique, parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))
                if route.endswith("/requests"): result = self.server.queue.enqueue(p, value)
                elif route.endswith("/receipts"): result = self.server.queue.receipt(p, value)
                else: result = self.server.queue.cancel(p, value)
            self.respond(200, result)
        except ApiError as e: self.respond(e.status, {"code": e.code})
        except (ValueError, KeyError, TypeError, UnicodeError, RecursionError): self.respond(400, {"code": "INVALID_REQUEST"})
        except (TimeoutError, socket.timeout): self.respond(408, {"code": "REQUEST_TIMEOUT"})
        except sqlite3.OperationalError: self.respond(503, {"code": "SERVER_BUSY"})
        except Exception: self.respond(500, {"code": "INTERNAL_ERROR"})
    def respond(self, status, value):
        body = encoded(value)
        if len(body) > MAX_BODY: status, body = 413, encoded({"code": "RESPONSE_TOO_LARGE"})
        try:
            self.send_response(status); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(body))); self.send_header("Cache-Control", "no-store"); self.send_header("X-Content-Type-Options", "nosniff"); self.end_headers(); self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError, TimeoutError): pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True); parser.add_argument("--auth-file", required=True)
    parser.add_argument("--bind", default="127.0.0.1"); parser.add_argument("--port", type=int, default=8790)
    args = parser.parse_args(); os.umask(0o077)
    queue = PhoneQueue(args.database); server = PhoneHttpServer((args.bind, args.port), queue, PhoneAuthorizationFile(args.auth_file))
    try: server.serve_forever(poll_interval=0.5)
    finally: server.server_close(); queue.close()

if __name__ == "__main__": main()

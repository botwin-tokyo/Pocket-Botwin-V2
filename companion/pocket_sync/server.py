"""Pocket sync/1: standard-library, loopback-only SQLite replication companion.

No credentials are generated, no account is created and no server starts on import.
Owner provisions a private JSON authorization file outside the checkout (see README).
"""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import base64
import hashlib
import hmac
import ipaddress
import json
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PROTOCOL = "pocket-sync/1"
MAX_BODY = 1024 * 1024
MAX_PAYLOAD = 256 * 1024
MAX_BATCH = 100
KINDS = {"NOTES": {"NOTE"}, "LISTS": {"TASK_LIST", "LIST_ITEM"}, "CALENDAR": {"CALENDAR_EVENT"}, "CONTACTS": {"CONTACT"}, "HISTORY": {"CONVERSATION"}}
CONTACT_FIELDS = {"displayName", "phones", "emails", "organization", "notes", "sourceLinks", "archived"}
META_FIELDS = {"id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis"}
FIELDS = {
    "NOTE": META_FIELDS | {"title", "body", "pinned", "archived", "provenance", "conflictOf"},
    "TASK_LIST": META_FIELDS | {"title", "archived"},
    "LIST_ITEM": META_FIELDS | {"listId", "title", "completed", "position", "dueDate", "notes"},
    "CALENDAR_EVENT": META_FIELDS | {"title", "schedule", "location", "notes", "reminderMinutesBefore", "archived"},
    "CONTACT": META_FIELDS | CONTACT_FIELDS,
    "CONVERSATION": META_FIELDS | {"title", "messages", "origin"},
}


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False).encode("utf-8")


def check(condition, code="INVALID_REQUEST", status=400):
    if not condition:
        raise ApiError(status, code)


class ApiError(Exception):
    def __init__(self, status, code):
        self.status, self.code = status, code
        super().__init__(code)


def opaque(value):
    return isinstance(value, str) and 0 < len(value) <= 200 and not any(ord(c) < 32 or ord(c) == 127 for c in value)


def integer(value, minimum=0):
    return type(value) is int and minimum <= value < 2**63 - 1


def exact_keys(value, required, optional=()):
    check(isinstance(value, dict) and set(required) <= value.keys() and value.keys() <= set(required) | set(optional))


class AuthorizationFile:
    """Reread on EVERY request: removing/revoking a device immediately denies later requests."""
    def __init__(self, path):
        self.path = Path(path).resolve()
        repo = Path(__file__).resolve().parents[2]
        check(not self.path.is_relative_to(repo), "AUTH_FILE_INSIDE_CHECKOUT", 500)

    def authenticate(self, token):
        try:
            stat = self.path.stat()
            check(stat.st_size <= 128 * 1024, "AUTH_CONFIG_INVALID", 503)
            if os.name == "posix":
                check(stat.st_mode & 0o077 == 0 and stat.st_uid == os.getuid(), "AUTH_CONFIG_PERMISSIONS", 503)
            config = json.loads(self.path.read_text("utf-8"))
            check(config.get("schemaVersion") == 1 and opaque(config.get("destinationId")), "AUTH_CONFIG_INVALID", 503)
            devices = config.get("devices")
            check(isinstance(devices, list) and len(devices) <= 1000, "AUTH_CONFIG_INVALID", 503)
            digest = hashlib.sha256(token.encode()).hexdigest()
            matches = [d for d in devices if isinstance(d, dict) and isinstance(d.get("tokenSha256"), str) and hmac.compare_digest(d["tokenSha256"], digest)]
            check(len(matches) == 1, "DEVICE_REVOKED", 401)
            device = matches[0]
            check(not device.get("revoked", False), "DEVICE_REVOKED", 401)
            check(opaque(device.get("deviceId")) and isinstance(device.get("collections"), dict), "AUTH_CONFIG_INVALID", 503)
            check(len({d.get("deviceId") for d in devices}) == len(devices), "AUTH_CONFIG_INVALID", 503)
            check(set(device["collections"]) <= KINDS.keys(), "AUTH_CONFIG_INVALID", 503)
            return Principal(config["destinationId"], device["deviceId"], device["collections"])
        except ApiError:
            raise
        except (OSError, ValueError, TypeError, AttributeError):
            raise ApiError(503, "AUTH_CONFIG_UNAVAILABLE") from None


class Principal:
    def __init__(self, destination, device, collections):
        self.destination, self.device, self.collections = destination, device, collections

    def scope(self, collection, action=None):
        check(collection in self.collections, "SCOPE_DENIED", 403)
        scope = self.collections[collection]
        check(isinstance(scope, dict), "SCOPE_DENIED", 403)
        direction = scope.get("direction", "BIDIRECTIONAL")
        check(direction in {"BIDIRECTIONAL", "PUSH_ONLY", "PULL_ONLY"}, "SCOPE_DENIED", 403)
        check(action != "push" or direction != "PULL_ONLY", "SCOPE_DENIED", 403)
        check(action != "pull" or direction != "PUSH_ONLY", "SCOPE_DENIED", 403)
        if collection == "CONTACTS":
            check(scope.get("source") == "selected_app_contacts" and scope.get("deviceWritesAllowed") is False, "SCOPE_DENIED", 403)
            check(isinstance(scope.get("recordIds"), list) and bool(scope["recordIds"]) and all(opaque(x) for x in scope["recordIds"]), "SCOPE_DENIED", 403)
            check(isinstance(scope.get("fields"), list) and bool(scope["fields"]) and set(scope["fields"]) <= CONTACT_FIELDS, "SCOPE_DENIED", 403)
            check(scope.get("deletionPolicy") in {"NO_DELETES", "PROPAGATE_TOMBSTONES"} and integer(scope.get("approvedAtEpochMillis"), 1), "SCOPE_DENIED", 403)
        if collection == "HISTORY":
            check(isinstance(scope.get("conversationIds"), list) and bool(scope["conversationIds"]) and all(opaque(x) for x in scope["conversationIds"]), "SCOPE_DENIED", 403)
            check(integer(scope.get("approvedAtEpochMillis"), 1), "SCOPE_DENIED", 403)
        return scope

    def selection(self, value, action):
        exact_keys(value, {"destinationId", "collections"}, {"contactFields"})
        check(value["destinationId"] == self.destination, "SCOPE_DENIED", 403)
        collections = value["collections"]
        check(isinstance(collections, list) and 0 < len(collections) <= 5 and all(isinstance(x, str) for x in collections) and len(set(collections)) == len(collections))
        for collection in collections:
            scope = self.scope(collection, action)
            if collection == "CONTACTS":
                fields = value.get("contactFields", [])
                check(isinstance(fields, list) and bool(fields) and set(fields) <= set(scope["fields"]), "SCOPE_DENIED", 403)
        return collections


SCHEMA = """
CREATE TABLE IF NOT EXISTS metadata(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS records(destination TEXT NOT NULL, collection TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL, tombstoned INTEGER NOT NULL, mutation TEXT NOT NULL, PRIMARY KEY(destination,collection,kind,id));
CREATE TABLE IF NOT EXISTS operations(destination TEXT NOT NULL, device TEXT NOT NULL, operation TEXT NOT NULL, digest TEXT NOT NULL, result TEXT NOT NULL, PRIMARY KEY(destination,device,operation));
CREATE TABLE IF NOT EXISTS changes(sequence INTEGER PRIMARY KEY AUTOINCREMENT, destination TEXT NOT NULL, collection TEXT NOT NULL, mutation TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS changes_scope ON changes(destination,collection,sequence);
CREATE TABLE IF NOT EXISTS issued(destination TEXT NOT NULL, device TEXT NOT NULL, collection TEXT NOT NULL, epoch TEXT NOT NULL, sequence INTEGER NOT NULL, PRIMARY KEY(destination,device,collection,epoch,sequence));
CREATE TABLE IF NOT EXISTS acknowledgements(destination TEXT NOT NULL, device TEXT NOT NULL, collection TEXT NOT NULL, epoch TEXT NOT NULL, sequence INTEGER NOT NULL, PRIMARY KEY(destination,device,collection,epoch));
PRAGMA user_version=1;
"""


class Store:
    def __init__(self, path):
        self.path = str(Path(path).resolve())
        Path(self.path).parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            check(db.execute("PRAGMA user_version").fetchone()[0] in (0, 1), "STORAGE_SCHEMA_UNSUPPORTED", 500)
            db.executescript(SCHEMA)
            db.execute("INSERT OR IGNORE INTO metadata VALUES('epoch',?)", (secrets.token_hex(16),))
            db.execute("INSERT OR IGNORE INTO metadata VALUES('cursor_key',?)", (secrets.token_hex(32),))
        if os.name == "posix":
            os.chmod(self.path, 0o600)

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.path, timeout=2)
        try:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("PRAGMA synchronous=FULL")
            db.execute("PRAGMA foreign_keys=ON")
            with db:
                yield db
        finally:
            db.close()

    def backup(self, target):
        target = Path(target).resolve()
        check(str(target) != self.path and not target.exists(), "BACKUP_TARGET_EXISTS")
        with self.connect() as source, sqlite3.connect(str(target)) as backup:
            source.backup(backup)
        if os.name == "posix": os.chmod(target, 0o600)

    def invalidate_cursors(self):
        with self.connect() as db:
            db.execute("UPDATE metadata SET value=? WHERE key='epoch'", (secrets.token_hex(16),))
            db.execute("DELETE FROM issued")
            db.execute("DELETE FROM acknowledgements")

    @staticmethod
    def metadata(db):
        return dict(db.execute("SELECT key,value FROM metadata"))

    def cursor(self, db, principal, collection, sequence):
        meta = self.metadata(db)
        body = encoded({"e": meta["epoch"], "d": principal.destination, "u": principal.device, "c": collection, "s": sequence})
        raw = base64.urlsafe_b64encode(body).rstrip(b"=").decode()
        sig = hmac.new(bytes.fromhex(meta["cursor_key"]), raw.encode(), hashlib.sha256).hexdigest()
        db.execute("INSERT OR IGNORE INTO issued VALUES(?,?,?,?,?)", (principal.destination, principal.device, collection, meta["epoch"], sequence))
        return {"destinationId": principal.destination, "collection": collection, "value": raw + "." + sig}

    def parse_cursor(self, db, principal, collection, cursor):
        exact_keys(cursor, {"destinationId", "collection", "value"})
        check(cursor["destinationId"] == principal.destination and cursor["collection"] == collection, "CURSOR_INVALID")
        raw = cursor["value"]
        check(isinstance(raw, str) and 0 < len(raw) <= 4096, "CURSOR_INVALID")
        try:
            body, sig = raw.split(".")
            meta = self.metadata(db)
            expected = hmac.new(bytes.fromhex(meta["cursor_key"]), body.encode(), hashlib.sha256).hexdigest()
            check(hmac.compare_digest(sig, expected), "CURSOR_INVALID")
            value = json.loads(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4)))
            check(value.get("d") == principal.destination and value.get("u") == principal.device and value.get("c") == collection and integer(value.get("s")), "CURSOR_INVALID")
            check(value.get("e") == meta["epoch"], "CURSOR_EXPIRED", 410)
            check(db.execute("SELECT 1 FROM issued WHERE destination=? AND device=? AND collection=? AND epoch=? AND sequence=?", (principal.destination, principal.device, collection, meta["epoch"], value["s"])).fetchone() is not None, "CURSOR_INVALID")
            return value["s"], meta["epoch"]
        except ApiError: raise
        except (ValueError, KeyError, TypeError): raise ApiError(400, "CURSOR_INVALID") from None

    def push(self, principal, request):
        exact_keys(request, {"selection", "mutations"})
        collections = principal.selection(request["selection"], "push")
        mutations = request["mutations"]
        check(isinstance(mutations, list) and 0 < len(mutations) <= MAX_BATCH)
        seen = set()
        for mutation in mutations:
            validate_mutation(principal, mutation, collections, request["selection"].get("contactFields", []))
            check(mutation["operationId"] not in seen)
            seen.add(mutation["operationId"])
        result = {"acknowledgedOperationIds": [], "conflicts": []}
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            for mutation in mutations:
                digest = hashlib.sha256(encoded(mutation)).hexdigest()
                op_key = (principal.destination, principal.device, mutation["operationId"])
                previous = db.execute("SELECT digest,result FROM operations WHERE destination=? AND device=? AND operation=?", op_key).fetchone()
                if previous:
                    check(previous[0] == digest, "OPERATION_REUSED", 409)
                    receipt = json.loads(previous[1])
                else:
                    ref = mutation["record"]
                    record_key = (principal.destination, mutation["collection"], ref["kind"], ref["id"])
                    previous_record = db.execute("SELECT revision,tombstoned,mutation FROM records WHERE destination=? AND collection=? AND kind=? AND id=?", record_key).fetchone()
                    revision = previous_record[0] if previous_record else 0
                    old_mutation = json.loads(previous_record[2]) if previous_record else {}
                    if mutation["baseRevision"] != revision or (previous_record and previous_record[1]):
                        receipt = {"conflict": {"operationId": mutation["operationId"], "record": ref, "baseRevision": mutation["baseRevision"], "localRevision": mutation["baseRevision"] + 1, "remoteRevision": revision, "local": mutation.get("payload"), "remote": old_mutation.get("payload"), "conflictedFields": mutation.get("changedFields", [])}}
                    else:
                        canonical = dict(mutation)
                        if mutation["collection"] == "CONTACTS" and mutation.get("payload") is not None:
                            allowed = set(request["selection"]["contactFields"]) | META_FIELDS
                            canonical["payload"] = {k: v for k, v in (old_mutation.get("payload") or {}).items() if k not in allowed}
                            canonical["payload"].update(mutation["payload"])
                        stored = encoded(canonical).decode()
                        db.execute("INSERT OR REPLACE INTO records VALUES(?,?,?,?,?,?,?)", record_key + (revision + 1, int(mutation.get("tombstone") is not None), stored))
                        db.execute("INSERT INTO changes(destination,collection,mutation) VALUES(?,?,?)", (principal.destination, mutation["collection"], stored))
                        receipt = {"ack": mutation["operationId"]}
                    db.execute("INSERT INTO operations VALUES(?,?,?,?,?)", op_key + (digest, encoded(receipt).decode()))
                if "ack" in receipt: result["acknowledgedOperationIds"].append(receipt["ack"])
                else:
                    # A replay/conflict must not disclose fields outside this device's CURRENT scope.
                    conflict = receipt["conflict"].copy()
                    if mutation["collection"] == "CONTACTS":
                        allowed = set(request["selection"]["contactFields"]) | META_FIELDS
                        conflict["remote"] = {k: v for k, v in (conflict["remote"] or {}).items() if k in allowed} if conflict["remote"] is not None else None
                    result["conflicts"].append(conflict)
            check(len(encoded(result)) <= MAX_BODY, "BODY_TOO_LARGE", 413)
        return result

    def pull(self, principal, request):
        exact_keys(request, {"selection", "cursor"}, {"limit"})
        collections = principal.selection(request["selection"], "pull")
        check(len(collections) == 1)
        collection = collections[0]
        limit = request.get("limit", MAX_BATCH)
        check(type(limit) is int and 1 <= limit <= MAX_BATCH)
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            since = self.parse_cursor(db, principal, collection, request["cursor"])[0] if request["cursor"] is not None else 0
            rows = db.execute("SELECT sequence,mutation FROM changes WHERE destination=? AND collection=? AND sequence>? ORDER BY sequence LIMIT ?", (principal.destination, collection, since, limit + 1)).fetchall()
            mutations, sequence, size = [], since, 0
            for seq, raw in rows[:limit]:
                mutation = json.loads(raw)
                if collection == "HISTORY" and mutation["record"]["id"] not in principal.scope(collection)["conversationIds"]:
                    sequence = seq
                    continue
                if collection == "CONTACTS":
                    scope = principal.scope(collection)
                    if mutation["record"]["id"] not in scope["recordIds"]:
                        sequence = seq
                        continue
                    if mutation.get("tombstone") is not None and scope["deletionPolicy"] == "NO_DELETES":
                        sequence = seq
                        continue
                    fields = set(request["selection"]["contactFields"]) | META_FIELDS
                    if mutation.get("payload") is not None: mutation["payload"] = {k: v for k, v in mutation["payload"].items() if k in fields}
                    mutation["changedFields"] = [k for k in mutation.get("changedFields", []) if k in fields]
                length = len(encoded(mutation))
                if mutations and size + length > MAX_BODY - 8192: break
                mutations.append(mutation); sequence = seq; size += length
            more = db.execute("SELECT 1 FROM changes WHERE destination=? AND collection=? AND sequence>? LIMIT 1", (principal.destination, collection, sequence)).fetchone() is not None
            return {"mutations": mutations, "nextCursor": self.cursor(db, principal, collection, sequence), "hasMore": more}

    def ack(self, principal, cursor):
        collection = cursor.get("collection") if isinstance(cursor, dict) else None
        principal.scope(collection, "pull")
        with self.connect() as db:
            sequence, epoch = self.parse_cursor(db, principal, collection, cursor)
            db.execute("INSERT INTO acknowledgements VALUES(?,?,?,?,?) ON CONFLICT(destination,device,collection,epoch) DO UPDATE SET sequence=MAX(sequence,excluded.sequence)", (principal.destination, principal.device, collection, epoch, sequence))
        return {"ok": True}


def validate_mutation(principal, mutation, collections, contact_fields):
    exact_keys(mutation, {"schemaVersion", "destinationId", "collection", "record", "operationId", "baseRevision", "deviceId", "localSequence"}, {"changedFields", "payload", "tombstone"})
    check(type(mutation["schemaVersion"]) is int and mutation["schemaVersion"] == 1, "SCHEMA_MISMATCH", 422)
    check(mutation["destinationId"] == principal.destination and mutation["deviceId"] == principal.device, "SCOPE_DENIED", 403)
    collection = mutation["collection"]
    check(collection in collections, "SCOPE_DENIED", 403)
    scope = principal.scope(collection, "push")
    ref = mutation["record"]
    exact_keys(ref, {"kind", "id"})
    check(ref["kind"] in KINDS[collection] and opaque(ref["id"]) and opaque(mutation["operationId"]))
    check(integer(mutation["baseRevision"]) and integer(mutation["localSequence"]))
    fields = mutation.get("changedFields", [])
    check(isinstance(fields, list) and len(fields) <= 50 and all(isinstance(f, str) and f in FIELDS[ref["kind"]] for f in fields))
    payload, tombstone = mutation.get("payload"), mutation.get("tombstone")
    check((payload is not None) != (tombstone is not None))
    if tombstone is not None:
        exact_keys(tombstone, {"record", "revision", "operationId", "deletedAtEpochMillis"})
        check(tombstone["record"] == ref and tombstone["operationId"] == mutation["operationId"] and integer(tombstone["revision"], 1) and tombstone["revision"] == mutation["baseRevision"] + 1 and integer(tombstone["deletedAtEpochMillis"]))
    else:
        check(isinstance(payload, dict) and len(encoded(payload)) <= MAX_PAYLOAD, "BODY_TOO_LARGE", 413)
        check(payload.keys() <= FIELDS[ref["kind"]] and payload.get("id") == ref["id"])
    if collection == "CONTACTS":
        check(ref["id"] in scope["recordIds"], "SCOPE_DENIED", 403)
        check(tombstone is None or scope["deletionPolicy"] == "PROPAGATE_TOMBSTONES", "SCOPE_DENIED", 403)
        check(payload is None or payload.keys() <= set(contact_fields) | META_FIELDS, "SCOPE_DENIED", 403)
        check(set(fields) <= set(contact_fields) | META_FIELDS, "SCOPE_DENIED", 403)
    if collection == "HISTORY":
        check(ref["id"] in scope["conversationIds"], "SCOPE_DENIED", 403)
        if payload is not None:
            messages = payload.get("messages", [])
            check(isinstance(messages, list) and len(messages) <= 500)
            for message in messages:
                exact_keys(message, {"id", "role", "text"}, {"createdAtEpochMillis"})
                check(opaque(message["id"]) and message["role"] in {"USER", "ASSISTANT", "SYSTEM"} and isinstance(message["text"], str))
            origin = payload.get("origin")
            if origin is not None:
                exact_keys(origin, {"connectionId", "nodeId", "remoteProfile", "remoteSessionId"})
                check(all(opaque(v) for v in origin.values()))


class SyncHttpServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 16
    def __init__(self, address, store, auth):
        check(ipaddress.ip_address(address[0]).is_loopback, "LOOPBACK_BIND_REQUIRED")
        self.store, self.auth = store, auth
        self.slots = threading.BoundedSemaphore(16)
        super().__init__(address, Handler)

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try: super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try: super().process_request_thread(request, client_address)
        finally: self.slots.release()

    def handle_error(self, request, client_address):
        # No traceback/body/address/credential logging. Health/monitoring should check status only.
        pass


class Handler(BaseHTTPRequestHandler):
    server_version = "PocketSync/1"
    sys_version = ""
    protocol_version = "HTTP/1.0"
    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def log_message(self, format, *args):
        pass  # Deliberately zero content/access logs; avoids an unbounded sensitive log sink.

    def do_GET(self): self.dispatch("GET")
    def do_POST(self): self.dispatch("POST")

    def dispatch(self, method):
        try:
            if method == "GET" and self.path == "/healthz":
                with self.server.store.connect() as db: db.execute("SELECT 1").fetchone()
                return self.respond(200, {"ok": True, "protocol": PROTOCOL, "schemaVersion": 1})
            routes = {("GET", "/pocket-sync/v1/capabilities"), ("POST", "/pocket-sync/v1/push"), ("POST", "/pocket-sync/v1/pull"), ("POST", "/pocket-sync/v1/ack")}
            check((method, self.path) in routes, "ROUTE_NOT_FOUND", 404)
            authorization = self.headers.get_all("Authorization", [])
            check(len(authorization) == 1 and authorization[0].startswith("Bearer "), "DEVICE_REVOKED", 401)
            token = authorization[0][7:]
            check(16 <= len(token) <= 4096 and all(33 <= ord(c) <= 126 for c in token), "DEVICE_REVOKED", 401)
            principal = self.server.auth.authenticate(token)
            if method == "GET":
                supported = []
                for collection in principal.collections:
                    try: principal.scope(collection); supported.append(collection)
                    except ApiError: pass
                return self.respond(200, {"compatible": True, "protocolVersion": PROTOCOL, "supportedCollections": supported, "reason": None})
            check(not self.headers.get("Transfer-Encoding"), "INVALID_REQUEST")
            lengths = self.headers.get_all("Content-Length", [])
            check(len(lengths) == 1 and lengths[0].isdigit(), "INVALID_REQUEST")
            length = int(lengths[0])
            check(0 < length <= MAX_BODY, "BODY_TOO_LARGE", 413)
            check(self.headers.get("Content-Type", "").split(";")[0] == "application/json", "INVALID_REQUEST", 415)
            body = self.rfile.read(length)
            check(len(body) == length)
            try: value = json.loads(body.decode("utf-8"), parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))
            except (ValueError, UnicodeError, RecursionError): raise ApiError(400, "INVALID_REQUEST") from None
            route = self.path.rsplit("/", 1)[1]
            result = getattr(self.server.store, route)(principal, value)
            self.respond(200, result)
        except ApiError as error: self.respond(error.status, {"code": error.code})
        except sqlite3.OperationalError: self.respond(503, {"code": "SERVER_BUSY"})
        except (TimeoutError, socket.timeout): self.respond(408, {"code": "REQUEST_TIMEOUT"})
        except (ValueError, TypeError, KeyError, RecursionError): self.respond(400, {"code": "INVALID_REQUEST"})
        except Exception: self.respond(500, {"code": "INTERNAL_ERROR"})

    def respond(self, status, value):
        body = encoded(value)
        if len(body) > MAX_BODY:
            status, body = 413, encoded({"code": "BODY_TOO_LARGE"})
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers(); self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError, TimeoutError): pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True)
    commands = parser.add_subparsers(dest="command", required=True)
    serve = commands.add_parser("serve")
    serve.add_argument("--auth-file", required=True)
    serve.add_argument("--bind", default="127.0.0.1")
    serve.add_argument("--port", default=8789, type=int)
    backup = commands.add_parser("backup"); backup.add_argument("--output", required=True)
    commands.add_parser("invalidate-cursors")
    args = parser.parse_args()
    os.umask(0o077)
    store = Store(args.database)
    if args.command == "backup": store.backup(args.output)
    elif args.command == "invalidate-cursors": store.invalidate_cursors()
    else:
        server = SyncHttpServer((args.bind, args.port), store, AuthorizationFile(args.auth_file))
        try: server.serve_forever(poll_interval=0.5)
        finally: server.server_close()


if __name__ == "__main__": main()

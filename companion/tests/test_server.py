import concurrent.futures
import copy
import hashlib
import http.client
import json
import os
from pathlib import Path
import tempfile
import threading
import unittest

from pocket_sync.server import ApiError, AuthorizationFile, Store, SyncHttpServer


class ServerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="pocket-sync-test-")
        self.directory = Path(self.temp.name)
        self.tokens = {name: "ephemeral-test-only-token-" + name for name in ["a", "b", "other"]}
        self.config = {"schemaVersion": 1, "destinationId": "test-destination", "devices": [
            {"deviceId": name, "tokenSha256": hashlib.sha256(token.encode()).hexdigest(), "collections": {"NOTES": {}, "LISTS": {}, "CALENDAR": {}}} for name, token in self.tokens.items()]}
        self.auth = self.directory / "auth.json"
        self.save_auth()
        self.store = Store(self.directory / "sync.sqlite")
        self.server = SyncHttpServer(("127.0.0.1", 0), self.store, AuthorizationFile(self.auth))
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown(); self.server.server_close(); self.thread.join()
        self.temp.cleanup()

    def save_auth(self):
        self.auth.write_text(json.dumps(self.config))
        os.chmod(self.auth, 0o600)

    def request(self, route, body=None, device="a", token=None, raw=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        headers = {"Authorization": "Bearer " + (token or self.tokens[device]), "Content-Type": "application/json"}
        data = raw if raw is not None else json.dumps(body).encode() if body is not None else None
        connection.request("POST" if data is not None else "GET", "/pocket-sync/v1/" + route, body=data, headers=headers)
        response = connection.getresponse()
        status, result = response.status, json.loads(response.read())
        connection.close()
        return status, result

    def selection(self, collection="NOTES", fields=None):
        return {"destinationId": "test-destination", "collections": [collection], "contactFields": fields or []}

    def mutation(self, operation="op-1", device="a", base=0, record="note-1", text="hello", collection="NOTES", kind="NOTE"):
        return {"schemaVersion": 1, "destinationId": "test-destination", "collection": collection, "record": {"kind": kind, "id": record}, "operationId": operation, "baseRevision": base, "deviceId": device, "localSequence": 0, "changedFields": ["title"], "payload": {"id": record, "title": text}, "tombstone": None}

    def push(self, mutation, device="a", fields=None):
        return self.request("push", {"selection": self.selection(mutation["collection"], fields), "mutations": [mutation]}, device)

    def pull(self, cursor=None, device="a", collection="NOTES", fields=None, limit=100):
        return self.request("pull", {"selection": self.selection(collection, fields), "cursor": cursor, "limit": limit}, device)

    def test_capabilities_and_routes_require_auth(self):
        status, result = self.request("capabilities")
        self.assertEqual(200, status); self.assertEqual("pocket-sync/1", result["protocolVersion"])
        self.assertEqual(401, self.request("capabilities", token="wrong-test-token-long-enough")[0])
        self.assertEqual(404, self.request("invented-harness-route")[0])
        self.assertEqual(403, self.pull(collection="CONTACTS", fields=["displayName"])[0])

    def test_crash_after_accept_before_ack_replay_and_restart(self):
        mutation = self.mutation()
        accepted = self.push(mutation)
        self.store = Store(self.directory / "sync.sqlite")  # durable process-reopen boundary
        self.server.store = self.store
        self.assertEqual(accepted, self.push(mutation))
        status, page = self.pull(device="b")
        self.assertEqual(200, status); self.assertEqual([mutation], page["mutations"])
        self.assertEqual((200, {"ok": True}), self.request("ack", page["nextCursor"], device="b"))
        self.assertEqual((200, {"ok": True}), self.request("ack", page["nextCursor"], device="b"))
        self.assertEqual([], self.pull(page["nextCursor"], device="b")[1]["mutations"])

    def test_conflict_preserves_both_versions_not_clock_winner(self):
        self.assertEqual(200, self.push(self.mutation(text="original"))[0])
        first = self.mutation("edit-a", base=1, text="first offline edit")
        second = self.mutation("edit-b", device="b", base=1, text="second offline edit")
        first["payload"]["updatedAtEpochMillis"] = 1
        second["payload"]["updatedAtEpochMillis"] = 99999999999999
        self.assertEqual(200, self.push(first)[0])
        status, result = self.push(second, "b")
        self.assertEqual(200, status); self.assertEqual([], result["acknowledgedOperationIds"])
        self.assertEqual(first["payload"], result["conflicts"][0]["remote"])
        self.assertEqual(second["payload"], result["conflicts"][0]["local"])
        self.assertEqual((status, result), self.push(second, "b"))
        self.assertEqual(2, len(self.pull()[1]["mutations"]))

    def test_tombstone_blocks_old_and_explicit_revision_resurrection(self):
        self.push(self.mutation())
        deletion = self.mutation("delete", base=1)
        deletion["payload"] = None
        deletion["tombstone"] = {"record": deletion["record"], "revision": 2, "operationId": "delete", "deletedAtEpochMillis": 1}
        self.assertEqual(["delete"], self.push(deletion)[1]["acknowledgedOperationIds"])
        for operation, base in [("stale", 1), ("attempt-recreate", 2)]:
            result = self.push(self.mutation(operation, "b", base), "b")[1]
            self.assertTrue(result["conflicts"]); self.assertIsNone(result["conflicts"][0]["remote"])
        self.assertIsNotNone(self.pull(device="b")[1]["mutations"][-1]["tombstone"])

    def test_idempotency_key_reuse_and_whole_batch_rollback(self):
        self.push(self.mutation())
        changed = self.mutation(text="changed")
        fresh = self.mutation("fresh", record="another")
        status, result = self.request("push", {"selection": self.selection(), "mutations": [fresh, changed]})
        self.assertEqual((409, {"code": "OPERATION_REUSED"}), (status, result))
        self.assertEqual(1, len(self.pull()[1]["mutations"]))

    def test_concurrent_offline_edit_only_one_accepted(self):
        self.push(self.mutation())
        mutations = [self.mutation("edit-" + device, device, 1, text=device) for device in ["a", "b"]]
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda value: self.push(value, value["deviceId"]), mutations))
        self.assertEqual([200, 200], [r[0] for r in results])
        self.assertEqual(1, sum(len(r[1]["acknowledgedOperationIds"]) for r in results))
        self.assertEqual(1, sum(len(r[1]["conflicts"]) for r in results))

    def test_cursor_scope_tamper_expiry_and_page_replay(self):
        for i in range(3): self.push(self.mutation("op-" + str(i), record="n" + str(i)))
        status, page = self.pull(device="b", limit=1)
        self.assertEqual(200, status); self.assertTrue(page["hasMore"])
        cursor = page["nextCursor"]
        self.assertEqual(400, self.pull(cursor, device="a")[0])
        self.assertEqual(self.pull(cursor, device="b", limit=1), self.pull(cursor, device="b", limit=1))
        invalid = copy.deepcopy(cursor); invalid["value"] += "0"
        self.assertEqual(400, self.request("ack", invalid, "b")[0])
        self.store.invalidate_cursors()
        self.assertEqual((410, {"code": "CURSOR_EXPIRED"}), self.pull(cursor, device="b"))
        self.assertEqual(3, len(self.pull(device="b")[1]["mutations"]))

    def test_revocation_and_device_impersonation_and_destination(self):
        self.assertEqual(403, self.push(self.mutation(device="b"))[0])
        mutation = self.mutation(); mutation["destinationId"] = "elsewhere"
        self.assertEqual(403, self.push(mutation)[0])
        self.config["devices"][0]["revoked"] = True; self.save_auth()
        self.assertEqual(401, self.request("capabilities")[0])
        self.assertEqual(200, self.request("capabilities", device="b")[0])

    def test_schema_unknown_fields_body_and_invalid_json(self):
        mutation = self.mutation(); mutation["schemaVersion"] = 99
        self.assertEqual(422, self.push(mutation)[0])
        mutation = self.mutation(); mutation["payload"]["apiKey"] = "must-not-sync"
        self.assertEqual(400, self.push(mutation)[0])
        self.assertEqual(400, self.request("push", raw=b"{invalid")[0])
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        connection.putrequest("POST", "/pocket-sync/v1/push")
        connection.putheader("Authorization", "Bearer " + self.tokens["a"])
        connection.putheader("Content-Type", "application/json")
        connection.putheader("Content-Length", str(1024 * 1024 + 1))
        connection.endheaders()  # Server rejects declared size without reading an oversized body.
        response = connection.getresponse()
        self.assertEqual(413, response.status)
        response.read(); connection.close()

    def contacts_scope(self, device, fields):
        self.config["devices"][device]["collections"]["CONTACTS"] = {"source": "selected_app_contacts", "recordIds": ["c1"], "fields": fields, "direction": "BIDIRECTIONAL", "deletionPolicy": "PROPAGATE_TOMBSTONES", "approvedAtEpochMillis": 1, "deviceWritesAllowed": False}
        self.save_auth()

    def test_contacts_enforce_fields_both_directions_and_preserve_unselected(self):
        self.contacts_scope(0, ["displayName", "phones"])
        self.contacts_scope(1, ["displayName"])
        contact = self.mutation(collection="CONTACTS", kind="CONTACT", record="c1")
        contact["changedFields"] = ["displayName", "phones"]
        contact["payload"] = {"id": "c1", "displayName": "First", "phones": [{"value": "fixture", "label": "test"}]}
        self.assertEqual(200, self.push(contact, fields=["displayName", "phones"])[0])
        status, page = self.pull(device="b", collection="CONTACTS", fields=["displayName"])
        self.assertEqual(200, status); self.assertNotIn("phones", page["mutations"][0]["payload"])
        self.assertEqual(403, self.pull(device="b", collection="CONTACTS", fields=["phones"])[0])
        update = copy.deepcopy(contact); update.update(operationId="edit", deviceId="b", baseRevision=1)
        update["changedFields"] = ["displayName"]; update["payload"] = {"id": "c1", "displayName": "Second"}
        self.assertEqual(200, self.push(update, "b", ["displayName"])[0])
        last = self.pull(collection="CONTACTS", fields=["displayName", "phones"])[1]["mutations"][-1]
        self.assertIn("phones", last["payload"])

    def test_history_requires_selected_conversations_and_rejects_executable_data(self):
        self.config["devices"][0]["collections"]["HISTORY"] = {"conversationIds": ["selected"], "approvedAtEpochMillis": 1}
        self.save_auth()
        history = self.mutation(collection="HISTORY", kind="CONVERSATION", record="selected")
        history["payload"] = {"id": "selected", "title": "Archive", "messages": [{"id": "m1", "role": "ASSISTANT", "text": "Display only"}]}
        self.assertEqual(200, self.push(history)[0])
        dangerous = copy.deepcopy(history); dangerous["operationId"] = "bad"; dangerous["payload"]["messages"][0]["toolCalls"] = []
        self.assertEqual(400, self.push(dangerous)[0])
        history["record"]["id"] = "unselected"; history["payload"]["id"] = "unselected"
        self.assertEqual(403, self.push(history)[0])

    def test_list_move_and_calendar_edit_conflicts_preserve_both(self):
        for collection, kind, record in [("LISTS", "LIST_ITEM", "item-1"), ("CALENDAR", "CALENDAR_EVENT", "event-1")]:
            original = self.mutation("create-" + record, record=record, collection=collection, kind=kind)
            self.assertEqual(200, self.push(original)[0])
            first = copy.deepcopy(original); first.update(operationId="first-" + record, baseRevision=1)
            second = copy.deepcopy(original); second.update(operationId="second-" + record, baseRevision=1, deviceId="b")
            first["payload"]["title"] = "first"; second["payload"]["title"] = "second"
            self.assertEqual(200, self.push(first)[0])
            result = self.push(second, "b")[1]
            self.assertEqual("first", result["conflicts"][0]["remote"]["title"])
            self.assertEqual("second", result["conflicts"][0]["local"]["title"])

    def test_contact_selected_record_direction_and_delete_policy(self):
        self.contacts_scope(0, ["displayName"])
        scope = self.config["devices"][0]["collections"]["CONTACTS"]
        contact = self.mutation(collection="CONTACTS", kind="CONTACT", record="c2")
        contact["changedFields"] = ["displayName"]; contact["payload"] = {"id": "c2", "displayName": "Excluded"}
        self.assertEqual(403, self.push(contact, fields=["displayName"])[0])
        contact["record"]["id"] = "c1"; contact["payload"]["id"] = "c1"
        scope["direction"] = "PULL_ONLY"; self.save_auth()
        self.assertEqual(403, self.push(contact, fields=["displayName"])[0])
        scope["direction"] = "PUSH_ONLY"; self.save_auth()
        self.assertEqual(403, self.pull(collection="CONTACTS", fields=["displayName"])[0])
        scope["direction"] = "BIDIRECTIONAL"; scope["deletionPolicy"] = "NO_DELETES"; self.save_auth()
        contact["payload"] = None
        contact["tombstone"] = {"record": contact["record"], "revision": 1, "operationId": contact["operationId"], "deletedAtEpochMillis": 1}
        self.assertEqual(403, self.push(contact, fields=["displayName"])[0])

    def test_acknowledgements_never_regress(self):
        self.push(self.mutation())
        first = self.pull()[1]["nextCursor"]
        self.push(self.mutation("next", record="note-2"))
        second = self.pull(first)[1]["nextCursor"]
        self.request("ack", second); self.request("ack", first)
        with self.store.connect() as db:
            self.assertEqual(2, db.execute("SELECT sequence FROM acknowledgements WHERE device='a'").fetchone()[0])

    def test_backup_keeps_records_and_receipts(self):
        self.push(self.mutation())
        backup = self.directory / "backup.sqlite"
        self.store.backup(backup)
        self.server.store = Store(backup)
        self.assertEqual(["op-1"], self.push(self.mutation())[1]["acknowledgedOperationIds"])
        self.assertEqual(1, len(self.pull()[1]["mutations"]))
        with self.assertRaises(ApiError): self.store.backup(backup)

    def test_auth_file_permissions_and_non_loopback_rejected(self):
        os.chmod(self.auth, 0o644)
        self.assertEqual(503, self.request("capabilities")[0])
        with self.assertRaises(ApiError): SyncHttpServer(("0.0.0.0", 0), self.store, AuthorizationFile(self.auth))


if __name__ == "__main__": unittest.main()

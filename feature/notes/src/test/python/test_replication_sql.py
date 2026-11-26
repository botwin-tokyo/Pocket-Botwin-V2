"""Host SQLite checks of all four real v2 trigger sets and new DAO query strings.

This verifies SQL/transaction assumptions, not Android Room execution. The owning
features' ReplicaTransactionTest classes exercise the actual Kotlin paths on device.
Run from any directory: python feature/notes/src/test/python/test_replication_sql.py
"""
import json
import pathlib
import re
import sqlite3
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[5]


class FeatureReplicaSqlTest(unittest.TestCase):
    def check_feature(self, feature, cap, table):
        base = ROOT / f"feature/{feature}"
        journal = (base / f"src/main/java/com/pocketbotwin/feature/{feature}/data/FeatureJournal.kt").read_text()
        schema_file = base / f"schemas/com.pocketbotwin.feature.{feature}.data.{cap}Database/1.json"
        schema = json.loads(schema_file.read_text())["database"]
        db = sqlite3.connect(":memory:", isolation_level=None)
        try:
            for entity in schema["entities"]:
                db.execute(entity["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
                for index in entity.get("indices", []):
                    db.execute(index["createSql"].replace("${TABLE_NAME}", entity["tableName"]))
            # Only the actual production statement list, not migration seeding statements.
            statements = journal.split("val statements:List<String> = listOf(", 1)[1].split("val migration", 1)[0]
            for sql in re.findall(r'"""(.*?)"""', statements, re.S):
                db.execute(sql)
            columns = list(db.execute(f"PRAGMA table_info({table})"))

            def put(record, revision=1):
                values = []
                for _, name, typ, *_ in columns:
                    if name == "id": value = record
                    elif name == "payload": value = json.dumps({"id": record, "revision": revision, "title": record})
                    elif name == "revision": value = revision
                    elif typ == "TEXT": value = record
                    else: value = 0
                    values.append(value)
                db.execute(f"INSERT INTO {table} ({','.join(c[1] for c in columns)}) VALUES ({','.join('?' for _ in columns)})", values)

            for index in range(30): put(f"unselected-{index}")
            put("selected")
            selected_sql = re.search(r'@Query\("([^"]*recordId IN \(:recordIds\)[^"]*)"\)', journal).group(1)
            selected = db.execute(selected_sql, {"after": -1, "limit": 1, "recordIds": "selected"}).fetchall()
            self.assertEqual("selected", selected[0][3])
            self.assertEqual(1, len(selected))
            self.assertEqual(31, db.execute("SELECT COUNT(*) FROM mutation_journal").fetchone()[0])
            # Receipt, row, lineage metadata and suppression share one SQL transaction.
            db.execute("BEGIN")
            db.execute("UPDATE journal_control SET suppress=1 WHERE id=1")
            put("remote")
            db.execute("INSERT INTO inbox_receipts VALUES ('incoming:device-op','digest','APPLIED:1')")
            db.execute("INSERT INTO sync_conflicts VALUES ('state:lineage','{}')")
            db.execute("UPDATE journal_control SET suppress=0 WHERE id=1")
            db.execute("COMMIT")
            self.assertEqual(31, db.execute("SELECT COUNT(*) FROM mutation_journal").fetchone()[0])
            # An operation-ID collision aborts the accompanying record write atomically.
            db.execute("BEGIN")
            db.execute("UPDATE journal_control SET suppress=1 WHERE id=1")
            put("must-rollback")
            with self.assertRaises(sqlite3.IntegrityError):
                db.execute("INSERT INTO inbox_receipts VALUES ('incoming:device-op','changed','APPLIED:1')")
            db.execute("ROLLBACK")
            self.assertIsNone(db.execute(f"SELECT id FROM {table} WHERE id='must-rollback'").fetchone())
            self.assertEqual(0, db.execute("SELECT suppress FROM journal_control WHERE id=1").fetchone()[0])
            db.execute("INSERT INTO sync_conflicts VALUES ('conflict:device-op','{}')")
            conflict_sql = re.search(r'@Query\("([^"]*operationId LIKE \'conflict:%\'[^"]*)"\)', journal).group(1)
            self.assertEqual([("conflict:device-op", "{}")], db.execute(conflict_sql).fetchall())
            db.execute(f"UPDATE {table} SET payload='',deleted=1,revision=2 WHERE id='selected'")
            tombstone = db.execute("SELECT deleted,revision,payload FROM mutation_journal WHERE recordId='selected'").fetchall()
            self.assertEqual([(1, 2, "")], tombstone)
        finally:
            db.close()

    def test_notes(self): self.check_feature("notes", "Notes", "notes")
    def test_calendar(self): self.check_feature("calendar", "Calendar", "events")
    def test_contacts(self): self.check_feature("contacts", "Contacts", "contacts")
    def test_lists(self): self.check_feature("lists", "Lists", "task_lists")


if __name__ == "__main__":
    unittest.main()

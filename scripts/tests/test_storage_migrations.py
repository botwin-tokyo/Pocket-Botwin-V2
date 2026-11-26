"""Exercise exact shipped v1->v2 SQL with SQLite, in addition to opt-in Room device tests."""
import json, re, sqlite3, unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
CONFIG={"notes":("notes","NOTE"),"calendar":("events","CALENDAR_EVENT"),"contacts":("contacts","CONTACT"),"lists":("task_lists","TASK_LIST"),"home":("conversations","CONVERSATION")}

class FeatureMigrationTests(unittest.TestCase):
    def build(self,feature):
        schema=json.loads(next((ROOT/f"feature/{feature}/schemas").glob("*/1.json")).read_text())["database"]
        db=sqlite3.connect(":memory:")
        for entity in schema["entities"]:
            db.execute(entity["createSql"].replace("${TABLE_NAME}",entity["tableName"]))
            for index in entity.get("indices",[]):
                db.execute(index["createSql"].replace("${TABLE_NAME}",entity["tableName"]))
        table,kind=CONFIG[feature]
        columns=db.execute(f"PRAGMA table_info({table})").fetchall()
        values={x[1]:("r" if x[1]=="id" else "payload-before" if x[1]=="payload" else "original" if x[2]=="TEXT" else 1 if x[1]=="revision" else 0) for x in columns}
        db.execute(f"INSERT INTO {table} ({','.join(values)}) VALUES({','.join('?' for _ in values)})",list(values.values()))
        source=(ROOT/f"feature/{feature}/src/main/java/com/pocketbotwin/feature/{feature}/data/FeatureJournal.kt").read_text()
        statements=re.findall(r'"""(.*?)"""',source,re.S)
        for sql in statements:db.execute(sql)
        db.commit()
        self.assertEqual("payload-before",db.execute(f"SELECT payload FROM {table} WHERE id='r'").fetchone()[0])
        return db,table,kind
    def test_every_feature_upgrade_preserves_rows_and_bootstraps(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                row=db.execute("SELECT kind,recordId,baseRevision,revision,payload FROM mutation_journal").fetchone()
                self.assertEqual((kind,"r",0,1,"payload-before"),row)
                self.assertEqual(0,db.execute("PRAGMA foreign_key_check").fetchall().__len__())
    def test_write_and_journal_rollback_together(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                db.execute("BEGIN")
                db.execute(f"UPDATE {table} SET revision=2,payload='after' WHERE id='r'")
                self.assertEqual(2,db.execute("SELECT COUNT(*) FROM mutation_journal").fetchone()[0])
                db.rollback()
                self.assertEqual((1,"payload-before"),db.execute(f"SELECT revision,payload FROM {table}").fetchone())
                self.assertEqual(1,db.execute("SELECT COUNT(*) FROM mutation_journal").fetchone()[0])
    def test_replace_dao_path_preserves_true_revision_precondition(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                columns=[r[1] for r in db.execute(f"PRAGMA table_info({table})")]
                values=dict(zip(columns,db.execute(f"SELECT * FROM {table}").fetchone()));values.update(revision=2,payload="after")
                db.execute(f"INSERT OR REPLACE INTO {table} ({','.join(values)}) VALUES({','.join('?' for _ in values)})",list(values.values()))
                self.assertEqual((1,2,"after"),db.execute("SELECT baseRevision,revision,payload FROM mutation_journal ORDER BY sequence DESC LIMIT 1").fetchone())
    def test_failed_journal_write_cannot_commit_content(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                db.execute("CREATE TRIGGER fail_journal BEFORE INSERT ON mutation_journal BEGIN SELECT RAISE(ABORT,'simulated storage failure'); END")
                with self.assertRaises(sqlite3.DatabaseError):db.execute(f"UPDATE {table} SET revision=2,payload='unsaved' WHERE id='r'")
                db.rollback()
                self.assertEqual((1,"payload-before"),db.execute(f"SELECT revision,payload FROM {table}").fetchone())
    def test_remote_apply_receipt_and_echo_suppression_are_atomic(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                db.execute("BEGIN")
                db.execute("UPDATE journal_control SET suppress=1 WHERE id=1")
                db.execute(f"UPDATE {table} SET revision=2,payload='remote' WHERE id='r'")
                db.execute("INSERT INTO inbox_receipts VALUES('op','digest','APPLIED')")
                db.execute("UPDATE journal_control SET suppress=0 WHERE id=1")
                db.commit()
                self.assertEqual(1,db.execute("SELECT COUNT(*) FROM mutation_journal").fetchone()[0])
                self.assertEqual(1,db.execute("SELECT COUNT(*) FROM inbox_receipts").fetchone()[0])
                with self.assertRaises(sqlite3.IntegrityError):db.execute("INSERT INTO inbox_receipts VALUES('op','changed','APPLIED')")
    def test_delete_retains_identity_without_old_outbox_content(self):
        for feature in CONFIG:
            with self.subTest(feature=feature):
                db,table,kind=self.build(feature)
                if feature=="home":db.execute(f"DELETE FROM {table} WHERE id='r'")
                else:db.execute(f"UPDATE {table} SET revision=2,payload='',deleted=1 WHERE id='r'")
                self.assertEqual((kind,"r",1,2,"",1),db.execute("SELECT kind,recordId,baseRevision,revision,payload,deleted FROM mutation_journal").fetchone())
    def test_local_storage_never_silently_resets(self):
        for file in ROOT.glob("feature/*/src/main/**/*.kt"):
            self.assertNotIn("fallbackToDestructiveMigration",file.read_text(),str(file))

if __name__=="__main__":unittest.main()

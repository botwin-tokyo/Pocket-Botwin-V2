from pathlib import Path
import unittest, xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
class BackupPolicyTests(unittest.TestCase):
    def test_all_os_backup_surfaces_exclude_private_content_and_secrets(self):
        legacy=ET.parse(ROOT/'app/src/main/res/xml/backup_rules.xml').getroot()
        modern=ET.parse(ROOT/'app/src/main/res/xml/data_extraction_rules.xml').getroot()
        for policy in [legacy,modern.find('cloud-backup'),modern.find('device-transfer')]:
            self.assertIsNotNone(policy)
            excludes={(x.attrib['domain'],x.attrib['path']) for x in policy.findall('exclude')}
            self.assertTrue({(domain,'.') for domain in ['root','database','sharedpref','file','external']}<=excludes)
    def test_release_manifest_disables_unexpected_cleartext_and_backup(self):
        root=ET.parse(ROOT/'app/src/main/AndroidManifest.xml').getroot();app=root.find('application');ns='{http://schemas.android.com/apk/res/android}'
        self.assertEqual('false',app.attrib[ns+'allowBackup'])
        self.assertEqual('false',app.attrib[ns+'usesCleartextTraffic'])
    def test_instrumentation_migration_assets_match_authoritative_schema(self):
        for f in ['home','notes','lists','contacts','calendar']:
            schema=next((ROOT/f'feature/{f}/schemas').glob('*/1.json'))
            self.assertEqual(schema.read_bytes(),(ROOT/f'feature/{f}/src/androidTest/assets'/schema.parent.name/'1.json').read_bytes())
if __name__=='__main__':unittest.main()

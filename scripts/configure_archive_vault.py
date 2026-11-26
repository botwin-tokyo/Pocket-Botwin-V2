"""Provision Archive read access on an explicitly selected debug phone. Never copies recovery material."""
import argparse, json, os, re, subprocess
from pathlib import Path
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', required=True)
parser.add_argument('--spec', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
adb = 'adb'
package = 'com.pocketbotwin.app.debug'
def call(*command, data=None):
    r = subprocess.run([str(adb), '-s', args.serial, *command], input=data, capture_output=True, timeout=180)
    if r.returncode: raise RuntimeError('Device operation failed; output withheld')
    return r.stdout
spec = args.spec.read_text(encoding='utf-8-sig')
url = re.search(r'API origin:\s*(https://[^\s]+)', spec).group(1)
key = re.findall(r'```[^\n]*\n(.*?)```', spec, re.S)[0].strip()
if not key or len(key) > 8192 or any(ord(c) < 33 or ord(c) > 126 for c in key):
    raise RuntimeError('Unsupported private key format')
call('install', '-r', str(root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
try:
    call('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/archive-setup-private.json'", data=json.dumps({'url':url,'apiKey':key}).encode())
    result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'archiveSetup', 'true', '-e', 'class',
        'com.pocketbotwin.app.ArchiveVaultDeviceTest#configureAndList', package + '.test/androidx.test.runner.AndroidJUnitRunner')
    if b'OK (1 test)' not in result: raise RuntimeError('Archive provisioning failed; output withheld')
finally:
    call('shell', 'run-as', package, 'rm', '-f', 'files/archive-setup-private.json')
result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'archiveVerify', 'true', '-e', 'class',
    'com.pocketbotwin.app.ArchiveVaultDeviceTest#savedKeyWorksAfterProcessRestart', package + '.test/androidx.test.runner.AndroidJUnitRunner')
if b'OK (1 test)' not in result: raise RuntimeError('Saved-key verification failed; output withheld')
call('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity')
print('Archive configured in Keystore; authenticated list and saved-key restart checks passed. Temporary handoff deleted.')

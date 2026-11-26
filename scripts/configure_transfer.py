"""Provision Transfer inbox access on an explicitly selected debug phone. Never copies recovery material."""
import argparse, json, os, re, subprocess
from pathlib import Path
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--url', required=True)
parser.add_argument('--serial', required=True)
parser.add_argument('--spec', type=Path, required=True)
parser.add_argument('--fixture', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
adb = 'adb'
package = 'com.pocketbotwin.app.debug'
def call(*command, data=None):
    r = subprocess.run([str(adb), '-s', args.serial, *command], input=data, capture_output=True, timeout=180)
    if r.returncode: raise RuntimeError('Device operation failed; output withheld')
    return r.stdout
spec = args.spec.read_text(encoding='utf-8-sig')
url = args.url
delivery = json.loads(args.fixture.read_text())['deliveryId']
key = re.findall(r'```[^\n]*\n(.*?)```', spec, re.S)[0].strip()
if not key or len(key) > 8192 or any(ord(c) < 33 or ord(c) > 126 for c in key):
    raise RuntimeError('Unsupported private key format')
call('install', '-r', str(root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
try:
    call('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/transfer-setup-private.json'", data=json.dumps({'url':url,'apiKey':key,'deliveryId':delivery}).encode())
    result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'transferSetup', 'true', '-e', 'class',
        'com.pocketbotwin.app.TransferDeviceTest#configureAndReceiveSyntheticFixture', package + '.test/androidx.test.runner.AndroidJUnitRunner')
    if b'OK (1 test)' not in result: raise RuntimeError('Archive provisioning failed; output withheld')
finally:
    call('shell', 'run-as', package, 'rm', '-f', 'files/transfer-setup-private.json')
result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'transferVerify', 'true', '-e', 'class',
    'com.pocketbotwin.app.TransferDeviceTest#savedConnectionAndFilesSurviveRestart', package + '.test/androidx.test.runner.AndroidJUnitRunner')
if b'OK (1 test)' not in result: raise RuntimeError('Saved-key verification failed; output withheld')
call('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity', '--ez', 'open_transfer', 'true')
print('Transfer configured in Keystore; four synthetic files verified and saved-key/offline restart checks passed. Temporary handoff deleted.')

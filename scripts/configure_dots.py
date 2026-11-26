"""Provision a selected debug device from the private Dots specification, without logging keys."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', required=True)
parser.add_argument('--spec', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
adb = 'adb'
package = 'com.pocketbotwin.app.debug'
def call(*command, data=None):
    result = subprocess.run([str(adb), '-s', args.serial, *command], input=data, capture_output=True, timeout=180)
    if result.returncode:
        raise RuntimeError('Device operation failed; output withheld to protect credentials')
    return result.stdout

text = args.spec.read_text(encoding='utf-8-sig')
config = json.loads(re.search(r'```json\s*(.*?)```', text, re.S).group(1))
private = {k: config[k] for k in ('baseUrl', 'dotId', 'apiKey')}
call('install', '-r', str(root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
try:
    call('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/dots-setup-private.json'", data=json.dumps(private).encode())
    result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'dotsSetup', 'true', '-e', 'class',
                  'com.pocketbotwin.app.DotsDeviceTest#configure', package + '.test/androidx.test.runner.AndroidJUnitRunner')
    if b'OK (1 test)' not in result:
        raise RuntimeError('Dots setup failed; output withheld to protect credentials')
finally:
    call('shell', 'run-as', package, 'rm', '-f', 'files/dots-setup-private.json')
    call('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity', '--ez', 'open_health', 'true')
print('Dots profile configured with Keystore credential; private fixture removed; Health reopened.')

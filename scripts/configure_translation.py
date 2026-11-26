"""Provision model keys from private API docs into one explicitly selected debug device.
No credentials enter argv, logs, source control or APKs. Build both debug APKs first.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', required=True)
parser.add_argument('--ocr-url', required=True)
parser.add_argument('--translation-url', required=True)
parser.add_argument('--ocr-doc', type=Path, required=True)
parser.add_argument('--translation-doc', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
adb = 'adb'
package = 'com.pocketbotwin.app.debug'
def call(*command, data=None):
    result = subprocess.run([str(adb), '-s', args.serial, *command], input=data, capture_output=True, timeout=300)
    if result.returncode:
        raise RuntimeError('Device operation failed; output withheld to protect credentials')
    return result.stdout

def key(path):
    match = re.search(r'\| API Key \|[^\n]*?`([^`]+)`', path.read_text(encoding='utf-8-sig'))
    if not match:
        raise RuntimeError('API key not found in supplied document')
    return match.group(1)

private = {'ocrUrl': args.ocr_url, 'translationUrl': args.translation_url, 'ocr': key(args.ocr_doc), 'translation': key(args.translation_doc)}
call('install', '-r', str(root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
try:
    call('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/translation-setup-private.json'", data=json.dumps(private).encode())
    result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'translationSetup', 'true', '-e', 'class',
                  'com.pocketbotwin.app.TranslationDeviceTest#configure',
                  package + '.test/androidx.test.runner.AndroidJUnitRunner')
    if b'OK (1 test)' not in result:
        raise RuntimeError('Translation setup failed; output withheld to protect credentials')
finally:
    call('shell', 'run-as', package, 'rm', '-f', 'files/translation-setup-private.json')
    call('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity', '--ez', 'open_health', 'true')
print('Both model keys configured securely; private fixture removed; Health reopened.')

"""Provision an explicitly selected development device from a private handoff.

Build :app:assembleDebugAndroidTest first. No credentials in argv, logs or APKs.
Uses production Keystore configuration; does not create remote records.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--credentials', type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--tts-only', action='store_true')
    mode.add_argument('--contacts-only', action='store_true')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    adb = 'adb'
    package = 'com.pocketbotwin.app.debug'

    def call(*command, data=None):
        result = subprocess.run([str(adb), '-s', args.serial, *command], input=data, capture_output=True, timeout=180)
        if result.returncode:
            raise RuntimeError('Device operation failed; output withheld to protect credentials')
        return result.stdout

    config = json.loads(args.credentials.read_text(encoding='utf-8-sig'))
    private = {'v2': {k: config['v2'][k] for k in ('baseUrl', 'readBearer')},
               'companion': {k: config['companion'][k] for k in ('baseUrl', 'appBearer')}}
    if args.tts_only:
        private = {'kokoro': {k: config['kokoro'][k] for k in ('baseUrl', 'apiKey', 'header')}}
    call('shell', 'pm', 'path', package)
    call('install', '-r', str(root / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
    call('shell', 'am', 'force-stop', package)
    try:
        call('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/device-setup-private.json'", data=json.dumps(private).encode())
        result = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'deviceSetup', 'true', '-e', 'class',
                      'com.pocketbotwin.app.DeviceConnectionSetupTest#' + ('configureKokoro' if args.tts_only else 'configureContacts' if args.contacts_only else 'configureProvidedConnections'),
                      package + '.test/androidx.test.runner.AndroidJUnitRunner').decode(errors='replace')
        if 'OK (1 test)' not in result:
            for section in private.values():
                for value in section.values():
                    result = result.replace(value, '[REDACTED]')
            (root / 'artifacts').mkdir(exist_ok=True)
            (root / 'artifacts/device-setup-result.log').write_text(result, encoding='utf-8')
            raise RuntimeError('Connection setup did not pass; device output withheld to protect credentials')
    finally:
        call('shell', 'run-as', package, 'rm', '-f', 'files/device-setup-private.json')
    call('shell', 'am', 'force-stop', package)
    call('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity')
    print(('Kokoro configured' if args.tts_only else 'Shared Contacts configured' if args.contacts_only else 'Companion, Calendar/To-do and Notes configured') + '; private fixture removed; app reopened.')


if __name__ == '__main__':
    main()

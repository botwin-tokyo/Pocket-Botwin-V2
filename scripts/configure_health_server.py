"""Privately provision the health endpoint on an explicitly selected development phone."""
import argparse
import json
import re
import subprocess
from pathlib import Path

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--private-config', type=Path, required=True)
    args = parser.parse_args()
    package = 'com.pocketbotwin.app.debug'
    text = args.private_config.read_text(encoding='utf-8-sig')
    block = re.search(r'```json\s*(.*?)```', text, re.S)
    config = json.loads(block.group(1) if block else text)
    assert config['api_key_header'] == 'X-API-Key'
    assert config['schema_version'] == 'pb-health-export-1'

    def adb(*command, data=None):
        result = subprocess.run(['adb', '-s', args.serial, *command], input=data,
                                capture_output=True, timeout=180)
        if result.returncode:
            raise RuntimeError('Device command failed; private output withheld')
        return result.stdout

    try:
        adb('shell', f"run-as {package} sh -c 'mkdir -p files; cat > files/health-server-setup-private.json'",
            data=json.dumps(config).encode())
        result = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'healthSetup', 'true', '-e', 'class',
                     'com.pocketbotwin.app.HealthServerDeviceTest#configurePrivateConnection',
                     package + '.test/androidx.test.runner.AndroidJUnitRunner')
        if b'OK (1 test)' not in result:
            raise RuntimeError('Health configuration verification failed; private output withheld')
    finally:
        adb('shell', 'run-as', package, 'rm', '-f', 'files/health-server-setup-private.json')
    result = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'healthVerify', 'true', '-e', 'class',
                 'com.pocketbotwin.app.HealthServerDeviceTest#savedConnectionSurvivesRestart',
                 package + '.test/androidx.test.runner.AndroidJUnitRunner')
    if b'OK (1 test)' not in result:
        raise RuntimeError('Saved connection verification failed; private output withheld')
    adb('shell', 'am', 'start', '-n', package + '/com.pocketbotwin.app.MainActivity', '--ez', 'open_health', 'true')
    print('Health endpoint verified from phone; credential stored in Keystore; temporary private fixture removed.')

if __name__ == '__main__':
    main()

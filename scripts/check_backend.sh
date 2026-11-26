#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 scripts/check_boundaries.py
python3 scripts/check_security.py
python3 scripts/check_contrast.py
python3 -m unittest discover -s scripts/tests -v
python3 -m unittest discover -s feature/notes/src/test/python -v
PYTHONPATH=companion python3 -m unittest discover -s companion/tests -v
./gradlew --dependency-verification strict \
 :core:model:test :core:contracts:test :core:testing:test :core:network:test :core:diagnostics:test \
 :runtime:chat:test :runtime:phonebroker:test :runtime:sync:test \
 :adapter:hermes:test :adapter:companion:test :adapter:v2:test :adapter:directllm:test :adapter:harness:test \
 :adapter:stt:whisper:test :adapter:tts:elevenlabs:test :adapter:tts:remote:test \
 testDebugUnitTest compileDebugAndroidTestKotlin lintDebug :app:assembleDebug :app:assembleRelease "$@"

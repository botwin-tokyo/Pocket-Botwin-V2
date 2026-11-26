"""Explicit native acceptance on the dedicated QA emulator; no credential in argv or APK.

Build :app:assembleDebug and :app:assembleDebugAndroidTest first. This creates one
synthetic companion conversation/task, persists its IDs on the device, and leaves
the connection in Android Keystore for manual QA. Never clear app data to retry an
uncertain task. Existing remote transcripts are never modified.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--handoff", required=True, type=Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True, help="Name of the dedicated test emulator")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    adb = ["adb", "-s", args.serial]
    package = "com.pocketbotwin.app.debug"

    def call(*command, data=None, timeout=180):
        result = subprocess.run(adb + list(command), input=data, capture_output=True, timeout=timeout)
        if result.returncode:
            raise RuntimeError("ADB operation failed (output withheld)")
        return result.stdout

    avd = call("emu", "avd", "name").decode().splitlines()[0].strip()
    if avd != args.avd:
        raise RuntimeError("Live acceptance is restricted to the dedicated QA emulator")
    document = args.handoff.read_text(encoding="utf-8")
    block = re.search(r"```json\s*(\{.*?\})\s*```", document, re.S)
    if not block:
        raise RuntimeError("Private handoff configuration is missing")
    config = json.loads(block.group(1))
    private = json.dumps({"origin": config["COMPANION_ORIGIN"], "key": config["Agent_APP_API_KEY"]}).encode()
    call("install", "-r", str(root / "app/build/outputs/apk/debug/app-debug.apk"))
    call("install", "-r", str(root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
    call("shell", "am", "force-stop", package)
    call("shell", f"run-as {package} sh -c 'mkdir -p files; cat > files/companion-acceptance-private.json'", data=private)
    try:
        output = call("shell", "am", "instrument", "-w", "-r", "-e", "companionLive", "true", "-e", "class",
                      "com.pocketbotwin.app.CompanionLiveAcceptanceTest#nativeKeystoreSharedHistoryAndSyntheticRun",
                      package + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=210).decode(errors="replace")
        safe_output = output.replace(config["Agent_APP_API_KEY"], "[REDACTED]")
        artifacts = root / "artifacts"
        artifacts.mkdir(exist_ok=True)
        (artifacts / "phase4-live-instrumentation.log").write_text(safe_output, encoding="utf-8")
        if "OK (1 test)" not in output:
            raise RuntimeError("Native live acceptance failed; review the sanitized instrumentation log. Do not clear app data or resend blindly.")
        call("shell", "am", "force-stop", package)
        restored = call("shell", "am", "instrument", "-w", "-r", "-e", "companionRestore", "true", "-e", "class",
                        "com.pocketbotwin.app.CompanionLiveAcceptanceTest#restoreConfiguredConnectionAndCachedThread",
                        package + ".test/androidx.test.runner.AndroidJUnitRunner").decode(errors="replace")
        (artifacts / "phase4-live-restart.log").write_text(restored.replace(config["Agent_APP_API_KEY"], "[REDACTED]"), encoding="utf-8")
        if "OK (1 test)" not in restored:
            raise RuntimeError("Native restart acceptance failed; review the sanitized restart log")
        result = json.loads(call("exec-out", "run-as", package, "cat", "files/companion-acceptance-result.json"))
        (artifacts / "phase4-live-result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(json.dumps(result))
    finally:
        call("shell", "run-as", package, "rm", "-f", "files/companion-acceptance-private.json")
    call("shell", "am", "start", "-n", package + "/com.pocketbotwin.app.MainActivity")


if __name__ == "__main__":
    main()

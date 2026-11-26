"""Opt-in QA-emulator acceptance: one shared V2 key, synthetic CRUD, restart.

Build both debug APKs first. No keys in argv, logs, or APKs. Existing personal
records are read but never edited. Do not clear app data to recover a failed run.
"""
import argparse
import json
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--credentials", required=True, type=Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True, help="Name of the dedicated test emulator")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--reminders", action="store_true", help="Run disabled future event-reminder acceptance instead")
    mode.add_argument("--notes", action="store_true", help="Run synthetic shared Notes acceptance instead")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    package = "com.pocketbotwin.app.debug"
    adb = ["adb", "-s", args.serial]

    def call(*command, data=None, timeout=240):
        result = subprocess.run(adb + list(command), input=data, capture_output=True, timeout=timeout)
        if result.returncode:
            raise RuntimeError("ADB operation failed (output withheld)")
        return result.stdout

    if call("emu", "avd", "name").decode().splitlines()[0].strip() != args.avd:
        raise RuntimeError("Only the dedicated QA emulator is authorized by this runner")
    config = json.loads(args.credentials.read_text(encoding="utf-8-sig"))
    private = {"origin": config["v2"]["baseUrl"], "key": config["v2"]["readBearer"],
               "companionOrigin": config["companion"]["baseUrl"], "companionKey": config["companion"]["appBearer"]}
    call("install", "-r", str(root / "app/build/outputs/apk/debug/app-debug.apk"))
    call("install", "-r", str(root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
    call("shell", "am", "force-stop", package)
    call("shell", f"run-as {package} sh -c 'mkdir -p files; cat > files/schedule-private.json'", data=json.dumps(private).encode())
    artifacts = root / "artifacts"
    artifacts.mkdir(exist_ok=True)
    try:
        cases = [
            ("scheduleLive", "syntheticCalendarAndTodoLifecycle", "phase5-live.log"),
            ("scheduleRestore", "restartUsesKeystoreAndRetainedCache", "phase5-live-restart.log"),
        ]
        test_class = "ScheduleLiveAcceptanceTest"
        result_name = "schedule-acceptance-result.json"
        artifact_name = "phase5-live-result.json"
        if args.reminders:
            cases = [
                ("reminderLive", "syntheticReminderCreateAndEdit", "phase6-live.log"),
                ("reminderRestore", "restartRetainsReminderAndCleansUp", "phase6-live-restart.log"),
            ]
            test_class = "ScheduleReminderLiveAcceptanceTest"
            result_name = "reminder-acceptance-result.json"
            artifact_name = "phase6-live-result.json"
        if args.notes:
            cases = [
                ("notesLive", "syntheticNotesLifecycleAndConflict", "phase7-live.log"),
                ("notesRestore", "restartDraftAndTrashCleanup", "phase7-live-restart.log"),
            ]
            test_class = "SharedNotesLiveAcceptanceTest"
            result_name = "notes-acceptance-result.json"
            artifact_name = "phase7-live-result.json"
        for argument, method, log in cases:
            call("shell", "am", "force-stop", package)
            output = call("shell", "am", "instrument", "-w", "-r", "-e", argument, "true", "-e", "class",
                          "com.pocketbotwin.app." + test_class + "#" + method,
                          package + ".test/androidx.test.runner.AndroidJUnitRunner").decode(errors="replace")
            safe = output.replace(private["key"], "[REDACTED]").replace(private["companionKey"], "[REDACTED]")
            (artifacts / log).write_text(safe, encoding="utf-8")
            if "OK (1 test)" not in output:
                raise RuntimeError("Live acceptance failed; inspect sanitized artifacts. Do not clear data or resend blindly.")
        result = json.loads(call("exec-out", "run-as", package, "cat", "files/" + result_name))
        (artifacts / artifact_name).write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(json.dumps(result))
    finally:
        call("shell", "run-as", package, "rm", "-f", "files/schedule-private.json")
    call("shell", "am", "start", "-n", package + "/com.pocketbotwin.app.MainActivity")


if __name__ == "__main__":
    main()

"""Destructive only to this app on a dedicated test emulator.

Install the debug APK first. Run: python scripts/emulator_local_smoke.py
Checks real onboarding and acknowledged Home/Note persistence across force-stop.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

SERIAL = ""
PACKAGE = "com.pocketbotwin.app.debug"
ARTIFACTS = Path(__file__).resolve().parents[1] / "artifacts"


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], text=True, encoding="utf-8", timeout=30)


def tree():
    for attempt in range(3):
        try:
            adb("shell", "uiautomator", "dump", "/sdcard/pocket-smoke.xml")
            return ET.fromstring(adb("shell", "cat", "/sdcard/pocket-smoke.xml"))
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == 2:
                raise
            time.sleep(1)


def find(predicate, timeout=30):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = tree()
        match = next((n for n in root.iter("node") if predicate(n.attrib)), None)
        if match is not None:
            return match
        time.sleep(0.5)
    ARTIFACTS.mkdir(exist_ok=True)
    ET.ElementTree(root).write(ARTIFACTS / "smoke-failure.xml", encoding="utf-8")
    raise AssertionError("Expected UI node not found; see artifacts/smoke-failure.xml")


def click(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def text(value):
    return find(lambda a: a.get("text") == value)


def nav(value):
    click(find(lambda a: a.get("content-desc") == value))


def type_text(value):
    adb("shell", "input", "text", value.replace(" ", "%s"))


def launch():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/com.pocketbotwin.app.MainActivity")


def main():
    global SERIAL
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    args = parser.parse_args()
    SERIAL = args.serial
    if adb("emu", "avd", "name").splitlines()[0] != args.avd:
        raise RuntimeError("Use the dedicated QA AVD only")
    if "Success" not in adb("shell", "pm", "clear", PACKAGE):
        raise RuntimeError("Could not reset the dedicated QA app")
    launch()
    click(text("Start locally"))
    print("Onboarding submitted", flush=True)
    composer = find(lambda a: a.get("class") == "android.widget.EditText" and a.get("text") != "Agent")
    click(composer)
    type_text("Restart smoke draft")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    text("Draft saved on this device")
    nav("Notes")
    click(text("New note"))
    title = find(lambda a: a.get("class") == "android.widget.EditText" and a.get("text") == "Untitled note")
    click(title)
    type_text(" restart smoke")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    body = find(lambda a: a.get("class") == "android.widget.EditText" and a.get("text") == "")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", body.attrib["bounds"]))
    adb("shell", "input", "tap", str((x1+x2)//2), str(min(y1+50, (y1+y2)//2)))
    find(lambda a: a.get("class") == "android.widget.EditText" and
         a.get("focused") == "true" and a.get("text") == "")
    type_text("Offline note survives process restart")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    find(lambda a: a.get("text", "").startswith("Saved locally"))
    title_text = find(lambda a: a.get("class") == "android.widget.EditText" and "restart smoke" in a.get("text", "")).attrib["text"]
    nav("Home")
    print("Acknowledged draft and note; restarting process", flush=True)
    adb("shell", "am", "force-stop", PACKAGE)
    launch()
    text("Restart smoke draft")
    assert not any(n.attrib.get("text") == "Name your assistant" for n in tree().iter("node"))
    nav("Notes")
    click(text(title_text))
    text("Offline note survives process restart")
    ARTIFACTS.mkdir(exist_ok=True)
    (ARTIFACTS / "phase2-restart-smoke.json").write_text(json.dumps({
        "device": SERIAL, "api": adb("shell", "getprop", "ro.build.version.sdk").strip(),
        "passed": ["fresh onboarding", "Home acknowledged draft after force-stop", "Note acknowledged content after force-stop"],
    }, indent=2), encoding="utf-8")
    print("PASS: onboarding and Home/Note persistence across process restart")


if __name__ == "__main__":
    main()

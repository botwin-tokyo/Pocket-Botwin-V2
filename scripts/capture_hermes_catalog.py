#!/usr/bin/env python3
"""Export installed registry metadata for an opt-in decoder check, not HTTP acceptance.

Run with the installed Hermes environment's Python. Use an ignored output path.
Does not start an agent, run a skill, change configuration or expose a listener.
"""
import argparse
import contextlib
import inspect
import io
import json
import os
from pathlib import Path
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Installed Hermes Python workspace")
    parser.add_argument("--home", type=Path, required=True, help="Exact target Hermes profile home")
    parser.add_argument("--output", type=Path, required=True, help="Private ignored JSON capture")
    args = parser.parse_args()
    os.environ["HERMES_HOME"] = str(args.home.resolve())
    sys.path.insert(0, str(args.source.resolve()))
    # Third-party import/registry output may contain private paths; never print it.
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        from tools.skills_tool import find_all_skills, sort_skills
        editorial = "include_editorial" in inspect.signature(find_all_skills).parameters
        kwargs = {"skip_disabled": False}
        if editorial:
            kwargs["include_editorial"] = True
        entries = sort_skills(find_all_skills(**kwargs))
    payload = json.dumps({"object": "list", "data": entries}, ensure_ascii=False).encode("utf-8")
    if len(payload) > 4 * 1024 * 1024:
        raise ValueError("Catalog exceeds decoder input limit")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(payload)
    print(json.dumps({"evidence": "installed_registry_not_http", "entries": len(entries),
                      "bytes": len(payload), "registry_supports_editorial_argument": editorial}))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(json.dumps({"failed": type(error).__name__}), file=sys.stderr)
        sys.exit(1)

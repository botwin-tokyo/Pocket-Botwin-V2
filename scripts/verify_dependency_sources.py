"""Audit published sources for already pinned project components; never disable verification.

Downloads exact versions from Google Maven/Maven Central, compares any cached copy,
and writes an evidence report. --update adds only independently verified source pins.
No Gradle metadata generation or repository-wide trust exceptions are used.
"""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

NS = {"v": "https://schema.gradle.org/dependency-verification"}
REPOSITORIES = ("https://repo.maven.apache.org/maven2/", "https://dl.google.com/dl/android/maven2/")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--update", action="store_true")
    parser.add_argument("--cached-only", action="store_true", help="Audit only unpinned IDE archives already requested locally")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    metadata = root / "gradle/verification-metadata.xml"
    original = metadata.read_text(encoding="utf-8")
    components = ET.fromstring(original).findall(".//v:component", NS)
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
    candidates = []
    for component in components:
        group, name, version = (component.get(k) for k in ("group", "name", "version"))
        artifacts = {a.get("name") for a in component.findall("v:artifact", NS)}
        if group == "gradle":
            continue
        filenames = {f"{name}-{version}-{kind}.jar" for kind in ("sources", "javadoc")}
        # IDEs also request sources for classified binaries (e.g. gradle96).
        filenames.update(a[:-4] + f"-{kind}.jar" for kind in ("sources", "javadoc") for a in artifacts
                         if a.endswith(".jar") and not a.endswith(("-sources.jar", "-javadoc.jar")))
        cached = {p.name for kind in ("sources", "javadoc") for p in (cache / group / name / version).glob(f"*/*-{kind}.jar")}
        if not args.cached_only:
            # AndroidX sample filenames can differ from their module's name.
            # Discover them from module metadata whose bytes match an existing pin.
            for module_path in (cache / group / name / version).glob('*/*.module'):
                data = module_path.read_bytes()
                pins = {s.get('value') for a in component.findall('v:artifact', NS)
                        if a.get('name') == module_path.name for s in a.findall('v:sha256', NS)}
                if hashlib.sha256(data).hexdigest() not in pins:
                    raise RuntimeError(f'Unverified module metadata: {module_path.name}')
                module = json.loads(data)
                filenames.update(f['name'] for v in module.get('variants', []) for f in v.get('files', [])
                                 if f['name'].endswith(('-sources.jar', '-javadoc.jar')))
        filenames = cached if args.cached_only else filenames | cached
        if any(a.endswith((".jar", ".aar", ".module")) for a in artifacts):
            candidates.extend((group, name, version, filename) for filename in sorted(filenames - artifacts))

    def verify(candidate):
        group, name, version, filename = candidate
        relative = f"{group.replace('.', '/')}/{name}/{version}/{filename}"
        repositories = REPOSITORIES[::-1] if group.startswith(("androidx.", "com.android")) else REPOSITORIES
        for repository in repositories:
            url = repository + relative
            if filename.endswith('-sources.jar') and filename != f'{name}-{version}-sources.jar':
                module_url = repository + f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}.module"
                try:
                    with urllib.request.urlopen(module_url, timeout=40) as response:
                        module = json.load(response)
                    matches = {f['url'] for v in module.get('variants', []) for f in v.get('files', []) if f['name'] == filename}
                    if len(matches) == 1:
                        from urllib.parse import urljoin
                        url = urljoin(module_url, matches.pop())
                        if not url.startswith(repository):
                            raise RuntimeError('Artifact URL leaves publisher repository')
                except urllib.error.HTTPError as error:
                    if error.code != 404:
                        raise
            for attempt in range(3):
                try:
                    request = urllib.request.Request(url, headers={"User-Agent": "PocketBotwin-source-audit/1.0"})
                    with urllib.request.urlopen(request, timeout=40) as response:
                        digest = hashlib.sha256()
                        size = 0
                        while chunk := response.read(1024 * 1024):
                            size += len(chunk)
                            if size > 100_000_000:
                                raise RuntimeError(f"Unexpectedly large source artifact: {filename}")
                            digest.update(chunk)
                    checksum = digest.hexdigest()
                    for local in (cache / group / name / version).glob(f"*/{filename}"):
                        if hashlib.sha256(local.read_bytes()).hexdigest() != checksum:
                            raise RuntimeError(f"Publisher/cache mismatch: {group}:{name}:{version}")
                    return dict(group=group, name=name, version=version, artifact=filename, sha256=checksum, url=url)
                except urllib.error.HTTPError as error:
                    if error.code == 404:
                        break
                    if attempt == 2:
                        raise
                    time.sleep(attempt + 1)
                except (urllib.error.URLError, TimeoutError):
                    if attempt == 2:
                        raise
                    time.sleep(attempt + 1)
        return dict(group=group, name=name, version=version, artifact=filename, unavailable=True)

    print(f"Auditing {len(candidates)} unpinned source candidates", flush=True)
    results = []
    failures = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as executor:
        futures = {executor.submit(verify, c): c for c in candidates}
        for future in concurrent.futures.as_completed(futures):
            try:
                results.append(future.result())
            except Exception as error:
                failures.append({"coordinate": futures[future], "error": str(error)})
            if (len(results) + len(failures)) % 50 == 0:
                print(f"Checked {len(results) + len(failures)}/{len(candidates)}", flush=True)
    report = root / "artifacts/studio-full-source-verification.json"
    report.parent.mkdir(exist_ok=True)
    report.write_text(json.dumps({"results": sorted(results, key=lambda r: (r["group"], r["name"], r["version"])), "failures": failures}, indent=2), encoding="utf-8")
    if failures:
        raise RuntimeError(f"{len(failures)} verification failures; metadata unchanged. See {report}")
    verified = [r for r in results if "sha256" in r]
    if args.update:
        text = original
        for item in sorted(verified, key=lambda r: (r["group"], r["name"], r["version"])):
            header = f'<component group="{item["group"]}" name="{item["name"]}" version="{item["version"]}">'
            start = text.index(header)
            end = text.index("      </component>", start)
            artifact = (f'         <artifact name="{item["artifact"]}">\n'
                        f'            <sha256 value="{item["sha256"]}" origin="Verified against publisher repository artifact"/>\n'
                        '         </artifact>\n')
            text = text[:end] + artifact + text[end:]
        if metadata.read_text(encoding="utf-8") != original:
            raise RuntimeError("Metadata changed during audit; refusing to overwrite it")
        metadata.write_text(text, encoding="utf-8")
    print(f"Verified {len(verified)} published source archives; {len(results)-len(verified)} have no standard source artifact in either publisher repository.", flush=True)


if __name__ == "__main__":
    main()

import glob
import json
import re
import sys
import urllib.request

PIN = re.compile(r"^([A-Za-z0-9_.-]+)==([^\s;#]+)")


def pins(paths):
    found = set()
    for path in paths:
        with open(path) as f:
            for line in f:
                match = PIN.match(line.strip())
                if match:
                    found.add((match.group(1), match.group(2)))
    return sorted(found)


def post(url, body):
    request = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def fixed_versions(vuln, name):
    versions = set()
    for affected in vuln.get("affected", []):
        if affected.get("package", {}).get("name", "").lower() != name.lower():
            continue
        for r in affected.get("ranges", []):
            versions.update(e["fixed"] for e in r.get("events", []) if "fixed" in e)
    return sorted(versions)


def main():
    packages = pins(["requirements.txt", *sorted(glob.glob("python-core/extras/*.txt"))])
    batch = post("https://api.osv.dev/v1/querybatch",
                 {"queries": [{"package": {"name": n, "ecosystem": "PyPI"}, "version": v} for n, v in packages]})
    fixable = 0
    for (name, version), result in zip(packages, batch["results"]):
        for ref in result.get("vulns", []):
            with urllib.request.urlopen("https://api.osv.dev/v1/vulns/" + ref["id"], timeout=60) as response:
                vuln = json.load(response)
            fixes = fixed_versions(vuln, name)
            summary = (vuln.get("summary") or "").strip()
            if fixes:
                fixable += 1
                print(f"::error::{name}=={version}: {ref['id']} fixed in {', '.join(fixes)} {summary}")
            else:
                print(f"::warning::{name}=={version}: {ref['id']} has no fixed release yet {summary}")
    print(f"{len(packages)} pinned packages checked, {fixable} vulnerabilities with a fix available")
    return 1 if fixable else 0


if __name__ == "__main__":
    sys.exit(main())

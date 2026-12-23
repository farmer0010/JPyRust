import glob
import re
import sys
import urllib.request

INDEX = "https://download.pytorch.org/whl/"
BUILDS = ["cpu", "cu132", "cu130", "cu129", "cu128", "cu126", "cu124", "cu121", "cu118"]
PIN = re.compile(r"^(torch|torchvision|torchaudio)==([^\s;#]+)")


def pins():
    found = {}
    for path in sorted(glob.glob("python-core/extras/*.txt")):
        with open(path) as f:
            for line in f:
                match = PIN.match(line.strip())
                if match:
                    found[match.group(1)] = match.group(2)
    return found


def listing(build, package):
    try:
        with urllib.request.urlopen(f"{INDEX}{build}/{package}/", timeout=60) as response:
            return response.read().decode()
    except Exception:
        return ""


def published(page, package, version, build):
    return f"{package}-{version}+{build}-" in page or f"{package}-{version}%2B{build}-" in page


def main():
    found = pins()
    builds = [b for b in BUILDS if published(listing(b, "torch"), "torch", found["torch"], b)]
    missing = 0
    for build in builds:
        for package, version in found.items():
            if package != "torch" and not published(listing(build, package), package, version, build):
                missing += 1
                print(f"::error::{package}=={version} is not on {INDEX}{build}, where torch=={found['torch']} is")
    print(f"torch=={found['torch']} is on {', '.join(builds)}; {missing} companion pins missing there")
    return 1 if missing or not builds else 0


if __name__ == "__main__":
    sys.exit(main())

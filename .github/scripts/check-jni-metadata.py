import json
import sys

EXCLUDED_PREFIXES = ("sun.", "com.sun.", "jdk.", "java.security.", "javax.crypto.", "javax.security.")


def jni_entries(path):
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    entries = {}
    candidates = [e for e in data.get("reflection", []) if e.get("jniAccessible")] + data.get("jni", [])
    for entry in candidates:
        name = entry.get("type", entry.get("name"))
        if not isinstance(name, str):
            continue
        merged = entries.setdefault(name, {"methods": set(), "fields": set()})
        for method in entry.get("methods", []):
            merged["methods"].add((method["name"], tuple(method.get("parameterTypes", []))))
        for field in entry.get("fields", []):
            merged["fields"].add(field["name"])
    return entries


def main(recorded_path, committed_path):
    recorded = {n: e for n, e in jni_entries(recorded_path).items() if not n.startswith(EXCLUDED_PREFIXES)}
    committed = jni_entries(committed_path)
    missing = []
    for name, wanted in sorted(recorded.items()):
        have = committed.get(name)
        if have is None:
            missing.append(f"{name} (type)")
            continue
        for method, params in sorted(wanted["methods"] - have["methods"]):
            missing.append(f"{name}.{method}({', '.join(params)})")
        for field in sorted(wanted["fields"] - have["fields"]):
            missing.append(f"{name}.{field} (field)")
    if missing:
        print(f"{committed_path} lacks JNI entries the agent recorded:")
        for item in missing:
            print(f"  {item}")
        return 1
    print(f"All {len(recorded)} JNI types the agent recorded are registered in {committed_path}")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: check-jni-metadata.py <agent reachability-metadata.json> <registered reachability-metadata.json>")
    sys.exit(main(sys.argv[1], sys.argv[2]))

"""Compare JMH JSON results of a base and a head build run on the same machine.

    python benchmarks/compare.py BASE_DIR HEAD_DIR [--threshold 0.30]

Each directory holds one or more JMH result files (runs of the same benchmarks); each side keeps its best run per
benchmark. Latency (sample mode) is compared by p50, throughput by its score. Prints a Markdown table and exits 1
when any benchmark got worse by more than the threshold: latency up, or throughput down, by that fraction.
"""
import glob
import json
import os
import sys


def load(directory):
    best = {}
    for path in sorted(glob.glob(os.path.join(directory, "*.json"))):
        with open(path, encoding="utf-8") as f:
            for result in json.load(f):
                metric = result["primaryMetric"]
                higher_is_better = result["mode"] == "thrpt"
                value = metric["score"] if higher_is_better else metric["scorePercentiles"]["50.0"]
                params = tuple(sorted(result.get("params", {}).items()))
                key = (".".join(result["benchmark"].split(".")[-2:]), params)
                if key not in best or (value > best[key][0]) == higher_is_better:
                    best[key] = (value, higher_is_better, metric["scoreUnit"])
    return best


def sort_key(key):
    name, params = key
    return name, tuple((k, int(v)) if v.isdigit() else (k, 0, v) for k, v in params)


def main(argv):
    threshold = 0.30
    if "--threshold" in argv:
        i = argv.index("--threshold")
        threshold = float(argv[i + 1])
        argv = argv[:i] + argv[i + 2:]
    base, head = load(argv[0]), load(argv[1])
    if not base or not head:
        print(f"No JMH results found (base: {len(base)}, head: {len(head)})")
        return 1

    regressions = []
    lines = [
        f"### Benchmarks: head vs base (fails when worse by more than {threshold:.0%})",
        "",
        "| Benchmark | Params | Metric | Base | Head | Change |",
        "| --- | --- | --- | ---: | ---: | --- |",
    ]
    for key in sorted(base.keys() | head.keys(), key=sort_key):
        name = key[0]
        params = ", ".join(f"{k}={v}" for k, v in key[1])
        if key not in base or key not in head:
            side = head if key in head else base
            unit = side[key][2]
            shown = f"{side[key][0]:.2f}"
            lines.append(f"| {name} | {params} | {unit} | {'—' if key not in base else shown} "
                         f"| {'—' if key not in head else shown} | {'new' if key not in base else 'removed'} |")
            continue
        base_value, higher_is_better, unit = base[key]
        head_value = head[key][0]
        change = head_value / base_value - 1
        worse = -change if higher_is_better else change
        verdict = " worse" if worse > 0 else " better" if worse < 0 else ""
        mark = ""
        if worse > threshold:
            regressions.append(key)
            mark = " ❌"
        metric = unit if higher_is_better else f"p50 {unit}"
        lines.append(f"| {name} | {params} | {metric} | {base_value:.2f} | {head_value:.2f} "
                     f"| {change:+.1%}{verdict}{mark} |")

    lines.append("")
    lines.append(f"{len(regressions)} regression(s)." if regressions else "No regressions.")
    print("\n".join(lines))
    return 1 if regressions else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

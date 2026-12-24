"""Compares two folders of saved runs row by row. Only the measured times may differ.

Usage (from the repository root): python simulator/compare_runs.py <saved folder> <new folder>
Exit code 0 only if both folders hold the same runs, with the same rows in the same order.
"""
import collections
import json
import os
import re
import sys

TIME = re.compile(r"Nanos|P50|P95|P99")


def rows(folder, run):
    with open(os.path.join(folder, run, "results.jsonl"), encoding="utf-8") as f:
        # Pairs, not a dict: a repeated or reordered field would be a difference too. Numbers stay text ("0.10" is not "0.1").
        return [json.loads(line, object_pairs_hook=list, parse_float=str, parse_int=str) for line in f if line.strip()]


def main():
    saved, new = sys.argv[1], sys.argv[2]
    runs = sorted(os.listdir(saved))
    if runs != sorted(os.listdir(new)):
        sys.exit(f"DIFFERENT RUNS: only in one folder: {sorted(set(runs) ^ set(os.listdir(new)))}")
    per_strategy = collections.defaultdict(lambda: [0, 0])
    fields, times = set(), set()
    for run in runs:
        a, b = rows(saved, run), rows(new, run)
        if len(a) != len(b):
            sys.exit(f"DIFFERENT: {run} has {len(a)} and {len(b)} rows")
        for i, (x, y) in enumerate(zip(a, b)):
            fields |= {k for k, _ in x if not TIME.search(k)}
            times |= {k for k, _ in x if TIME.search(k)}
            kept_x, kept_y = ([(k, v) for k, v in r if not TIME.search(k)] for r in (x, y))
            name = dict(x)["strategy"]
            per_strategy[re.sub(r"-?\d.*", "", name)][0] += 1
            if kept_x == kept_y:
                per_strategy[re.sub(r"-?\d.*", "", name)][1] += 1
            else:
                differing = [(k, v, w) for (k, v), (_, w) in zip(kept_x, kept_y) if v != w]
                print(f"DIFFERENT {run} row {i + 1} {name}: {differing[:4]}")
    print(f"{len(runs)} runs, {len(fields)} fields compared in each row")
    print("not compared (measured times): " + ", ".join(sorted(times)))
    for name, (total, same) in sorted(per_strategy.items()):
        print(f"  {name:<18} {same:>4} of {total:>4} rows are the same")
    total, same = (sum(v[i] for v in per_strategy.values()) for i in (0, 1))
    print(f"  {'all':<18} {same:>4} of {total:>4} rows are the same")
    sys.exit(0 if same == total > 0 else 1)


if __name__ == "__main__":
    main()

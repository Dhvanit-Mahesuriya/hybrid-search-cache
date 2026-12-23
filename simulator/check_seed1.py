"""Checks of the D14 approval, point 9, on saved runs with seed 1. Simulated data.

Usage (from the repository root): python simulator/check_seed1.py
  1. The D9 strategies, run again with the new code, give the same counts as the saved D9 runs.
  2. Small entries only at 64 dimensions: list-searches = 2 x (reads - hits) of the saved delete-affected row with
     5,000 entries, which never evicts. The rows that D9 and D14 share are the same.
  3. No exact strategy returns a stale result, also with CHURN at rate 100.
  4. For information: the counts that an outside reviewer's prototype gave for seed 1 (D14, "Known before the test").
"""
import json
import os
import re
import sys

ROOT = "runs/m2/"
SAVED_D9 = ROOT + "decision"
AGAIN_D9 = ROOT + "d9-seed1-again"
D14 = ROOT + "d14-seed1"
CHURN = ROOT + "churn-rate100-seed1"
TIMING_FIELD = re.compile(r"Nanos|P50|P95|P99")
CELLS = [f"n{n}-a{a}-r{r}-{m}-s1" for n in (10000, 100000) for a in ("0.9", "1.2") for r in (1, 10)
         for m in ("BALANCED", "PRICE_HEAVY")]
# D9: no cache, 16 TTL values, clear-all, and delete-affected and repair with 1,500, 500 and 5,000 entries.
D9_ROWS = 1 + 16 + 1 + 2 * 3
failures = 0


def rows(folder, cell):
    path = os.path.join(folder, cell, "results.jsonl")
    if not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def check(ok, text):
    global failures
    failures += not ok
    print(("ok      " if ok else "FAILED  ") + text)


def counts(row):
    return {k: v for k, v in row.items() if not TIMING_FIELD.search(k)}


print("1. D9 strategies: new code against the saved D9 runs (every field except the measured times)")
same = compared = 0
for cell in CELLS:
    old, new = rows(SAVED_D9, cell), rows(AGAIN_D9, cell)
    if old is None or new is None:
        check(False, f"{cell}: run missing")
        continue
    different = [o["strategy"] for o, n in zip(old, new) if counts(o) != counts(n)]
    compared += len(old)
    same += len(old) - len(different)
    if different or len(old) != len(new):
        check(False, f"{cell}: {len(old)} and {len(new)} rows, different: {different}")
check(same == compared == 16 * D9_ROWS, f"{same} of {16 * D9_ROWS} rows are identical in {len(counts(rows(SAVED_D9, CELLS[0])[0]))} fields")

print("\n2. Small entries only at 64 dimensions against the formula")
matches = 0
for cell in CELLS:
    d14, d9 = rows(D14, cell), rows(SAVED_D9, cell)
    if d14 is None:
        check(False, f"{cell}: run missing")
        continue
    small = [r for r in d14 if r["strategy"] == "small-only" and r["vectorDims"] == 64]
    unlimited = [r for r in d9 if r["strategy"] == "delete-affected" and r["budgetEntries"] == 5000]
    assert len(small) == len(unlimited) == 1 and unlimited[0]["searches_evicted"] == 0
    expected = 2 * (unlimited[0]["reads"] - unlimited[0]["hits"])
    matches += small[0]["listSearches"] == expected
    if small[0]["listSearches"] != expected:
        check(False, f"{cell}: {small[0]['listSearches']}, formula {expected}")
check(matches == 16, f"{matches} of 16 cells match exactly")

print("\n   Rows that must be the same in the D14 and the D9 runs")
FIELDS = ("reads", "staleReads", "hits", "listSearches", "changes", "endEntries", "endBytes")
free = deleted = 0
for cell in CELLS:
    d14, d9 = rows(D14, cell), rows(SAVED_D9, cell)
    if d14 is None:
        continue
    for r in d14:
        if r["vectorDims"] == 0:  # no cache, 16 TTL values, clear-all: no budget and no vector
            other = next(o for o in d9 if o["strategy"] == r["strategy"])
            free += all(r[f] == other[f] for f in FIELDS)
        elif r["strategy"] == "delete-affected" and r["vectorDims"] == 64:  # the sizes and the budget of D9
            other = next(o for o in d9 if o["strategy"] == r["strategy"] and o["budgetEntries"] == 1500)
            deleted += all(r[f] == other[f] for f in FIELDS)
check(free == 16 * 18, f"{free} of {16 * 18} rows of no cache, TTL and clear-all")
check(deleted == 16, f"{deleted} of 16 rows of delete-affected at 64 dimensions and the main budget")

print("\n3. Stale results of the exact strategies (all strategies except TTL)")
for name, folder, cells in (("D14 runs", D14, CELLS), ("D9 runs again", AGAIN_D9, CELLS),
                            ("CHURN, rate 100, D14 strategies", CHURN, None),
                            ("CHURN, rate 100, D9 strategies", CHURN + "-d9", None)):
    found = [rows(folder, c) for c in cells] if cells else [rows(folder, c) for c in sorted(os.listdir(folder))] \
        if os.path.isdir(folder) else []
    found = [f for f in found if f]
    exact = [r for f in found for r in f if not r["strategy"].startswith("ttl")]
    ttl = [r for f in found for r in f if r["strategy"].startswith("ttl")]
    check(bool(exact) and all(r["staleReads"] == 0 for r in exact),
          f"{name}: {sum(r['staleReads'] for r in exact)} stale of {sum(r['reads'] for r in exact):,} reads in "
          f"{len(exact)} rows of {len(found)} runs, {exact[0]['changes'] if exact else 0:,} or more changes each "
          f"(TTL rows, for comparison: {sum(r['staleReads'] for r in ttl):,} stale)")

print("\n4. For information: seed 1 against the reviewer's prototype (counts of 8 cells; 10,000 and 100,000 products)")


def one(found, strategy, dims, budget=1500, entry_bytes=16):
    match = [r for r in found if r["strategy"] == strategy and r["vectorDims"] == dims
             and r["budgetEntries"] == budget and r["listEntryBytes"] == entry_bytes]
    assert len(match) == 1, (strategy, dims, len(match))
    return match[0]["listSearches"]


def baseline(found):
    fresh = [r["listSearches"] for r in found if r["strategy"].startswith("ttl") and r["staleReads"] * 100 <= r["reads"]]
    return min(fresh) if fresh else next(r["listSearches"] for r in found if r["strategy"] == "no-cache")


# The reviewer first gave 7 instead of 8 for small entries only at 384 dimensions, and corrected it (see D14).
REVIEWER = {384: [(8, 8), (5, 8), (2, 0)], 64: [(8, 8), (3, 7), (7, 4)]}
if all(rows(D14, c) for c in CELLS):
    for dims, expected in REVIEWER.items():
        got = [[0, 0], [0, 0], [0, 0]]
        for cell in CELLS:
            found = rows(D14, cell)
            size = 0 if cell.startswith("n10000-") else 1
            limit, da = baseline(found), one(found, "delete-affected", dims)
            shrink, small = one(found, "shrink", dims), one(found, "small-only", dims)
            for i, s in enumerate((shrink, small)):
                got[i][size] += 10 * s <= 7 * limit and 10 * s <= 7 * da
            got[2][size] += 10 * shrink <= 7 * small
        for label, g, e in zip(("shrink wins", "small entries only wins", "shrink 30% below small entries only"), got, expected):
            print(f"   {dims} dimensions, {label}: {g[0]} and {g[1]}; reviewer {e[0]} and {e[1]}"
                  + ("" if tuple(g) == e else "   <-- different"))
else:
    print("   not all 16 runs are there")

print(f"\n{'ALL CHECKS PASSED' if failures == 0 else str(failures) + ' CHECKS FAILED'}")
sys.exit(failures != 0)

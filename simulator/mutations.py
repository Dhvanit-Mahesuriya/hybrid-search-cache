"""Plants one bug at a time in the simulator, runs its tests, and records which tests fail.

Usage (from the repository root): python simulator/mutations.py > runs/m2/mutations.txt
Each source file is restored after its run; the script stops if a restore does not match the original.
"""
import os
import re
import subprocess
import sys

SRC = "simulator/src/main/java/hybridcache/sim/"
GW = "D:/Projects/Project-1/gw.sh"

MUTATIONS = [
    ("delete-affected drops a list after a harmless price change", "DeleteAffectedCache.java",
     [("                if (old.equals(now)) {\n                    yield false;\n                }\n", "")]),
    ("delete-affected: reads do not update LRU order", "DeleteAffectedCache.java",
     [("        } else {\n            lru.touch(query.key());\n        }", "        }")]),
    ("repair: reads do not update LRU order", "RepairStrategy.java",
     [("        lru.touch(query.key());\n", "")]),
    ("repair's lists charged at half size", "MemoryModel.java",
     [("entry.list(ListKind.TEXT).size(), entry.list(ListKind.VECTOR).size());",
       "entry.list(ListKind.TEXT).size() / 2, entry.list(ListKind.VECTOR).size() / 2);")]),
    ("delete-affected's lists not charged", "DeleteAffectedCache.java",
     [("e.lists.get(ListKind.TEXT).entries.size(), e.lists.get(ListKind.VECTOR).entries.size());", "0, 0);")]),
    ("repair ignores its memory limit", "RepairStrategy.java",
     [("lru.evictToFit(query.key())", "List.<String>of()"), ("lru.evictToFit(null)", "List.<String>of()")]),
    ("eager refill instead of lazy", "RepairStrategy.java",
     [("RefillPolicy.LAZY", "RefillPolicy.EAGER")]),
    ("warm-up searches counted", "Simulation.java",
     [("                            t.searchesAtStart = t.strategy.listSearches();\n", "")]),
    ("BM25 b = 0.5", "Bm25Scoring.java",
     [("static final double B = 0.75;", "static final double B = 0.5;")]),
    ("vector noise 0.5", "TextAndVectorModel.java",
     [("static final double VECTOR_NOISE_SIGMA = 0.2;", "static final double VECTOR_NOISE_SIGMA = 0.5;")]),
    ("changed prices drawn fresh", "Workload.java",
     [("model.changedPrice(changeRnd, old.priceCents())", "model.price(changeRnd)")]),
    ("wrong change mix (constant)", "ChangeMix.java",
     [("BALANCED(25, 25, 40, 10)", "BALANCED(25, 25, 10, 40)")]),
    ("wrong change mix (thresholds)", "Workload.java",
     [("if (w < mix.insert + mix.delete + mix.price) {", "if (w < mix.insert + mix.delete + mix.text) {")]),
    ("delete-affected ignores a product that moved or left", "DeleteAffectedCache.java",
     [("yield true; // it moved within, or left, the first L", "yield false;")]),
    ("delete-affected compares with the L-th entry the wrong way", "DeleteAffectedCache.java",
     [("list.entries.getLast()) < 0;", "list.entries.getLast()) > 0;")]),
    ("delete-affected invalidates a full list of exactly L matches", "DeleteAffectedCache.java",
     [("if (list.entries.size() < params.depthL()) {", "if (list.holdsAllMatches) {")]),
    ("repair skips changes", "RepairStrategy.java",
     [("for (CacheEntry entry : cache.apply(change)) {", "for (CacheEntry entry : List.<CacheEntry>of()) {")]),
    ("clear-all does not clear", "ClearAllCache.java",
     [("        entries.clear();\n", "")]),
    ("LRU evicts the wrong key", "LruBudget.java",
     [("if (!key.equals(protect)) {", "if (key.equals(protect)) {")]),
    ("memo keeps a list when a new product ranks above its last entry", "SimBackend.java",
     [("return m.top().size() < m.depth() || !ranksAfter(fresh.score(), id, m.top().getLast());",
       "return m.top().size() < m.depth();")]),
    ("memo ignores a score change of a kept product", "SimBackend.java",
     [("return !old.equals(fresh);", "return fresh == null;")]),
]


def main():
    caught = 0
    for name, file, edits in MUTATIONS:
        path = SRC + file
        original = open(path, encoding="utf-8").read()
        mutated = original
        for old, new in edits:
            if mutated.count(old) != 1:
                print(f"SETUP ERROR {name}: '{old[:50]}' found {mutated.count(old)} times")
                sys.exit(1)
            mutated = mutated.replace(old, new)
        open(path, "w", encoding="utf-8").write(mutated)
        try:
            out = subprocess.run(["bash", GW, ":simulator:test", "--rerun"], capture_output=True, text=True,
                                 encoding="utf-8", errors="replace").stdout
        finally:
            open(path, "w", encoding="utf-8").write(original)
        if open(path, encoding="utf-8").read() != original:
            print("RESTORE FAILED for " + path)
            sys.exit(1)
        failed = sorted(set(re.sub(r"\s+FAILED$", "", l).strip() for l in out.splitlines()
                            if l.rstrip().endswith(" FAILED") and " > " in l))
        compile_error = "error:" in out and not failed
        if "BUILD SUCCESSFUL" in out:
            print(f"NOT CAUGHT: {name}")
        else:
            caught += 1
            why = "compile error" if compile_error else "; ".join(failed)
            print(f"caught: {name}\n    by: {why}")
        sys.stdout.flush()
    print(f"\n{caught} of {len(MUTATIONS)} planted bugs caught")


if __name__ == "__main__":
    main()

"""Plants one bug at a time in the simulator, runs its tests, and records which tests fail.

Usage (from the repository root): python simulator/mutations.py [part of a bug name] [test filter]
  all bugs, all simulator tests:  python simulator/mutations.py > runs/m2/mutations.txt
  only the three D9 settings:     python simulator/mutations.py "D9 setting" "*WorkloadTest*"
  only the bugs of D14:           python simulator/mutations.py "D14" "*D14*"
Each source file is restored byte for byte after its run; the script stops if a restore does not match.
Options through the environment: MUTATIONS_SHARD=0/2 runs every second bug, and MUTATIONS_GRADLE names another
Gradle script (default: ./gradlew). MUTATIONS_MODULE runs the tests of another module. With both, two exported copies of the repository can share the work.
"""
import os
import re
import subprocess
import sys

SRC = "simulator/src/main/java/hybridcache/sim/"
CORE = "../../../../../../core/src/main/java/hybridcache/core/"  # from the folder of any module
GW = os.environ.get("MUTATIONS_GRADLE", "./gradlew")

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
    ("D9 setting: topic words 0.5 instead of 0.6", "TextAndVectorModel.java",
     [("TOPIC_TOKEN_PROBABILITY = 0.6;", "TOPIC_TOKEN_PROBABILITY = 0.5;")]),
    ("D9 setting: query vectors from the own topic 0.7 instead of 0.8", "Workload.java",
     [("QUERY_SAME_CLUSTER = 0.8;", "QUERY_SAME_CLUSTER = 0.7;")]),
    ("D9 setting: product IDs in creation order", "Workload.java",
     [("id = 1 + (long) (idRnd.nextDouble() * MAX_ID);", "id = usedIds.size() + 1;")]),
    # The eight bugs that the student asked for when approving D14. The last one is planted in two places.
    ("D14: shrinks without fusing again after a change", "ShrinkCache.java",
     [("if (!entry.fusedIsCurrent()) {", "if (false) {")]),
    ("D14: checks only the new key, not the old key", CORE + "SmallEntry.java",
     [("return ranksAtOrAbove(oldKey, keyAtL) || ranksAtOrAbove(newKey, keyAtL);",
       "return ranksAtOrAbove(newKey, keyAtL);")]),
    ("D14: 'above' instead of 'at or above' the stored key", CORE + "SmallEntry.java",
     [("ScoredId.RANK_ORDER.compare(key, keyAtL) <= 0;", "ScoredId.RANK_ORDER.compare(key, keyAtL) < 0;")]),
    ("D14: a list with fewer than L matches is treated as not affected", CORE + "SmallEntry.java",
     [("return true; // fewer than L matches", "return false; // fewer than L matches")]),
    ("D14: a full entry that needs a refill is shrunk instead of removed", "ShrinkCache.java",
     [("            if (needsRefill(entry)) {", "            if (false) {")]),
    ("D14: small entries are evicted while full entries are left", "ShrinkCache.java",
     [("            if (full.size() == 0) {", "            if (small.size() > 0) {")]),
    ("D14: shrinking counts as a read", "ShrinkCache.java",
     [("    private final SmallEntries small;\n", "    private final SmallEntries small;\n    private long lastNow;\n"),
      ("        String key = query.key();\n", "        String key = query.key();\n        lastNow = now;\n"),
      ("long lastRead = full.lastRead(key);", "long lastRead = lastNow;")]),
    ("D14: wrong byte count after shrinking (two list entries too many)", "EntrySize.java",
     [("of(entry.query(), entry.topK().size(), 0, 0)", "of(entry.query(), entry.topK().size(), 1, 1)")]),
    ("D14: wrong byte count after a change (full entries not measured again)", "ShrinkCache.java",
     [("            full.resize(entry.query().key(), MemoryModel.repairEntry(entrySize, entry, entry.topK().size()));\n", "")]),
    # Further bugs around D14, chosen by Claude.
    ("D14 extra: an event carries the new version as the old one", "Workload.java",
     [("return new Event.Write(new Change.Upsert(++seq, updated), old);",
       "return new Event.Write(new Change.Upsert(++seq, updated), updated);")]),
    ("D14 extra: a deleted small entry still counts its bytes", CORE + "ByLastRead.java",
     [("            totalBytes -= slot.bytes;\n", "            totalBytes -= slot.entry instanceof SmallEntry ? 0 : slot.bytes;\n")]),
    ("D14 extra: reading a small entry does not update its last read", CORE + "SmallEntries.java",
     [("        stored.markRead(key, now);\n", "")]),
    ("D14 extra: 64 instead of 384 dimensions decide", "D14.java",
     [("static final int VECTOR_DIMS = 384;", "static final int VECTOR_DIMS = 64;")]),
    ("D14 extra: R = 50 instead of 10", "D14.java",
     [("new SimParams(10, 100, 10, 60)", "new SimParams(10, 100, 50, 60)")]),
    ("D14 extra decision: small entries only replace shrink without their own go", "DecisionD14.java",
     [("return smallOnly == Decision.Verdict.GO ? Result.GO_WITH_SMALL_ENTRIES_ONLY : Result.DISCUSS;",
       "return Result.GO_WITH_SMALL_ENTRIES_ONLY;")]),
    ("D14 extra decision: the simplicity rule adds up both sizes", "DecisionD14.java",
     [("            if (count(cells, n, CellResult::fullEntriesHelp) >= 4) {",
       "            if (cells.stream().filter(CellResult::fullEntriesHelp).count() >= 4) {")]),
    ("D14 extra decision: 1 to 4 winning cells mean discuss", "DecisionD14.java",
     [("fewest <= 3 ? Decision.Verdict.DISCUSS", "fewest <= 4 ? Decision.Verdict.DISCUSS")]),
    ("D14 extra decision: runs with seeds 1 to 5 are accepted", "DecisionD14.java",
     [("if (seed < D14.FIRST_SEED || seed > D14.LAST_SEED) {", "if (seed > D14.LAST_SEED) {")]),
    # Found by the outside review of b5b67fc: no test failed without C2 for small entries only.
    ("D14 review: small entries only need not pass C2", "DecisionD14.java",
     [("return smallOnlyC1() && smallOnlyC2();", "return smallOnlyC1();")]),
    ("D14 review: small entries only need not pass C1", "DecisionD14.java",
     [("return smallOnlyC1() && smallOnlyC2();", "return smallOnlyC2();")]),
    ("D14 review: shrink need not pass C2", "DecisionD14.java",
     [("return shrinkC1() && shrinkC2();", "return shrinkC1();")]),
    ("D14 review: shrink need not pass C1", "DecisionD14.java",
     [("return shrinkC1() && shrinkC2();", "return shrinkC2();")]),
]


def main(mutations=MUTATIONS, src=SRC, module="simulator"):
    module = os.environ.get("MUTATIONS_MODULE", module)
    part = sys.argv[1] if len(sys.argv) > 1 else ""
    tests = ["--tests", sys.argv[2]] if len(sys.argv) > 2 else []
    shard, shards = map(int, os.environ.get("MUTATIONS_SHARD", "0/1").split("/"))
    chosen = [m for m in mutations if part in m[0]][shard::shards]
    caught = 0
    for name, file, edits in chosen:
        path = src + file
        with open(path, "rb") as f:
            original = f.read()
        mutated = original.decode("utf-8").replace("\r\n", "\n")
        for old, new in edits:
            if mutated.count(old) != 1:
                print(f"SETUP ERROR {name}: '{old[:50]}' found {mutated.count(old)} times")
                sys.exit(1)
            mutated = mutated.replace(old, new)
        with open(path, "wb") as f:
            f.write(mutated.encode("utf-8"))
        try:
            out = subprocess.run(["bash", GW, f":{module}:test", *tests, "--rerun"], capture_output=True, text=True,
                                 encoding="utf-8", errors="replace").stdout
        finally:
            with open(path, "wb") as f:
                f.write(original)
        with open(path, "rb") as f:
            if f.read() != original:
                print("RESTORE FAILED for " + path)
                sys.exit(1)
        failed = sorted(set(re.sub(r"\s+FAILED$", "", l).strip() for l in out.splitlines()
                            if l.rstrip().endswith(" FAILED") and " > " in l))
        if "BUILD SUCCESSFUL" not in out and not failed:
            print(f"SETUP ERROR {name}: no test failed, so it probably does not compile")
            sys.exit(1)
        if "BUILD SUCCESSFUL" in out:
            print(f"NOT CAUGHT: {name}")
        else:
            caught += 1
            print(f"caught: {name}\n    by: {'; '.join(failed)}")
        sys.stdout.flush()
    print(f"\n{caught} of {len(chosen)} planted bugs caught")


if __name__ == "__main__":
    main()

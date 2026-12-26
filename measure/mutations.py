"""Plants one bug at a time in the module measure (M6, D19) and records which tests fail.

Usage (from the repository root): python measure/mutations.py [part of a bug name]
Works like simulator/mutations.py, but each bug names the test tasks that should catch it, because the test on real
ESCI products is a task of its own (esciTest; it needs the files in ../data). Each source file is restored byte for
byte after its run; the script stops if a restore does not match. MUTATIONS_SHARD=0/2 runs every second bug, and
MUTATIONS_GRADLE names another Gradle script (default: ./gradlew).
"""
import os
import re
import subprocess
import sys

SRC = "measure/src/main/java/hybridcache/"
GW = os.environ.get("MUTATIONS_GRADLE", "./gradlew")

# The test tasks for each kind of bug. The helper's bugs must be caught on real data too (D19, check a).
HELPER = [":measure:test", "--tests", "*LuceneExactTest*", "--rerun", ":measure:esciTest", "--tests", "*EsciExactTest.theHelper*",
          "--rerun"]
LOOP = [":measure:test", "--tests", "*M6SimulationTest*", "--rerun", ":measure:esciTest", "--tests", "*EsciExactTest.theHelperEquals*",
        "--rerun"]
TRAFFIC = [":measure:esciTest", "--rerun"]
CELL = [":measure:test", "--tests", "*M6CellTest*", "--rerun", ":measure:esciTest", "--tests", "*EsciExactTest.theHelperEquals*",
        "--rerun"]
DECISION = [":measure:test", "--tests", "*DecisionM6Test*", "--rerun"]
COPY = [":measure:test", "--tests", "*FixedCopyTest*", "--rerun"]
AFTER = [":measure:test", "--tests", "*DecisionM6Test*", "--tests", "*AttackM6Test*", "--tests", "*FixedCopyTest*", "--rerun"]

ALTER = "        return m.top().size() < m.depth() || !SimBackend.ranksAfter(fresh.score(), id, m.top().getLast());"
CHECK_LOOP = "        for (ListKind kind : ListKind.values()) {\n            Memo m = memo.get(kind).get(query.key());"
EPOCH_ADD = "Math.multiplyExact(Math.multiplyExact(2L * row.endEntries(), r.rate()), r.measured()));"

MUTATIONS = [
    # The exact helper (LuceneExact)
    ("helper: a product that newly matches a list that holds every match is missed", "sim/LuceneExact.java",
     [(ALTER, "        return !SimBackend.ranksAfter(fresh.score(), id, m.top().getLast());")], HELPER),
    ("helper: ties at the end of a full list are ignored", "sim/LuceneExact.java",
     [(ALTER, "        return m.top().size() < m.depth() || fresh.score() > m.top().getLast().score();")], HELPER),
    ("helper: a new score of a product in the list is missed", "sim/LuceneExact.java",
     [("            return !old.equals(fresh);", "            return fresh == null;")], HELPER),
    ("helper: a product in the list that is deleted or stops matching is missed", "sim/LuceneExact.java",
     [("            return !old.equals(fresh);", "            return fresh != null && !old.equals(fresh);")], HELPER),
    ("helper: the filter is ignored when a change is checked", "sim/LuceneExact.java",
     [("        if (now != null && m.query().filter().passes(now)) {", "        if (now != null) {")], HELPER),
    ("helper: a new epoch keeps the old lists", "sim/LuceneExact.java",
     [("            memo.values().forEach(Map::clear);\n", "")], HELPER),
    ("helper: a change does not update the kept lists", "sim/LuceneExact.java",
     [("        updateMemo(change);\n        return change;", "        return change;")], HELPER),
    ("helper check: scores compared as float, not bit for bit", "sim/LuceneExact.java",
     [("                    || Double.doubleToRawLongBits(a.get(i).score()) != Double.doubleToRawLongBits(b.get(i).score())) {",
       "                    || (float) a.get(i).score() != (float) b.get(i).score()) {")], HELPER),
    ("helper check: only the text list is compared", "sim/LuceneExact.java",
     [(CHECK_LOOP, CHECK_LOOP.replace("ListKind.values()", "List.of(ListKind.TEXT)"))], HELPER),
    ("helper check: a shorter list passes", "sim/LuceneExact.java",
     [("        if (a.size() != b.size()) {\n            return false;\n        }\n", "")], HELPER),
    ("helper: short needs both lists short", "sim/LuceneExact.java",
     [("size() < depthL || search(query, ListKind.VECTOR", "size() < depthL && search(query, ListKind.VECTOR")], HELPER),
    # The loop (M6Simulation)
    ("loop: the first 2,000 measured reads are checked only every 100th", "sim/M6Simulation.java",
     [("if ((measuring && readIndex - warmupReads < checkAllFirst) || (readIndex + 1) % checkEvery == 0) {",
       "if ((readIndex + 1) % checkEvery == 0) {")], LOOP),
    ("loop: every read counts as short", "sim/M6Simulation.java",
     [("                            if (isShort) {\n                                t.shortReads++;",
       "                            if (true) {\n                                t.shortReads++;")], LOOP),
    ("loop: searches caused by a change are counted from the start of the run", "sim/M6Simulation.java",
     [("long invalidatedBefore = measuring && isShort ? t.strategy().searchesByCause()[invalidated] : 0;",
       "long invalidatedBefore = 0;")], LOOP),
    ("loop: an answer is stale only if its length differs", "sim/M6Simulation.java",
     [("if (!answer.equals(answerNow)) {", "if (answer.size() != answerNow.size()) {")], LOOP),
    ("loop: searches by cause include the warm-up", "sim/M6Simulation.java",
     [("                causes[i] -= t.causesAtStart[i];\n", "")], LOOP),
    ("loop: changes of the warm-up are counted", "sim/M6Simulation.java",
     [("                        if (measuring) {\n                            t.changes++;",
       "                        t.changes++;\n                        if (measuring) {")], LOOP),
    ("loop: a read with one search counts as a hit", "sim/M6Simulation.java",
     [("if (searched == 0) {", "if (searched <= 1) {")], LOOP),
    # The traffic (M6Traffic, EsciTraffic)
    ("traffic: the order of popularity is the same for every seed", "sim/M6Traffic.java",
     [("            int j = queryRnd.nextInt(i + 1);", "            int j = i;")], TRAFFIC),
    ("traffic: the rate is per 10,000 requests", "sim/M6Traffic.java",
     [("if (trafficRnd.nextInt(1000) < changesPer1000) {", "if (trafficRnd.nextInt(10_000) < changesPer1000) {")], TRAFFIC),
    ("traffic: the strategies do not get the old product", "sim/M6Traffic.java",
     [("return new Event.Write(exact.apply(w), w.before() == null ? null : w.before().analyzed(analysis));",
       "return new Event.Write(exact.apply(w), null);")], TRAFFIC),
    ("traffic: alpha is ignored", "sim/M6Traffic.java",
     [("new Zipf(queries.size(), zipfAlpha);", "new Zipf(queries.size(), 1.0);")], TRAFFIC),
    ("traffic: the read after a change is lost", "sim/M6Traffic.java", [("            pending = read;\n", "")], TRAFFIC),
    ("traffic: another catalogue seed than D16's", "search/EsciTraffic.java",
     [("CATALOGUE_SEED = 402;", "CATALOGUE_SEED = 403;")], TRAFFIC),
    ("traffic: the mix is ignored", "search/EsciTraffic.java",
     [("SmallChanges.Mix.valueOf(mix)", "SmallChanges.Mix.BALANCED")], TRAFFIC),
    # The settings of a run (M6Cell)
    ("cell: the budget of 500 entries, not the main one", "sim/M6Cell.java",
     [("MAIN_BUDGET_ENTRIES = 1_500;", "MAIN_BUDGET_ENTRIES = 500;")], CELL),
    ("cell: an epoch of 1,000 changes", "sim/M6Cell.java",
     [("EPOCH_CHANGES = 10_000; // D16", "EPOCH_CHANGES = 1_000; // D16")], CELL),
    ("cell: only the first 200 reads checked", "sim/M6Cell.java",
     [("CHECK_ALL_FIRST = 2_000;", "CHECK_ALL_FIRST = 200;")], CELL),
    ("cell: the warm-up is measured", "sim/M6Cell.java",
     [("events, c.warmup(), c.checkAllFirst(), CHECK_EVERY);", "events, 0, c.checkAllFirst(), CHECK_EVERY);")], CELL),
    ("cell: small entries only is left out", "sim/M6Cell.java",
     [("        out.add(new Simulation.Entrant(new SmallOnlyCache(params, scoring, exact, budget, size), budget));\n", "")], CELL),
    # The decision (DecisionM6)
    ("decision: C1 needs only 25% fewer searches", "sim/DecisionM6.java",
     [("boolean c1 = 10 * smallOnly <= 7 * against;", "boolean c1 = 4 * smallOnly <= 3 * against;")], DECISION),
    ("decision: C2 equality does not meet the limit", "sim/DecisionM6.java",
     [("boolean c2 = 10 * smallOnly <= 7 * deleteAffected;", "boolean c2 = 10 * smallOnly < 7 * deleteAffected;")], DECISION),
    ("decision: a stale rate of exactly 1% does not qualify", "sim/DecisionM6.java",
     [("boolean qualifies = 100 * stale <= measured;", "boolean qualifies = 100 * stale < measured;")], DECISION),
    ("decision: a tie goes to the larger TTL", "sim/DecisionM6.java",
     [("(bestTtl == null || searches < bestSearches)", "(bestTtl == null || searches <= bestSearches)")], DECISION),
    ("decision: no epoch addition", "sim/DecisionM6.java", [(EPOCH_ADD, "0L);")], DECISION),
    ("decision: the epoch addition ignores the rate", "sim/DecisionM6.java",
     [(EPOCH_ADD, "Math.multiplyExact(2L * row.endEntries(), r.measured()));")], DECISION),
    ("decision: the best seed decides, not the median", "sim/DecisionM6.java",
     [("        return sorted[SEEDS / 2];", "        return sorted[SEEDS - 1];")], DECISION),
    ("decision: the claim holds only with 5 cells", "sim/DecisionM6.java",
     [("Outcome outcome = winning >= 4 ?", "Outcome outcome = winning >= 5 ?")], DECISION),
    ("decision: one stale answer of an exact strategy is accepted", "sim/DecisionM6.java",
     [("if (r.rows().get(exact).staleReads() != 0) {", "if (r.rows().get(exact).staleReads() > 1) {")], DECISION),
    ("decision: runs of two commits are accepted", "sim/DecisionM6.java",
     [("if (commits.size() > 1) {", "if (commits.size() > 2) {")], DECISION),
    ("decision: C1 always compares with no cache", "sim/DecisionM6.java",
     [("long against = bestTtl == null ? noCache : bestSearches;", "long against = noCache;")], DECISION),
    ("decision: the numbers without the epoch addition decide", "sim/DecisionM6.java",
     [("int winning = (int) cells.stream().filter(CellResult::wins).count();",
       "int winning = (int) cells.stream().filter(CellResult::winsPlain).count();")], DECISION),
    ("decision: a run in which an epoch ended is accepted", "sim/DecisionM6.java",
     [('if (!String.valueOf(c.get("epochAtStart")).equals(c.get("epochAtEnd"))) {', "if (false) {")], DECISION),
    # The fixed copy (FixedCopy)
    ("copy: the commit is not compared", "sim/FixedCopy.java",
     [("if (!commit.equals(expectedCommit)) {", "if (commit.isEmpty()) {")], COPY),
    ("copy: only the names of the jars are compared", "sim/FixedCopy.java",
     [("if (!found.equals(listed)) {", "if (!found.keySet().equals(listed.keySet())) {")], COPY),
    ("copy: an uncommitted build is accepted", "sim/FixedCopy.java",
     [('if (commit.endsWith("-dirty") || commit.isEmpty()) {', "if (commit.isEmpty()) {")], COPY),
    # After the attack at the end of M6: the fixes of its findings
    ("after attack: any alpha is accepted", "sim/DecisionM6.java",
     [("boolean ok = Arrays.stream(M6Cell.ALPHAS).anyMatch(a -> a == alpha) &&", "boolean ok = alpha == alpha &&")], AFTER),
    ("after attack: any rate is accepted", "sim/DecisionM6.java",
     [("Arrays.stream(M6Cell.RATES).anyMatch(x -> x == rate)", "rate == rate")], AFTER),
    ("after attack: any mix is accepted", "sim/DecisionM6.java",
     [("&& Arrays.asList(M6Cell.MIXES).contains(mix) &&", "&& mix != null &&")], AFTER),
    ("after attack: a duplicate is found by how the seed is written", "sim/DecisionM6.java",
     [("if (!seen.add(key)) {", 'if (!seen.add(r.cellKey() + ", seed " + r.cell().get("seed"))) {')], AFTER),
    ("after attack: fewer checks than D19 are accepted", "sim/DecisionM6.java",
     [('if (parse(c.get("checkedReads")) != expectedChecks) {', 'if (parse(c.get("checkedReads")) < M6Cell.CHECK_ALL_FIRST) {')], AFTER),
    ("after attack: a helper failure file is ignored", "sim/DecisionM6.java",
     [('if (f.getFileName().toString().startsWith("HELPER-FAILURE")) {', "if (false) {")], AFTER),
    ("after attack: a file listed twice is accepted", "sim/FixedCopy.java",
     [("if (listed.put(parts[2], parts[1]) != null) {", "if (listed.put(parts[2], parts[1]) == null && false) {")], AFTER),
]


def main():
    part = sys.argv[1] if len(sys.argv) > 1 else ""
    shard, shards = map(int, os.environ.get("MUTATIONS_SHARD", "0/1").split("/"))
    chosen = [m for m in MUTATIONS if part in m[0]][shard::shards]
    caught = 0
    for name, file, edits, tasks in chosen:
        path = SRC + file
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
            out = subprocess.run(["bash", GW, *tasks, "--continue"], capture_output=True, text=True, encoding="utf-8",
                                 errors="replace").stdout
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
            print(out[-3000:])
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

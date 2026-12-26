#!/usr/bin/env python3
"""Checks every number in README.md and docs/RESULTS.md against the file it comes from.

Run from the repository root:  python docs/check_numbers.py

Each claim below is a piece of text that must occur exactly once in its document. Every number
in that text is compared with a value read or computed from a saved run, the code, or a rule in
docs/DECISIONS.md. A number in a document that no claim covers is reported as unchecked. The
script exits with 1 if a number differs or is unchecked.

Kinds of claims:
  measured  a number from a saved run in runs/
  setting   a value fixed in the code
  rule      a value fixed in docs/DECISIONS.md before the result
  source    a year or venue of prior work, as docs/RELATED_WORK.md gives it
  label     not a quantity: an example number in a made-up story, a step number, a version of a tool
  demo      a value set by hand in the demo and shown in a screenshot; no run holds it

Rounding: a number written with d decimals must equal the source rounded to d decimals. A number
marked "about" may differ from the source by the step given in its claim.
"""
import glob
import json
import os
import re
import statistics
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NUMBER = re.compile(r"(?<![\w\-/.])(\d{1,3}(?:,\d{3})+|\d+)(\.\d+)?(?![\w])")


def text(path):
    with open(os.path.join(ROOT, path), encoding="utf-8") as f:
        return f.read().replace("\r", "")


def value(s):
    return float(s.replace(",", ""))


def strip_targets(doc):
    """Blanks link targets, URLs and image attributes (paths, widths), keeping every offset."""
    blank = lambda m: " " * len(m.group(0))
    doc = re.sub(r"\]\([^)]*\)", blank, doc)
    doc = re.sub(r"(src|srcset|href|width)=\"[^\"]*\"", blank, doc)
    doc = re.sub(r"https?://\S+", blank, doc)
    return doc


# ---------------------------------------------------------------- sources

SAV = text("runs/m6/savings-decision.txt")
SYS = text("runs/m6/system-summary.txt")
D9 = text("runs/m2/decision-report/decision.md")
D14 = text("runs/m2/d14-report/decision.md")
DRIFT = text("runs/m3/drift-esci/summary.txt")
DEC = text("docs/DECISIONS.md")
RELATED = text("docs/RELATED_WORK.md")
SEED1 = text("runs/m2/check-seed1.txt")
CRASH = text("runs/m4/crash-6-seeds-after-attack.txt")
KILLS = text("runs/m4/kills-and-readers-after-attack.txt")
CI = text("runs/m6/ci-linux.txt")
PIPELINE = text("pipeline/src/main/java/hybridcache/pipeline/Pipeline.java")
SERVER_MAIN = text("server/src/main/java/hybridcache/server/Main.java")
PREPARE = text("search/prepare_esci.py")
TTL_PANEL = text("server/src/main/java/hybridcache/server/TtlPanel.java")
GRADLE = text("core/build.gradle.kts")
SMALL_CATALOGUE = text("search/src/main/resources/hybridcache/search/small-catalogue.tsv")
REPLAYS = [text(p) for p in sorted(glob.glob(os.path.join(ROOT, "runs/m3/step7/replay-*.txt")))]


def decision_section(name):
    start = DEC.index("\n## " + name)
    end = DEC.find("\n## ", start + 1)
    return DEC[start:end if end > 0 else len(DEC)]


def one(pattern, source, group=1):
    found = re.findall(pattern, source, re.M)
    if len(found) != 1:
        raise SystemExit(f"source pattern {pattern!r} found {len(found)} times, expected once")
    m = found[0]
    return m if isinstance(m, str) else m[group - 1]


# The 8 cells of D19, medians of 5 seeds, with the epoch addition (the deciding numbers).
CELLS = []
for m in re.finditer(r"^alpha ([\d.]+), rate (\d+), (\w+): no cache ([\d.]+); best TTL ttl-(\d+) ([\d.]+) .*?"
                     r"delete-affected ([\d.]+) \(([\d.]+)\); small-only ([\d.]+) \(([\d.]+)\)", SAV, re.M):
    CELLS.append(dict(alpha=m[1], rate=int(m[2]), mix=m[3], none=float(m[4]), ttl_value=int(m[5]),
                      ttl=float(m[6]), da=float(m[7]), small=float(m[9])))
assert len(CELLS) == 8, CELLS
REDUCTION = [100 * (1 - c["small"] / c["none"]) for c in CELLS]
WINS = int(one(r"^Winning cells: (\d+) of 8 with the epoch addition", SAV))
END_ENTRIES = {k: [int(x) for x in re.findall(rf"^  {k}: .*; (\d+)$", SAV, re.M)] for k in ("small-only", "delete-affected")}
SHORT_READS = [float(x) for x in re.findall(r"^  small-only, short queries \(median share\): reads ([\d.]+)%", SAV, re.M)]
SHORT_SEARCHES = [float(x) for x in re.findall(r"^  small-only, short queries .*list-searches ([\d.]+)%", SAV, re.M)]
TTL_SWEEP = sorted({int(x) for x in re.findall(r"^  ttl-(\d+):", SAV, re.M)})

ROWS = []
for path in sorted(glob.glob(os.path.join(ROOT, "runs/m6/savings/*/results.jsonl"))):
    with open(path, encoding="utf-8") as f:
        ROWS.append([json.loads(line) for line in f if line.strip()])
RUNS = len(ROWS)
SEEDS_PER_CELL = {len({r[0]["seed"] for r in ROWS if (r[0]["alpha"], r[0]["rate"], r[0]["mix"]) == key})
                  for key in {(r[0]["alpha"], r[0]["rate"], r[0]["mix"]) for r in ROWS}}
CHECKED = sum(r[0]["checkedReads"] for r in ROWS)  # a check that differs stops the run (HelperDifference)

# D9 and D14 reports: per cell, searches of the best qualifying TTL, delete-affected and the design.
def report_rows(report, columns):
    out = []
    for line in report.split("\n"):
        m = re.match(r"\| n=(\d+) a=([\d.]+) rate=(\d+) (\w+) \| ttl-\d+ \| (.*)", line)
        if m:
            cells = [c.strip() for c in m[5].split("|")]
            out.append(dict(n=int(m[1]), rate=int(m[3]), **{k: int(cells[i]) for k, i in columns.items()}))
    return out

D9_ROWS = report_rows(D9, {"ttl": 0, "da": 1, "design": 2})
D14_ROWS = report_rows(D14, {"ttl": 0, "da": 1, "design": 7})  # the small-only column
assert len(D9_ROWS) == 16 and len(D14_ROWS) == 16
for r in D9_ROWS + D14_ROWS:
    r["ratio"] = r["design"] / min(r["ttl"], r["da"])
D14_WINS = {}
for m in re.finditer(r"^\| (.+?) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \|$", D14, re.M):
    D14_WINS[(m[1], int(m[2]))] = (int(m[3]), int(m[4]), int(m[5]))  # shrink, small only, shrink below small

def wins(setting, n, design):
    return D14_WINS[(setting, n)][0 if design == "shrink" else 1]

MAIN = "Main budget, 384 dimensions (decides)"
THIRD, TENTH = "2,640,000 bytes (500 entries)", "792,000 bytes (150 entries)"
BYTES8, DIM64 = "8 bytes per list entry", "64 dimensions"

# Drift (D16).
DRIFT_CELLS = {}
for m in re.finditer(r"^== ([\d,]+) products, (\w+), (\w+)\nlongest good epoch: median (\d+), worst (\d+)", DRIFT, re.M):
    DRIFT_CELLS[(int(value(m[1])), m[2], m[3])] = (int(m[4]), int(m[5]))
OTHER_AT_10000 = [float(x) for x in re.findall(r"^  10,000 +[\d.]+% +([\d.]+)%", DRIFT, re.M)]
assert len(DRIFT_CELLS) == 8 and len(OTHER_AT_10000) == 8
MEASURED_EPOCHS = sorted({int(value(x)) for x in re.findall(r"^ +([\d,]+) +[\d.]+% +[\d.]+%", DRIFT, re.M)})

# System measurements (D19 sections 3 to 6).
def timing(section, kind, column):
    block = SYS[SYS.index(section):]
    m = re.search(rf"^  {kind} +\d+ answers: median +([\d.]+), p95 +([\d.]+), p99 +([\d.]+), mean +([\d.]+)", block, re.M)
    return float(m[{"median": 1, "p99": 3, "mean": 4}[column]])

NO_VECTOR = "without the vector module"
WITH_VECTOR = "with --add-modules jdk.incubator.vector"
LOCK = [dict(changes=m[1], traffic=m[2], readers=int(m[3]), searches=int(m[4]), hits=int(m[5]),
             repeats=[tuple(int(y) for y in x.split("/")) for x in m[6].split()])
        for m in re.finditer(r"^  (none|10/s) +(normal|hits-only) +(\d+) +(\d+) +(\d+) +\d+ +\d+  (.*)$", SYS, re.M)]
assert len(LOCK) == 16

def lock(changes, traffic, readers, field):
    return next(r[field] for r in LOCK if (r["changes"], r["traffic"], r["readers"]) == (changes, traffic, readers))

def measured_bytes(name):
    return statistics.median(float(x) for x in re.findall(rf"^  {name} +repeat \d: .*measured ([\d.]+) per entry", SYS, re.M))

def counted_bytes(name):
    return {float(x) for x in re.findall(rf"^  {name} +repeat \d: .*counted ([\d.]+) per entry", SYS, re.M)}.pop()

REFRESH_MEAN = float(one(r"^  reader refresh +\d+: .*mean +([\d.]+)", SYS))
ALL_THREE_MEAN = float(one(r"^  all three +\d+: .*mean +([\d.]+)", SYS))

# Code settings.
SETTINGS = [int(x.replace("_", "")) for x in one(r"return new Settings\(([\d_, ]+)\);", PIPELINE).split(",")]
TOP_K, DEPTH_L, RRF_K = SETTINGS[0], SETTINGS[1], SETTINGS[2]
POLL_MS = int(one(r"pipeline\.startRelay\((\d+)\);", SERVER_MAIN))
QUERIES = int(one(r"^QUERIES, SMALL, LARGE, ASIDE = ([\d_]+),", PREPARE).replace("_", ""))
DATA_BYTES = sum(int(x.replace("_", "")) for x in re.findall(r'^    "[\w/.]+": \(([\d_]+),', PREPARE, re.M))
DATA_FILES = len(re.findall(r'^    "[\w/.]+": \(([\d_]+),', PREPARE, re.M))
SMALL_PRODUCTS = len(SMALL_CATALOGUE.strip().split("\n")) - 1 - SMALL_CATALOGUE.count("\n#")
JDK = int(one(r"JavaLanguageVersion\.of\((\d+)\)", GRADLE))
TTL = int(one(r"static final long TTL = ([\d_]+);", TTL_PANEL).replace("_", ""))
CI_MINUTES = (lambda m: int(m[1]) + int(m[2]) / 60)(re.search(r"BUILD SUCCESSFUL in (\d+)m (\d+)s", CI))
CRASH_POINTS = len(re.findall(r"forced crashes", CRASH))
CRASH_ANSWERS = sum(int(x) for x in re.findall(r"answers compared +(\d+)", CRASH))
CRASH_FAILURES = int(one(r"^\d+ tests, (\d+) failures", CRASH))
KILL_COUNT = len(re.findall(r"^kill \d+ after", KILLS, re.M))
SEED1_READS = int(value(one(r"D14 runs: (\d+) stale of ([\d,]+) reads", SEED1, 2)))
SEED1_STALE = int(one(r"D14 runs: (\d+) stale of ([\d,]+) reads", SEED1, 1))
REPLAY_READS = sum(int(one(r"reads=(\d+), hits", r)) for r in REPLAYS)
REPLAY_DIFFERENCES = sum(int(one(r"^differences: (\d+)$", r)) for r in REPLAYS)
D9_RULES = decision_section("D9")
D19 = decision_section("D19")


# ---------------------------------------------------------------- claims

def near(doc, actual, step=None):
    """doc is the number as written. Without a step it must equal actual rounded to its decimals."""
    d = value(doc)
    if step is None:
        decimals = len(doc.split(".")[1]) if "." in doc else 0
        return round(actual, decimals) == d
    return abs(d - actual) <= step + 1e-9


def every(values, test):
    values = list(values)
    return bool(values) and all(test(v) for v in values)


def short_cells(rate):
    return [c for c in CELLS if c["rate"] == rate]


def d14_ten_thousand_busy():
    return [r for r in D14_ROWS if r["n"] == 10000 and r["rate"] == 10]


def margin(rate, alpha):
    return [c["small"] / c["ttl"] for c in CELLS if c["rate"] == rate and c["alpha"] == alpha]


def seeds_label():
    return f"seeds per cell {sorted(SEEDS_PER_CELL)}"


R, S = "README.md", "docs/RESULTS.md"
CLAIMS = [
    # (document, text, kind, {number as written: (actual, step or None, where it comes from)})
    (R, "keeps only its top 10", "setting", {"10": (TOP_K, None, "Pipeline.Settings topK")}),
    (R, "96% to 98% fewer list-searches than no cache, on 100,000 real ESCI products and their 5,000 queries (medians of 5 seeds)",
     "measured", {"96": (min(REDUCTION), 0.5, "smallest saving of the 8 cells, savings-decision.txt"),
                  "98": (max(REDUCTION), 0.5, "largest saving of the 8 cells"),
                  "100,000": ({r[0]["products"] for r in ROWS}.pop(), None, "products in every results.jsonl"),
                  "5,000": ({r[0]["queries"] for r in ROWS}.pop(), None, "queries in every results.jsonl"),
                  "5": (min(SEEDS_PER_CELL) if len(SEEDS_PER_CELL) == 1 else -1, None, "seeds per cell in runs/m6/savings")}),
    (R, "At most 0.70 times the searches of the best TTL cache and of a delete-affected cache in **8 of 8** traffic settings",
     "measured", {"0.70": (0.70 if "0.70" in D19 and every(CELLS, lambda c: c["small"] <= 0.70 * min(c["ttl"], c["da"])) else -1,
                           None, "D19 limit, and every cell below it"),
                  "8": (WINS if WINS == len(CELLS) else -1, None, "Winning cells: 8 of 8, savings-decision.txt")}),
    (R, "67.2 million simulated answers, 167,200 checks on the real index, 27,216 answers after forced crashes, 0 different",
     "measured", {"67.2": (SEED1_READS / 1e6, None, "reads in check-seed1.txt"),
                  "167,200": (CHECKED, None, f"checkedReads over the {RUNS} runs"),
                  "27,216": (CRASH_ANSWERS, None, "answers compared, crash-6-seeds-after-attack.txt"),
                  "0": (SEED1_STALE + CRASH_FAILURES, None, "stale in check-seed1.txt plus failures of the crash tests")}),
    (R, "Claimed for 100,000 products only: at 10,000 the BM25 statistics must be renewed too often",
     "measured", {"100,000": (min(DRIFT_CELLS[k][0] for k in DRIFT_CELLS if k[0] == 100000) * 10, None,
                              "100,000-product cells of drift-esci (median epoch 10,000 changes)"),
                  "10,000": (10000 if max(DRIFT_CELLS[k][0] for k in DRIFT_CELLS if k[0] == 10000) < 1000 else -1, None,
                             "10,000-product cells: median epoch below the 1,000 changes D14 needs")}),
    (R, "About 130 searches per second for 1 to 8 readers",
     "measured", {"130": (130 if every([lock("none", "normal", n, "searches") for n in (1, 2, 4, 8)], lambda v: abs(v - 130) <= 10) else -1,
                          None, "normal traffic without changes, 1 to 8 readers, within 10 of 130"),
                  "1": (min(r["readers"] for r in LOCK), None, "fewest readers measured"),
                  "8": (max(r["readers"] for r in LOCK), None, "most readers measured")}),
    (R, "Measured bytes per entry are above the model (2,490 against 1,742)",
     "measured", {"2,490": (measured_bytes("small-only"), 10, "median of 3 repeats, system-summary.txt"),
                  "1,742": (counted_bytes("small-only"), None, "counted bytes, system-summary.txt")}),
    (R, "on 100,000 real products. It says", "measured", {"100,000": ({r[0]["products"] for r in ROWS}.pop(), None, "products of the M6 runs")}),
    (R, "the fused top 10 with", "setting", {"10": (TOP_K, None, "Pipeline.Settings topK")}),
]

CLAIMS += [
    (R, 'api["HTTP API<br/>JDK server, 127.0.0.1"]', "setting", {"127.0": (127.0 if '"listen_addresses", "127.0.0.1"' in SERVER_MAIN else -1, None, "listen address in server Main")}),
    (R, '"miss: 2 list searches"', "rule", {"2": (2 if "(2 searches)" in DEC else -1, None, "a miss searches both lists, DECISIONS.md")}),
    (R, '"exact RRF, top 10"', "setting", {"10": (TOP_K, None, "Pipeline.Settings topK")}),
    (R, "loop every 10 ms", "setting", {"10": (POLL_MS, None, "startRelay in server Main")}),
    (R, '"polled every 10 ms"', "setting", {"10": (POLL_MS, None, "startRelay in server Main")}),
    (R, "new price for product 42", "label", {"42": (42, None, "an example product")}),
    (R, "replace product 42", "label", {"42": (42, None, "the same example product")}),
    (R, "You need JDK 25", "setting", {"25": (JDK, None, "Java toolchain, core/build.gradle.kts")}),
    (R, "also need Python 3.", "label", {"3": (3, None, "the major version of Python")}),
    (R, "The tests take about 6 minutes on the Linux CI", "measured", {"6": (CI_MINUTES, 0.5, "BUILD SUCCESSFUL time, runs/m6/ci-linux.txt")}),
    (R, "with 24 hand-written products", "setting", {"24": (SMALL_PRODUCTS, None, "rows of small-catalogue.tsv")}),
    (R, "The Rank Lab with 100,000 real products.** The data", "measured", {"100,000": ({r[0]["products"] for r in ROWS}.pop(), None, "products of the M6 runs")}),
    (R, "about 1.25 GB", "setting", {"1.25": (DATA_BYTES / 1e9, None, f"sizes of the {DATA_FILES} files in prepare_esci.py")}),
    (R, "Only the 5,000 ESCI queries can be searched", "setting", {"5,000": (QUERIES, None, "QUERIES in prepare_esci.py")}),
    (R, "67.2 million answers of caches that must be exact, 0 wrong", "measured",
     {"67.2": (SEED1_READS / 1e6, None, "check-seed1.txt"), "0": (SEED1_STALE, None, "stale in check-seed1.txt")}),
    (R, "80,000 answers, 0 different from a fresh search", "measured",
     {"80,000": (REPLAY_READS, None, "reads of the two replays in runs/m3/step7"), "0": (REPLAY_DIFFERENCES, None, "differences of the two replays")}),
    (R, "Crashes forced at 14 points, and 3 real process kills", "measured",
     {"14": (CRASH_POINTS, None, "crash points in crash-6-seeds-after-attack.txt"), "3": (KILL_COUNT, None, "kills in kills-and-readers-after-attack.txt")}),
    (R, "and 27,216 cached answers equal fresh searches", "measured", {"27,216": (CRASH_ANSWERS, None, "answers compared")}),
    (R, "The helper of the 40 savings runs on real products, against a full Lucene search | 167,200 checks, 0 different", "measured",
     {"40": (RUNS, None, "results.jsonl files in runs/m6/savings"), "167,200": (CHECKED, None, "checkedReads over the runs"),
      "0": (0 if all(r[0]["checkedReads"] > 0 for r in ROWS) else -1, None, "every run finished; a difference stops a run")}),
    (R, "96% of the time of a change is opening a fresh index reader", "measured",
     {"96": (100 * REFRESH_MEAN / ALL_THREE_MEAN, None, "reader refresh mean / all three mean, system-summary.txt")}),
    (R, "Only the 5,000 ESCI queries have vectors", "setting", {"5,000": (QUERIES, None, "QUERIES in prepare_esci.py")}),
    (R, '"Efficient Maintenance of Materialized Top-k Views" (ICDE 2003)', "source", {"2003": (2003 if "ICDE 2003" in RELATED else -1, None, "RELATED_WORK.md")}),
    (R, "Incremental Indices\" (SIGIR 2010)", "source", {"2010": (2010 if "SIGIR 2010" in RELATED else -1, None, "RELATED_WORK.md")}),
    (R, "Real-time Web Search\" (SIGIR 2012)", "source", {"2012": (2012 if "SIGIR 2012" in RELATED else -1, None, "RELATED_WORK.md")}),
    (R, "Cormack, Clarke and Büttcher (SIGIR 2009)", "source",
     {"2009": (2009 if 'Cormack, Clarke and Buettcher, "Reciprocal Rank Fusion outperforms Condorcet and individual Rank Learning Methods", SIGIR 2009' in RELATED else -1, None, "RELATED_WORK.md")}),
    (R, "BM25 and Beyond\" (2009)", "source",
     {"2009": (2009 if 'BM25 and Beyond", Foundations and Trends in Information Retrieval, 2009' in RELATED else -1, None, "RELATED_WORK.md")}),

    # docs/RESULTS.md
    (S, "| Every answer keeps only its top 10.", "setting", {"10": (TOP_K, None, "Pipeline.Settings topK")}),
    (S, "A new query costs 2 searches and is stored as a full entry of 5,280 bytes", "rule",
     {"2": (2 if "(2 searches)" in DEC else -1, None, "DECISIONS.md"), "5,280": (5280 if "| Full entry, `R = 10` | 5,280 |" in DEC else -1, None, "D14 size table")}),
    (S, "small entry of 1,760 bytes", "rule", {"1,760": (1760 if "| Small entry | 1,760 |" in DEC else -1, None, "D14 size table")}),
    (S, "vectors of 384 dimensions", "rule", {"384": (384 if MAIN in D14 else -1, None, "main setting of the D14 report")}),
    (S, "at least 30% fewer searches than both usual ways, in at least 4 of 8 traffic settings, with 10,000 and with 100,000 products", "rule",
     {"30": (30 if "30%" in D9_RULES else -1, None, "D9"), "4": (4 if re.search(r"\b4 of (the )?8\b", D9_RULES) else -1, None, "D9"),
      "8": (len(D9_ROWS) // 2, None, "cells per size, D9 report"), "10,000": (min(r["n"] for r in D9_ROWS), None, "D9 report"),
      "100,000": (max(r["n"] for r in D9_ROWS), None, "D9 report")}),
    (S, "in 8 traffic settings and for two catalogue sizes. Repair wins at 0.7 times or less. It gets there once, with 0.69 times at 10,000 products. In 14 of 16 cases it needs more searches than the best simple cache, up to 6.5 times as many.", "measured",
     {"8": (len(D9_ROWS) // 2, None, "cells per size, D9 report"), "0.7": (0.7 if "30%" in D9_RULES else -1, None, "C1 and C2 of D9"),
      "0.69": (next(r["ratio"] for r in D9_ROWS if r["ratio"] <= 0.7) if sum(r["ratio"] <= 0.7 for r in D9_ROWS) == 1 else -1, None, "the one winning cell, D9 report"),
      "10,000": (next(r["n"] for r in D9_ROWS if r["ratio"] <= 0.7), None, "D9 report"),
      "14": (sum(r["ratio"] > 1 for r in D9_ROWS), None, "cells where repair searched more, D9 report"), "16": (len(D9_ROWS), None, "D9 report"),
      "6.5": (max(r["ratio"] for r in D9_ROWS), None, "largest ratio, D9 report")}),
    (S, "An expiry time counts only if at most 1% of its answers are old. Repair had to reach the green zone in 4 of 8 rows", "rule",
     {"1": (1 if "1%" in D9_RULES else -1, None, "D9"), "4": (4 if re.search(r"\b4 of (the )?8\b", D9_RULES) else -1, None, "D9"), "8": (8, None, "cells per size")}),
    (S, "At 100,000 products it is about 4,840 bytes, against 3,440 for the cache that deletes affected answers. With the same memory, about 1,630 queries fit, against 2,300.", "measured",
     {"100,000": (100000 if "Medians over the 40 runs at 100,000 products" in DEC else -1, None, "DECISIONS.md, Result of D9"),
      "4,840": (value(one(r"A repair entry takes ([\d,]+) bytes", DEC)), 10, "DECISIONS.md, Result of D9"),
      "3,440": (value(one(r"delete-affected entry ([\d,]+)\.", DEC)), 10, "DECISIONS.md"),
      "1,630": (value(one(r"So ([\d,]+) queries fit", DEC)), 10, "DECISIONS.md"),
      "2,300": (value(one(r"queries fit, against ([\d,]+)\.", DEC)), 10, "DECISIONS.md")}),
    (S, "Its 80 runs tested two designs", "measured", {"80": (len(glob.glob(os.path.join(ROOT, "runs/m2/d14/*"))), None, "entries in runs/m2/d14")}),
    (S, "It won in 8 of 8 settings for both sizes.", "measured", {"8": (min(wins(MAIN, n, "shrink") for n in (10000, 100000)), None, "D14 report")}),
    (S, "needs at least 30% fewer searches than small entries only, in 4 of 8 settings for one of the sizes. It did in 2 with 10,000 products and in 0 with 100,000.", "measured",
     {"30": (30 if "30%" in decision_section("D14") else -1, None, "D14"), "4": (4, None, "D14 rule"), "8": (8, None, "cells per size"),
      "2": (D14_WINS[(MAIN, 10000)][2], None, "D14 report"), "10,000": (10000, None, "D14 report"),
      "0": (D14_WINS[(MAIN, 100000)][2], None, "D14 report"), "100,000": (100000, None, "D14 report")}),
    (S, "in 8 traffic settings and for two catalogue sizes. They win at 0.7 times or less. That happens in 5 of 8 settings with 10,000 products and in 8 of 8 with 100,000. The best value is 0.21 times. With 10,000 products and 10 changes per 1,000 reads they win in only 1 of 4 settings, and the worst value is 1.3 times.", "measured",
     {"0.7": (0.7, None, "C1 and C2"), "5": (wins(MAIN, 10000, "small"), None, "D14 report"),
      "8": (8 if wins(MAIN, 100000, "small") == len(D14_ROWS) // 2 == 8 else -1, None, "D14 report: 8 cells per size, 8 won at 100,000"), "10,000": (10000, None, "D14 report"), "100,000": (100000, None, "D14 report"),
      "0.21": (min(r["ratio"] for r in D14_ROWS), None, "smallest ratio, D14 report"),
      "10": (10, None, "rate 10 cells"), "1,000": (1000, None, "changes per 1,000 reads"),
      "1": (sum(r["ratio"] <= 0.7 for r in d14_ten_thousand_busy()), None, "D14 report"), "4": (len(d14_ten_thousand_busy()), None, "D14 report"),
      "1.3": (max(r["ratio"] for r in d14_ten_thousand_busy()), None, "largest ratio there, D14 report")}),
    (S, "Settings won, out of 8.", "measured", {"8": (len(D14_ROWS) // 2, None, "cells per size")}),
    (S, "| Small entries only: 10,000 products | 100,000 products | Shrink: 10,000 products | 100,000 products |", "measured",
     {"10,000": (10000, None, "D14 report"), "100,000": (100000, None, "D14 report")}),
    (S, "| **Main memory budget** | **5** | **8** | **8** | **8** |", "measured",
     {"5": (wins(MAIN, 10000, "small"), None, "D14 report"),
      "8": (8 if (wins(MAIN, 100000, "small"), wins(MAIN, 10000, "shrink"), wins(MAIN, 100000, "shrink")) == (8, 8, 8) else -1, None, "D14 report")}),
    (S, "| A third of the memory | 4 | 1 | 4 | 1 |", "measured",
     {"4": (4 if (wins(THIRD, 10000, "small"), wins(THIRD, 10000, "shrink")) == (4, 4) and "7,920,000" in SYS else -1, None, f"{THIRD}, D14 report"),
      "1": (1 if (wins(THIRD, 100000, "small"), wins(THIRD, 100000, "shrink")) == (1, 1) else -1, None, "D14 report")}),
    (S, "| A tenth of the memory | 1 | 0 | 1 | 0 |", "measured",
     {"1": (1 if (wins(TENTH, 10000, "small"), wins(TENTH, 10000, "shrink")) == (1, 1) else -1, None, f"{TENTH}, D14 report"),
      "0": (0 if (wins(TENTH, 100000, "small"), wins(TENTH, 100000, "shrink")) == (0, 0) else -1, None, "D14 report")}),
    (S, "| 8 instead of 16 bytes per list entry | 3 | 7 | 8 | 8 |", "measured",
     {"16": (16 if "list entry 16" in DEC else -1, None, "memory model, DECISIONS.md"),
      "3": (wins(BYTES8, 10000, "small"), None, "D14 report"), "7": (wins(BYTES8, 100000, "small"), None, "D14 report"),
      "8": (8 if (wins(BYTES8, 10000, "shrink"), wins(BYTES8, 100000, "shrink")) == (8, 8) else -1, None, "D14 report and the 8-byte setting")}),
    (S, "| Vectors of 64 instead of 384 dimensions | 3 | 7 | 8 | 8 |", "measured",
     {"64": (64 if DIM64 in D14 else -1, None, "D14 report"), "384": (384 if MAIN in D14 else -1, None, "D14 report"),
      "3": (wins(DIM64, 10000, "small"), None, "D14 report"), "7": (wins(DIM64, 100000, "small"), None, "D14 report"),
      "8": (8 if (wins(DIM64, 10000, "shrink"), wins(DIM64, 100000, "shrink")) == (8, 8) else -1, None, "D14 report")}),
    (S, "at most 5% of the queries may get another top 10", "rule",
     {"5": (5 if "5%" in decision_section("D16") else -1, None, "D16"), "10": (TOP_K, None, "topK")}),
    (S, "| 100,000 products | 10,000 changes, the longest that was measured (median of 5 seeds; worst seed 5,000) |", "measured",
     {"100,000": (100000, None, "drift-esci"),
      "10,000": (10000 if {DRIFT_CELLS[k][0] for k in DRIFT_CELLS if k[0] == 100000} == {10000} and max(MEASURED_EPOCHS) == 10000 else -1, None, "median epoch of every 100,000 cell, and the longest measured"),
      "5": (len(re.findall(r"per seed \[(\d+), (\d+), (\d+), (\d+), (\d+)\]", DRIFT)) and 5, None, "seeds per cell in drift-esci"),
      "5,000": (min(DRIFT_CELLS[k][1] for k in DRIFT_CELLS if k[0] == 100000), None, "worst seed, drift-esci")}),
    (S, "| 10,000 products | only 200 to 500 changes |", "measured",
     {"10,000": (10000, None, "drift-esci"), "200": (min(DRIFT_CELLS[k][0] for k in DRIFT_CELLS if k[0] == 10000), None, "smallest median, drift-esci"),
      "500": (max(DRIFT_CELLS[k][0] for k in DRIFT_CELLS if k[0] == 10000), None, "largest median, drift-esci")}),
    (S, "- **10,000 products:** if every new epoch has to fill the whole cache again, small entries only win 3 of 8 settings, and 4 are needed.", "measured",
     {"10,000": (10000 if "With 10,000 products and epochs of 200 changes" in DEC else -1, None, "D16"), "3": (3 if "win 3 of 8 cells in the worst case" in DEC else -1, None, "D16, from simulator/needed_epoch_length.py"),
      "8": (8, None, "cells"), "4": (4, None, "D14 rule")}),
    (S, "- **100,000 products:** the same worst case with epochs of 10,000 changes leaves 7 of 8 settings.", "measured",
     {"100,000": (100000, None, "D16"), "10,000": (10000, None, "D16 default epoch"),
      "7": (7 if "With 100,000 products and 10,000 changes they win 7 of 8" in DEC else -1, None, "D16"), "8": (8, None, "cells")}),
    (S, "only in the order of the top 10. After 10,000 changes, at most 5.4% of the queries had another product in it.", "measured",
     {"10": (TOP_K, None, "topK"), "10,000": (max(MEASURED_EPOCHS), None, "drift-esci"), "5.4": (max(OTHER_AT_10000), None, "largest share with other products, drift-esci")}),
    (S, "100,000 ESCI products and their 5,000 queries", "measured",
     {"100,000": ({r[0]["products"] for r in ROWS}.pop(), None, "results.jsonl"), "5,000": ({r[0]["queries"] for r in ROWS}.pop(), None, "results.jsonl")}),
    (S, "fixed before the 40 runs. Small entries only met both conditions in **8 of the 8 settings**.", "measured",
     {"40": (RUNS, None, "runs/m6/savings"), "8": (WINS if WINS == len(CELLS) else -1, None, "savings-decision.txt")}),
    (S, "List-searches per 1,000 requests, medians of 5 seeds.", "measured", {"1,000": (1000, None, "per 1,000 requests, savings-decision.txt"), "5": (5, None, seeds_label())}),
    (S, "small entries only needs 96% to 98% fewer list-searches", "measured",
     {"96": (min(REDUCTION), 0.5, "savings-decision.txt"), "98": (max(REDUCTION), 0.5, "savings-decision.txt")}),
    (S, "about twice as many entries fit in the same budget (about 4,500 against 2,300). This is the effect described by Bai and Junqueira (SIGIR 2012)", "measured",
     {"4,500": (statistics.median(END_ENTRIES["small-only"]), 100, "median of the 8 cells' end entries, small-only"),
      "2,300": (statistics.median(END_ENTRIES["delete-affected"]), 100, "median of the 8 cells' end entries, delete-affected"),
      "2012": (2012 if "SIGIR 2012" in RELATED else -1, None, "RELATED_WORK.md")}),
    (S, "In the 4 settings with 1 change per 1,000 requests, the best TTL is the longest value tried (100,000 requests). A longer TTL might search less; the 16 values were fixed before the first simulation and were not extended.", "measured",
     {"4": (len(short_cells(1)), None, "rate 1 cells"), "1": (1, None, "rate 1"), "1,000": (1000, None, "per 1,000 requests"),
      "100,000": (max(TTL_SWEEP) if every(short_cells(1), lambda c: c["ttl_value"] == max(TTL_SWEEP)) else -1, None, "best TTL of every rate 1 cell is the longest of the sweep"),
      "16": (len(TTL_SWEEP), None, "TTL values in savings-decision.txt")}),
    (S, "Of these, the two with α 0.9 have the smallest margins against TTL, 0.62 and 0.63 of its searches, where at most 0.70 is allowed; the two with α 1.2 are at 0.46 and 0.49.", "measured",
     {"0.9": (0.9, None, "α of the cells"), "1.2": (1.2, None, "α of the cells"),
      "0.62": (min(margin(1, "0.9")), None, "small/TTL, rate 1, α 0.9"), "0.63": (max(margin(1, "0.9")), None, "small/TTL, rate 1, α 0.9"),
      "0.46": (min(margin(1, "1.2")), None, "small/TTL, rate 1, α 1.2"), "0.49": (max(margin(1, "1.2")), None, "small/TTL, rate 1, α 1.2"),
      "0.70": (0.70 if "0.70" in D19 and max(c["small"] / c["ttl"] for c in CELLS) == max(margin(1, "0.9")) else -1, None,
               "D19 limit; and the α 0.9, rate 1 cells have the largest small/TTL of all 8")}),
    (S, "Of the reads, 59% (α 0.9) and 65% (α 1.2) are of queries whose filtered list has fewer than 100 matches.", "measured",
     {"59": (statistics.median(SHORT_READS[:4]), None, "short reads, α 0.9 cells"), "0.9": (0.9, None, "α of the cells"),
      "65": (statistics.median(SHORT_READS[4:]), None, "short reads, α 1.2 cells"), "1.2": (1.2, None, "α of the cells"),
      "100": (DEPTH_L, None, "L, Pipeline.Settings depthL")}),
    (S, "(Intel Core i7-1360P, Windows 11, JDK 25, 1 GB heap)", "measured",
     {"11": (11 if "Windows 11" in SYS else -1, None, "system-summary.txt"), "25": (25 if "Java 25." in SYS else -1, None, "system-summary.txt"),
      "1": (1 if "heap 1024 MB" in SYS else -1, None, "heap 1024 MB, system-summary.txt")}),
    (S, "the index on disk, 100,000 products.", "measured", {"100,000": (100000 if "(100,000 products)" in SYS else -1, None, "system-summary.txt")}),
    (S, "| An answer from the cache | median 0.28 ms, p99 1.0 ms (with the vector module: 0.36 ms, 0.87 ms) |", "measured",
     {"0.28": (timing(NO_VECTOR, "hit", "median") / 1000, None, "hit median, µs to ms"), "1.0": (timing(NO_VECTOR, "hit", "p99") / 1000, None, "hit p99"),
      "0.36": (timing(WITH_VECTOR, "hit", "median") / 1000, None, "hit median, vector module"), "0.87": (timing(WITH_VECTOR, "hit", "p99") / 1000, None, "hit p99, vector module")}),
    (S, "| An answer that searches | median 8.3 ms, p99 146 ms (with the vector module: 8.4 ms, 70 ms) |", "measured",
     {"8.3": (timing(NO_VECTOR, "miss", "median") / 1000, None, "miss median"), "146": (timing(NO_VECTOR, "miss", "p99") / 1000, None, "miss p99"),
      "8.4": (timing(WITH_VECTOR, "miss", "median") / 1000, None, "miss median, vector module"), "70": (timing(WITH_VECTOR, "miss", "p99") / 1000, None, "miss p99, vector module")}),
    (S, "| Answers per second, cache hits only, 1 and 8 readers | 4,504 and 24,363 without changes; 939 and 13,030 with 10 changes per second |", "measured",
     {"1": (1, None, "readers"), "8": (8, None, "readers"),
      "4,504": (lock("none", "hits-only", 1, "searches"), None, "lock table"), "24,363": (lock("none", "hits-only", 8, "searches"), None, "lock table"),
      "939": (lock("10/s", "hits-only", 1, "searches"), None, "lock table"), "13,030": (lock("10/s", "hits-only", 8, "searches"), None, "lock table"),
      "10": (10 if "10/s" in SYS else -1, None, "changes 10/s")}),
    (S, "| Answers per second, normal traffic from an empty cache, 1 to 8 readers | 123 to 138:", "measured",
     {"1": (1, None, "readers"), "8": (8, None, "readers"),
      "123": (min(lock("none", "normal", n, "searches") for n in (1, 2, 4, 8)), None, "lock table"),
      "138": (max(lock("none", "normal", n, "searches") for n in (1, 2, 4, 8)), None, "lock table")}),
    (S, "| small entries 2,490 bytes (1,742); delete affected 6,700 bytes (3,459) |", "measured",
     {"2,490": (measured_bytes("small-only"), 10, "median of 3 repeats"), "1,742": (counted_bytes("small-only"), None, "counted"),
      "6,700": (measured_bytes("delete-affected"), 10, "median of 3 repeats"), "3,459": (counted_bytes("delete-affected"), None, "counted")}),
    (S, "| 46 ms on average, 96% of it for opening a fresh index reader after every change |", "measured",
     {"46": (ALL_THREE_MEAN / 1000, None, "all three, mean"), "96": (100 * REFRESH_MEAN / ALL_THREE_MEAN, None, "reader refresh mean / all three mean")}),
    (S, "About 130 searches per second with 1, 2, 4 or 8 readers", "measured",
     {"130": (130 if every([lock("none", "normal", n, "searches") for n in (1, 2, 4, 8)], lambda v: abs(v - 130) <= 10) else -1, None, "within 10 of 130"),
      "1": (1, None, "readers"), "2": (2, None, "readers"), "4": (4, None, "readers"), "8": (8, None, "readers")}),
    (S, "With 8 readers of normal traffic, only about 200 of 300 changes were applied in 30 s.", "measured",
     {"8": (8, None, "readers"), "200": (statistics.median(x[1] for x in lock("10/s", "normal", 8, "repeats")), 10, "applied, median of 3 repeats"),
      "300": (statistics.median(x[0] for x in lock("10/s", "normal", 8, "repeats")), 5, "written, median of 3 repeats"),
      "30": (30 if "repeats of 30 s" in SYS else -1, None, "system-summary.txt")}),
    (S, "small entries 2,490 against 1,742, delete affected 6,700 against 3,459.", "measured",
     {"2,490": (measured_bytes("small-only"), 10, "median of 3 repeats"), "1,742": (counted_bytes("small-only"), None, "counted"),
      "6,700": (measured_bytes("delete-affected"), 10, "median of 3 repeats"), "3,459": (counted_bytes("delete-affected"), None, "counted")}),
    (S, ", section 12, and", "label", {"12": (12 if "### 12. Results of sections 3 to 6" in D19 else -1, None, "D19 section 12, the results of sections 3 to 6")}),
    (S, "With 10,000 products and 10 changes per 1,000 reads, it won only 1 of 4 settings.", "measured",
     {"10,000": (10000, None, "D14 report"), "10": (10, None, "rate 10"), "1,000": (1000, None, "per 1,000 reads"),
      "1": (sum(r["ratio"] <= 0.7 for r in d14_ten_thousand_busy()), None, "D14 report"), "4": (len(d14_ten_thousand_busy()), None, "D14 report")}),
    (S, "With a third of the memory it won 4 of 8 settings at 10,000 products and 1 of 8 at 100,000. With a tenth, 1 of 8 and 0 of 8.", "measured",
     {"4": (wins(THIRD, 10000, "small"), None, "D14 report"), "8": (8, None, "cells"), "10,000": (10000, None, "D14 report"), "100,000": (100000, None, "D14 report"),
      "1": (1 if (wins(THIRD, 100000, "small"), wins(TENTH, 10000, "small")) == (1, 1) else -1, None, "D14 report"),
      "0": (wins(TENTH, 100000, "small"), None, "D14 report")}),
    (S, "With 64 dimensions it won only 3 of 8 settings at 10,000 products", "measured",
     {"64": (64, None, "D14 report"), "3": (wins(DIM64, 10000, "small"), None, "D14 report"), "8": (8, None, "cells"), "10,000": (10000, None, "D14 report")}),
    (S, "most filtered lists are shorter than 100 products.", "setting", {"100": (DEPTH_L, None, "L")}),
    (S, "On real products, 25% to 53% of the list-searches", "measured",
     {"25": (min(SHORT_SEARCHES), None, "smallest share, savings-decision.txt"), "53": (max(SHORT_SEARCHES), None, "largest share")}),
    (S, "1. A search misses the cache and searches the index before change 42.", "label", {"1": (1, None, "step"), "42": (42, None, "an example change")}),
    (S, "2. Change 42 reaches the index and the cache.", "label", {"2": (2, None, "step"), "42": (42, None, "the example change")}),
    (S, "3. The search stores its answer, which is from before change 42.", "label", {"3": (3, None, "step"), "42": (42, None, "the example change")}),
    (S, "With the lock, change 42 waits", "label", {"42": (42, None, "the example change")}),
    (S, "adds `1/(60 + rank)` from each", "setting", {"1": (1, None, "RRF numerator"), "60": (RRF_K, None, "Pipeline.Settings rrfConstant")}),
    (S, "It runs on 100,000 real ESCI products", "measured", {"100,000": (100000 if "(100,000 products)" in SYS else -1, None, "system-summary.txt")}),
    (S, "the hand-written catalogue of 24 products", "setting", {"24": (SMALL_PRODUCTS, None, "small-catalogue.tsv")}),
    (S, "**Only the 5,000 ESCI queries can be searched.**", "setting", {"5,000": (QUERIES, None, "prepare_esci.py")}),
    (S, "The server listens on 127.0.0.1,", "setting", {"127.0": (127.0 if '"listen_addresses", "127.0.0.1"' in SERVER_MAIN else -1, None, "server Main")}),
    (S, "a TTL cache (10,000 requests)", "setting", {"10,000": (TTL, None, "TtlPanel.TTL")}),
    (S, "whose new price, 45 dollars,", "demo", {"45": (45, None, "price set by hand in the demo, shown in docs/assets/rank-lab-ttl.png")}),
]


# The D19 table of docs/RESULTS.md, one row per cell, compared cell by cell with savings-decision.txt.
for c in CELLS:
    change = "1 change" if c["rate"] == 1 else "10 changes"
    rows = [l for l in text(S).split("\n") if l.startswith(f"| α {c['alpha']}, {change}") and f", {c['mix']} |" in l]
    if len(rows) != 1:
        CLAIMS.append((S, f"| α {c['alpha']}, {change} ... {c['mix']} |", "measured", {}))
        continue
    cells = [x.strip().strip("*") for x in rows[0].strip("|").split("|")]
    checks = {c["alpha"]: (float(c["alpha"]), None, "α of the cell"), change.split()[0]: (c["rate"], None, "changes per 1,000 requests"),
              cells[1]: (c["none"], None, "no cache"), cells[2]: (c["ttl"], None, f"best TTL, ttl-{c['ttl_value']}"),
              cells[3]: (c["da"], None, "delete-affected"), cells[4]: (c["small"], None, "small-only")}
    if "1,000" in rows[0]:
        checks["1,000"] = (1000, None, "per 1,000 requests")
    CLAIMS.append((S, rows[0], "measured", checks))


# ---------------------------------------------------------------- run

def main():
    sys.stdout.reconfigure(encoding="utf-8")
    failures, outside = [], []
    covered = {R: set(), S: set()}
    docs = {d: strip_targets(text(d)) for d in covered}
    for doc, snippet, kind, checks in CLAIMS:
        body = docs[doc]
        count = body.count(snippet)
        if count != 1:
            failures.append(f"{doc}: the text {snippet!r} occurs {count} times, not once")
            continue
        start = body.index(snippet)
        line = body.count("\n", 0, start) + 1
        for m in NUMBER.finditer(snippet):
            written = m.group(0)
            covered[doc].add(start + m.start())
            if written not in checks:
                failures.append(f"{doc}:{line}: {written} in {snippet!r} has no check")
                continue
            actual, step, where = checks[written]
            ok = near(written, actual, step)
            shown = f"{actual:.4f}".rstrip("0").rstrip(".") if isinstance(actual, float) else str(actual)
            status = "ok  " if ok else "FAIL"
            if kind == "demo":
                outside.append(f"{doc}:{line}: {written} ({where})")
            print(f"{status} {kind:8} {doc}:{line}: {written:>8}  source {shown:>12}  {where}")
            if not ok:
                failures.append(f"{doc}:{line}: {written} differs from its source {shown} ({where})")
        for written in checks:
            if not re.search(rf"(?<![\w\-/.]){re.escape(written)}(?![\w])", snippet):
                failures.append(f"{doc}:{line}: check for {written} has no such number in {snippet!r}")
    unchecked = []
    for doc, body in docs.items():
        for m in NUMBER.finditer(body):
            if m.start() not in covered[doc]:
                line = body.count("\n", 0, m.start()) + 1
                unchecked.append(f"{doc}:{line}: {m.group(0)}  in: {body.split(chr(10))[line - 1].strip()[:90]}")
    total = sum(len(v) for v in covered.values()) + len(unchecked)
    print()
    print(f"numbers in the two documents: {total}; covered by a claim: {total - len(unchecked)}; unchecked: {len(unchecked)}")
    for u in unchecked:
        print("UNCHECKED", u)
    for o in outside:
        print("DEMO     ", o)
    for f in failures:
        print("PROBLEM  ", f)
    print("RESULT:", "all numbers match their sources" if not failures and not unchecked else f"{len(failures)} problems, {len(unchecked)} unchecked")
    return 1 if failures or unchecked else 0


if __name__ == "__main__":
    sys.exit(main())

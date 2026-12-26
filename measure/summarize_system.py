"""Summary of the timed measurements of D19, sections 3 to 6, from the saved files only.

Usage: python measure/summarize_system.py runs/m6/system > runs/m6/system-summary.txt
Lock runs: the median of the 3 repeats of each setting, as D19 section 4 says.
"""
import collections
import json
import statistics
import sys
from pathlib import Path


def rows(path):
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("{"):
            out.append(json.loads(line))
    return out


def header(path):
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("# {"):
            run = json.loads(line[2:line.rindex("}") + 1])
            extra = line[line.rindex("}") + 1:].strip()
            return f"commit {run['commit']}, Java {run['java']}, {run['os']}, {run['cpus']} logical processors, heap {run['maxHeapMb']} MB, {extra}, {run['wallSeconds']:.0f} s"
    raise SystemExit(f"{path}: no run line")


def main():
    d = Path(sys.argv[1])
    print("M6, D19 sections 3 to 6. Real ESCI products and queries (100,000 products); simulated prices, popularity, traffic and changes.")
    print("Computer: 13th Gen Intel Core i7-1360P (performance and efficiency cores), 16 logical processors, 15.6 GB, SSD, Windows 11.")
    print("All times in microseconds. Percentiles are nearest-rank over every measured value.")
    print()
    for name, title in (("speed", "without the vector module (as the Rank Lab runs)"),
                        ("speed-vector", "with --add-modules jdk.incubator.vector")):
        p = d / f"{name}.txt"
        print(f"Section 3, speed of one search, {title}")
        print(f"  {header(p)}")
        for r in rows(p):
            if r["part"] == "setup":
                print(f"  first load {r['firstLoadSeconds']} s, pipeline start {r['pipelineStartSeconds']} s, "
                      f"{r['warmupReads']} warm-up reads, {r['measuredReads']} measured")
            else:
                print(f"  {r['kind']:5} {r['count']:6} answers: median {r['p50Micros']:9.1f}, p95 {r['p95Micros']:9.1f}, "
                      f"p99 {r['p99Micros']:9.1f}, mean {r['meanMicros']:9.1f}")
        print()
    p = d / "lock.txt"
    print("Section 4, the cache lock: medians of 3 repeats of 30 s after 20 s of warm-up; each run starts with an empty cache")
    print(f"  {header(p)}")
    groups = collections.defaultdict(list)
    for r in rows(p):
        if r["part"] == "lock":
            groups[(r["changes"], r["traffic"], r["threads"])].append(r)
    print("  changes  traffic    readers  searches/s  hits/s   median    p99  changes written/applied in 30 s, waiting at the end (each repeat)")
    for (changes, traffic, threads), rs in groups.items():
        if len(rs) != 3:
            raise SystemExit(f"{changes} {traffic} {threads}: {len(rs)} repeats, not 3")
        med = lambda f: statistics.median(x[f] for x in rs)
        cw = " ".join(f"{x['changesWritten']}/{x['changesApplied']}/{x['lagAtEnd']}" for x in rs)
        print(f"  {'10/s' if changes else 'none':7}  {traffic:9}  {threads:7}  {med('searchesPerSecond'):10.0f}  {med('hitsPerSecond'):6.0f}  "
              f"{med('p50Micros'):7.0f}  {med('p99Micros'):6.0f}  {cw}")
    print()
    p = d / "memory.txt"
    print("Section 5, bytes per cache entry: main budget 7,920,000 counted bytes; counted = the D14 model (384 dimensions, 16 bytes per list entry)")
    print(f"  {header(p)}")
    for r in rows(p):
        print(f"  {r['strategy']:15} repeat {r['repeat']}: {r['entries']} entries, counted {r['countedPerEntry']:.1f} per entry, "
              f"measured {r['measuredPerEntry']:.1f} per entry (measured / counted {r['measuredPerEntry'] / r['countedPerEntry']:.2f})")
    print()
    p = d / "refresh.txt"
    print("Section 6, time per change with a reader refresh after every change (the steps of Pipeline.applyOne, timed apart)")
    print(f"  {header(p)}")
    for r in rows(p):
        if "step" in r:
            print(f"  {r['step']:30} {r['count']:5}: median {r['p50Micros']:9.1f}, p95 {r['p95Micros']:9.1f}, "
                  f"p99 {r['p99Micros']:9.1f}, mean {r['meanMicros']:9.1f}")
        else:
            print(f"  {r['changes']} changes ({r['mix']}), cached answers {r['cachedAtStart']} at the start, {r['cachedAtEnd']} at the end")


if __name__ == "__main__":
    main()

"""How many product changes must a statistics epoch last, so that small entries only still win? (D16, decision B)

Usage (from the repository root): python simulator/needed_epoch_length.py
Only arithmetic on the saved report of D14; nothing is simulated or measured here. It assumes the worst: after every new
epoch, all 5,000 queries are searched again (2 list-searches each), and no other strategy pays for epochs.
"""
import math
import re
from fractions import Fraction

REPORT = "runs/m2/d14-report/decision.md"
QUERIES, READS = 5_000, 200_000


def main():
    with open(REPORT, encoding="utf-8") as f:
        table = f.read().split("## Main budget, 384 dimensions")[1].split("\n## ")[0]
    needed = {}
    for line in table.splitlines():
        if not line.startswith("| n="):
            continue
        c = [x.strip() for x in line.strip("|").split("|")]
        products = int(re.search(r"n=(\d+)", c[0])[1])
        changes = int(re.search(r"rate=(\d+)", c[0])[1]) * READS // 1000
        best_ttl, delete_affected, small_only, wins = int(c[2]), int(c[3]), int(c[9]), c[12] == "yes"
        spare = Fraction(7, 10) * min(best_ttl, delete_affected) - small_only  # C1 and C2 of D9
        assert wins == (spare >= 0), c
        if wins:
            needed.setdefault(products, []).append((math.ceil(2 * QUERIES * changes / spare), c[0]))
    for products, cells in needed.items():
        cells.sort()
        print(f"{products:,} products: small entries only win {len(cells)} of 8 cells with one epoch")
        for length, cell in cells:
            print(f"  still wins {cell} if an epoch lasts at least {length:,} changes")
        print(f"  4 of 8 cells need at least {cells[3][0]:,} changes")


if __name__ == "__main__":
    main()

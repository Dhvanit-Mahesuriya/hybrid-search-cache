# M2 Stage A review fixes — 2026-12-22

All data is **simulated**. Stage B has not started: no decision run exists, and no comparison was made.

Code commit for everything below: `cbf6f06`. Tests: runs/m2/review-tests.txt (93 passed, 0 failed).

## 1. Speed
- **(a) TTL and clear-all once per cell.** They run under the smallest budget, and the row stands for all budgets. They stop the run if they ever evict.
- **(b) Kept backend lists are dropped only when a change can alter them.** The rule is the one you gave (D13).
- **(c) Every 100th read**, both kept lists are compared with a full search; a difference stops the run.
  - Tests: a deliberately stale kept list is caught, and the drop rules are hand-checked.
  - Planted memo bugs (2 of the 21 below) are caught.
- **(d) Counts unchanged.** The 4 saved trial cells were rerun (runs/m2/trial-v2).
  - For all 58 old rows of each cell, 7 counts were compared: reads, stale, hits, searches, changes, end entries, end bytes. That is 406 fields per cell, with 0 differences.

| Trial cell (22,000 requests) | Full searches before → after | Wall time before → after |
|---|---|---|
| 10k, rate 1 | 24,524 → 8,218 | 51.6 s → 18.6 s |
| 10k, rate 10 | 34,372 → 11,682 | 70.2 s → 24.1 s |
| 10k, rate 100 | 41,278 → 19,907 | 144.1 s → 59.1 s |
| 100k, rate 10 | 34,372 → 8,299 | 330.4 s → 56.5 s |

## 2. Tests
- **(a) Independent reference.** `RefSimulation` (test code) was written independently, from D9 and D13 only, without reading the strategy classes. `ReferenceComparisonTest` compares reads, stale, hits, searches, changes, end entries and end bytes for every strategy row.
  - Configurations: 3 mixes × 2 budgets × R ∈ {0, 5, 50}.
  - All 9 configurations match.
  - R = 0 triggers 37–116 refills per configuration, and the small budget evicts.
  - The first comparison found a mismatch: D13 said a list that "held every match" is invalidated by any new match. For a list of exactly L matches that contradicts D9. The code followed D9, so I corrected the D13 wording (marked in the file) and the reference author applied the corrected sentence.
  - The comparison also showed D13 was silent on warm-up with W = 0; that is now stated.
- **(b) New tests.**
  - `WorkloadTest` measures the D9 settings from generated data: query lengths, filter shares, price bands, text length, prices, categories, vector noise, price-change steps, change mix with literal D9 shares, delete and update targets, change rate, and Zipf popularity.
  - `Bm25ScoringTest` checks one score worked out by hand.
- **(c) Planted bugs.** `simulator/mutations.py` plants each bug alone and runs the full simulator suite. **All 21 are caught** (runs/m2/mutations.txt).
  - The 11 from your list. The wrong change mix is tested two ways: a wrong constant and wrong thresholds.
  - My 5 from Stage A.
  - 4 new: the memo rules (2) and delete-affected on lists of exactly L matches (2).

## 3. Decision program
- `Decision.java` implements the third clarification of D9 (dated; it says the trial runs existed and that no threshold changes). The `decide --runs <dir>` command writes `decision.md`.
- `DecisionTest` uses made-up results and covers:
  - go (8/8 and 4/4); discuss (8/3 and 1/8); no-go (0/0, 8/0, and the 0-and-2 case);
  - the 30% and 1% limits exactly, and one past each;
  - medians, not means; no cache as the baseline when no TTL qualifies;
  - a missing, duplicated, mixed-version, uncommitted or short run;
  - an exact strategy returning a stale result; runs of other cells being ignored.
- I added two no-verdict conditions you did not list, both stated in D9: a run with other settings than D9, and an exact strategy returning a stale result. The student approved keeping both (2026-12-22).

## 4. Reporting
- **(a) Searches by cause.** Each row now has `searches_noCache`, `searches_first`, `searches_evicted`, `searches_expired`, `searches_cleared`, `searches_invalidated` and `searches_refill`. Tests check that they add up to `listSearches`.
- **(b) Repair re-measures only changed entries.** `RepairingCache.apply` now returns the entries whose lists changed, with a new core test.

## 5. Stage B plan and new estimate
- **Commands.**
  - `batch --plan decision --out runs/m2/decision` runs the 80 decision runs (8 cells × 2 sizes × 5 seeds, all three budgets) in one JVM, one after another.
  - Each run is written to a temporary folder and renamed when complete. A rerun of the same command skips finished runs, so an interrupted batch resumes.
  - `--shard 0/2` and `--shard 1/2` split the runs across two processes.
  - The batch refuses to start from an uncommitted version.
  - Stress tests come later.
- **Timed full-length runs** (α = 0.6, rate 10, BALANCED, seed 1; 20,000 + 200,000 requests; three budgets; one process; `-Xmx1200m`; runs/m2/timing-full):

| Products | Wall time | Full searches | Strategy CPU |
|---|---|---|---|
| 100,000 | 379.3 s | 28,974 (+ 4,115 check) | 206 s |
| 10,000 | 266.9 s | — | — |

- **Estimate for the 80 decision runs, one process:** 40 × 379 s + 40 × 267 s ≈ 25,800 s ≈ **7.2 hours**.
  - This should be an upper bound. α = 0.6 repeats fewer queries than the decision cells (α = 0.9 and 1.2), and rate 10 has more changes than rate 1.
  - It rests on one run per size on a busy laptop.
  - With two processes (only if at least 4 GB of memory is free), about 3.6 hours, with noisier CPU times.
- **Strategy CPU is now the larger part.** The O(entries) change matching of delete-affected and repair takes most of it at both sizes. That cost is the matcher's real cost, which the study reports, so I did not change it.

## 6. Crash logs
- No remote exists, so nothing had been pushed.
- I rewrote the two commits that contained `hs_err_pid*.log` and `replay_pid*.log` (`git filter-branch` on `288a3cc..HEAD`), deleted the backup refs, expired the reflog and pruned.
- No commit contains them now, and `git fsck --unreachable` finds nothing.
- New hashes: `46bda73` (Stage A report) and `1699ac2` (ignore crash logs). The commits before them are unchanged.
- The 5 log files are still on disk, untracked and ignored. I did not delete them.

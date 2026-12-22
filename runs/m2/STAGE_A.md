# M2 Stage A report — 2026-12-22

All data here is **simulated** (D9 workload). No strategy comparison was made. The trial runs only show that the code works; they support no conclusion, and no D9 rule was changed.

Commits: `145322a` (simulator), `288a3cc` (backend speed-ups, deterministic BM25), plus the commit holding this report.

## What exists
- `simulator` module: workload generator (D9), exact backend (BM25 text with frozen statistics, cosine vectors), five strategies (no cache, TTL × 16 values, clear-all, delete-affected, repair with lazy refill), logical-byte memory model, LRU budgets, lockstep runner, JSON output. Measurement choices: DECISIONS.md D13.
- CLI: `stats` (tie rate, overlap), `cell` (one run), `bench` (backend timing).

## Tests (runs/m2/stageA-tests.txt: 59 passed, 0 failed)
- `SimBackendTest`: every search equals the brute-force oracle through about 3,000 events per change mix, including memo reuse and growing limits. Also: the primitive rank check equals `RANK_ORDER`.
- `NeverStaleTest`: no cache, clear-all, delete-affected and repair return 0 stale results in 5,000 measured reads per mix, under a 40-entry budget (eviction) and 5% changes. TTL shows stale results (the counter works). No strategy exceeds its budget.
- `HandCheckedTest`: stale rate, hits and searches on a scripted 4-read case; delete-affected per-list invalidation; memory bytes by hand; LRU order; histogram bound.
- Mutation check: 5 injected bugs (delete-affected ignores a moved product; wrong L-th comparison; repair skips changes; clear-all does not clear; LRU evicts the wrong key). Each made at least one test fail. Sources restored.

## Tie rate and top-100 overlap (runs/m2/stats/stats.jsonl, seed 1, starting catalogue, D = 150)
| | 10,000 products | 100,000 products |
|---|---|---|
| Text tie rate (adjacent pairs with equal score) | 0.487 | 0.527 |
| Vector tie rate | 0.000 | 0.000 |
| Text lists with ≤ D matches (exhausted at build) | 63.5% | 30.5% |
| Vector lists exhausted at build | 7.4% | 0.0% |
| Text lists with < L = 100 matches | 55.8% | 24.0% |
| Top-100 overlap, mean | 0.124 | 0.098 |
| Top-100 overlap, median | 0.08 | 0.04 |
| Top-100 overlap, p10 / p90 | 0.00 / 0.31 | 0.00 / 0.29 |

## Runtime
Small runs: 2,000 warm-up + 20,000 measured requests, α = 0.9, BALANCED, seed 1, all three budgets (58 strategy rows).

| Run | Before speed-ups (runs/m2/timing) | After (runs/m2/timing-parallel) |
|---|---|---|
| 10k, rate 1 | — | 51.6 s |
| 10k, rate 10 | 62.5 s | 70.2 s (other JVMs running) |
| 10k, rate 100 | 114.2 s | 144.1 s (other JVMs running) |
| 100k, rate 10 | 539.1 s | 330.4 s |

Backend alone at 100k (bench, java directly): text 10.7 → about 6.9 ms per search, vector 41.5 → about 8 ms. Readings vary by ±20% between runs on this machine.

**Full-run estimate (sequential, 10 × the small run):**
- 10k, 27 cells × 5 seeds: about 33 h.
- 100k, 8 cells × 5 seeds: about 37 h (rate 1 assumed equal to rate 10).
- Total: about 70 h. This is over the 3-hour limit.

Assumptions: only α = 0.9 and BALANCED were timed; time scales linearly with requests.

## Verification that the speed-ups change no result
- Brute force: `SimBackendTest` (above).
- Same cells, before and after: all 24 non-timing fields of all 58 rows identical in 3 cells (10k r10, 10k r100, 100k r10). The runs used separate JVMs, so this also checks run-to-run determinism.

## Proposed further speed-ups (not applied, need approval)
1. **Run TTL and clear-all once, not once per budget.** Their largest possible size is 5,000 queries × 144 bytes = 720,000 bytes, below the smallest budget (2,640,000). So they never evict, and their results are the same under every budget. In the trial runs they peaked at 549,504 and 62,832 bytes. Saves 34 of 58 strategy instances. Estimate after this: about 59 h sequential. A runtime check would assert 0 evictions.
2. **Several processes in parallel.** Each seed and cell is independent and deterministic. Counts and stale rates do not change; CPU times get noisier. **Blocked by memory now:** 1.2 GB free commit, C: nearly full so the page file cannot grow. A 6-process attempt lost 2 JVMs. With 4 processes, about 15 h; this needs about 4 GB free.
3. **Batch vector scans per epoch.** Score all queries read between two changes in one pass over the vectors. Each sum stays in the same order, so scores stay bitwise identical. Gain unknown (memory-bound); would be measured and checked like the others.

Even with 1–3, the full run is many hours. Running the 8 realistic cells at both sizes first gives the decision data earliest: about 5 h at 10k plus about 33 h at 100k, sequential.

## Trial-run checks (mechanics only)
In all 7 timing runs: 0 stale results for no cache, clear-all, delete-affected and repair; TTL rows with stale results at 24–36 of 48; no strategy over budget.

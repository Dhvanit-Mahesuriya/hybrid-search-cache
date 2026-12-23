# Decisions

Each entry gives the choice, the alternatives, and the reason. Dates are when the decision was made.

## D1. Java 25 (LTS) and Gradle 9.9.4 wrapper — 2026-12-22
- Alternatives: the installed Java 23 (not LTS, out of support); Maven.
- Reason: the brief asks for the current LTS. Approved by the student in M0.

## D2. JUnit 6.1.3 with seeded random tests; no jqwik — 2026-12-22 (revised the same day)
- First version: JUnit 5.14.4, because jqwik 1.10.2 needs JUnit Platform 1.14.
- Revised after the M1 review: jqwik prints a notice addressed to AI agents asking them not to use it. We respect that and removed jqwik and its property test.
- With jqwik gone, nothing holds the project on JUnit 5, so it now uses JUnit 6.1.3 (the latest stable release).
- What we lose: automatic shrinking of a failing case. We keep the seeded random tests (`RandomOpsTest`, `LargeRandomOpsTest`, `AdversarialTest`). Each failure prints its seed, and the case is kept as a regression test.

## D3. The repair technique is known; we apply and evaluate it — 2026-12-22
- Keeping spare entries below the top `k` and querying the base data again ("refill") only when the view drops below `k` comes from Yi, Yu, Yang, Xia and Chen, "Efficient Maintenance of Materialized Top-k Views", ICDE 2003. Baikousi and Vassiliadis (Distributed and Parallel Databases 27, 2010) extend it to high deletion rates and to many views.
- This project applies that technique to cached RRF results, with per-query filters and frozen BM25 statistics, and measures whether it pays off. It does not propose a new algorithm.
- Our `L + R` corresponds to their `k_max`. Our `floor` plays the role of their lowest-ranked value `v_k'`.

## D4. Exact RRF comparison — 2026-12-22
- RRF sums are compared as exact fractions with `long` cross-multiplication (`Math.multiplyExact`, so overflow throws instead of wrapping).
- Reason: different rank pairs can have equal RRF values whose `double` sums differ. Example: ranks (80, 3) and (30, 24) both give 29/1260. Comparing doubles would order them by rounding noise instead of by product ID.
- The brute-force checker uses a separate `BigInteger` implementation so one bug cannot hide in both.

## D5. Updates are one atomic delete + insert — 2026-12-22
- Every change to an existing product is applied as "remove if present, then insert if it matches", with no refill check in between.
- A price change that keeps filter membership therefore leaves both lists unchanged and causes no search.

## D6. Lazy refill by default, eager refill kept for an ablation — 2026-12-22
- When a list falls below `L` and is not exhausted, it is marked. It is refilled on the next read of that entry. Changes keep being applied to it meanwhile (the invariant still holds for a short list).
- Eager refill (refill as soon as the list drops below `L`) stays available as `RefillPolicy.EAGER` and is tested.
- Reason: an entry that is not read again never pays for a refill.
- Yi et al. (Section 3) mention an eager variant that refills before the view drops below `k`. Our eager mode refills at the moment it drops below `L`, which is not the same.

## D7. Deletes keep `floor` (a small difference from Yi et al.) — 2026-12-22
- In Yi et al., the view is exactly the top `k'`. After a deletion, its lowest value moves up, so a later insert between the old and new lowest values is ignored.
- Here, `floor` stays at the old value, so such an insert is kept. Both keep the invariant. Ours keeps a list longer for the same changes.

## D8. Refills use the same pending-and-buffer protocol as cache fills (planned for M4) — 2026-12-22
- A refill reads the index at some `seq`. Changes with a higher `seq` that arrive during the refill must be buffered and applied before the refilled list is published. In M1, everything runs in a single thread, so this does not arise yet.
- The adversarial review pinned the risk in `AdversarialTest.gap_lazyRefillWhileBackendAheadBreaksSeqPromise`. If the backend has applied a change that the cache has not, a lazy refill mixes two states. The refilled list shows the newer catalogue while `lastAppliedSeq` stays old. Lazy refill makes this more likely than eager, because the read can come much later. M4 must cover this case.

## D9. M2 go or no-go rules (frozen before any M2 code) — 2026-12-22

Approved by the student on 2026-12-22. **Do not change after seeing results.**

### Counting
- Backend cost is counted in **list-searches**: a miss costs 2 (text + vector); a refill costs 1 (one list).
- CPU time per change and per read is reported for every strategy, next to the search counts.

### Strategies
1. No cache.
2. TTL, in logical time (requests). The sweep has at least 3 values per factor of 10, from 1 to 100,000: 1, 2, 5, 10, 20, 50, 100, 200, 500, 1,000, 2,000, 5,000, 10,000, 20,000, 50,000, 100,000.
3. Clear everything on each change.
4. Delete affected entries:
   - Stores only the first `L` entries per list, not `L + R`.
   - Invalidates per list, so only the changed list is searched again (cost 1).
   - A change that leaves the first `L` entries of a list unchanged does not invalidate that list.
5. Repair: `K = 10`, `L = 100`, `R = 50`.

### Memory
- Count everything: product IDs, scores, query vector, query terms and filters, matcher index, reverse map (product to entries), and per-entry bookkeeping.
- The main budget is the size of 1,500 full repair entries. Every strategy gets the same byte budget, with LRU eviction.
- 500 and 5,000 entries are also run as sensitivity checks. They do not affect the decision.

### Workload (all simulated, labelled as simulated)
- Catalogue: 10,000 products, and the 8 realistic cells repeated at 100,000 products.
- Vocabulary: 2,000 terms, Zipf s = 1.0, 8 terms per product.
- Vectors: 64 dimensions from 50 clusters. Prices log-normal. 20 categories.
- Scores are fixed within the run (one statistics epoch).
- Queries: 5,000 distinct. 50% have a category filter. 30% have a price-range filter. Popularity is Zipf with α ∈ {0.6, 0.9, 1.2}.
- Query length distribution: see the clarifications below.
- Correlation between text and vector rankings: see the clarifications below (cluster link, top-100 overlap).
- Change rate: {1, 10, 100} changes per 1,000 requests.
- Change mix (insert / delete / price / text):
  - Balanced: 25 / 25 / 40 / 10
  - Price-heavy: 10 / 10 / 75 / 5
  - Churn: 45 / 45 / 5 / 5
- Changes are applied synchronously in M2.
- Each run: 20,000 warm-up requests, then 200,000 measured requests. Seeds 1 to 5. Report the median and the min–max range.

### Realistic cells (fixed now)
α ∈ {0.9, 1.2} × rate ∈ {1, 10} × mix ∈ {balanced, price-heavy}: 8 cells. Rate 100 and churn are stress tests only.

### Conditions per cell (median of 5 seeds)
- **C1:** repair uses at least 30% fewer list-searches than the best qualifying TTL. A TTL setting qualifies if its stale rate is at most 1%. If no TTL setting qualifies, compare with no cache instead. C1 is never counted as automatically met.
- **C2:** repair uses at least 30% fewer list-searches than delete-affected.

### Decision
- **Go:** C1 and C2 both hold in at least 4 of the 8 realistic cells, at both 10,000 and 100,000 products.
- **Stop and discuss:** C1 and C2 both hold in only 1 to 3 cells at either size. Report which cells win, so the claim can be narrowed.
- **No-go:** they hold in no cell at one of the sizes. Recommend stopping or changing direction.
- Do not tune the workload to rescue the idea.
- The 30% figure is a project choice, not an industry standard.

### Note on the 30% figure
Blanco et al. (SIGIR 2010) report that selective invalidation reduced unnecessary query evaluations by up to 30% compared with TTL. Our threshold was chosen independently. The match is a coincidence.

### Clarifications of 2026-12-22 (requested in the M1 review)
**No M2 code and no M2 results exist yet.** These clarifications fill gaps in the workload above. Where they conflict with it, they replace it. They do not change the strategies, the counting, the conditions or the decision rule.

1. **Query length.** A query has 1, 2, 3 or 4 terms, with probability 20%, 35%, 30% and 15%. This replaces "to be stated in the M2 report".
2. **Text scoring is BM25 with frozen statistics, not a shared-term count.**
   - Parameters: k1 = 1.2, b = 0.75, idf = ln(1 + (N − df + 0.5) / (df + 0.5)).
   - N, the average document length and every term's df are computed once from the starting catalogue and then frozen for the whole run (one epoch). A term absent at the start has df = 0, where the formula is still defined.
   - Product text length: log-normal with median 12 tokens, clipped to 3–60. Tokens are drawn with replacement, so term frequency varies.
   - This replaces "8 terms per product".
   - **Tie rate:** report, for each list kind, the share of adjacent pairs among the first D entries that have equal scores. Report it per catalogue size, before any strategy comparison.
3. **Product IDs are assigned uniformly at random** from a large range, without repeats. A new product therefore does not always lose score ties to older products.
4. **Link between text and vectors.**
   - There are 50 topic clusters. Each has a centroid vector (random unit vector, 64 dimensions) and a topic vocabulary of 40 terms. The 2,000 terms are split evenly, 40 per cluster.
   - A product belongs to one cluster, chosen uniformly.
     - Each of its tokens comes from its cluster's topic vocabulary with probability 0.6 (Zipf s = 1.0 within the topic), or otherwise from the global Zipf over all 2,000 terms.
     - Its vector is its centroid plus Gaussian noise (σ = 0.2 per dimension; see clarification 5), normalized to unit length. Vector score is cosine similarity.
   - A query belongs to one cluster, chosen uniformly.
     - Its terms are drawn the same way as product tokens.
     - With probability 0.8, its vector is drawn around the same cluster's centroid (same σ). Otherwise it is drawn around a different, uniformly chosen cluster's centroid.
   - **Overlap check:** before comparing any strategies, measure and report the top-100 overlap of the two lists (|text top 100 ∩ vector top 100| / 100) over all queries, per catalogue size: mean, median and 10th and 90th percentiles.
   - These parameters are fixed now. They will not be changed after seeing strategy results.

### Second clarifications of 2026-12-22 (requested when M1 was approved)
**No M2 code and no M2 results exist yet.** As before, these fill gaps and change no strategy, count, condition or decision rule.

5. **Vector noise σ = 0.2, not 0.5,** for products and queries.
   - Reason: in 64 dimensions, noise of σ per dimension has length about σ·√64 = 8σ. With σ = 0.5 that is about 4, against a centroid of length 1, so the topics almost disappear. With σ = 0.2 the noise length is about 1.6. The cluster still shows, but neighbours are far from identical.
6. **Product text length:** log-normal with median 12 tokens and log-σ = 0.5, clipped to 3–60.
   - Reason: most product titles are short, with a tail of longer descriptions. This gives a 5th–95th percentile of about 5–27 tokens.
7. **Prices:** log-normal with median 2,000 cents and log-σ = 1.0, clipped to 100–1,000,000 cents.
   - Reason: a general store spans cheap and expensive items over several orders of magnitude.
8. **A changed price** is the old price times exp(N(0, 0.15²)), rounded to whole cents, clipped as above.
   - Reason: real price changes are mostly small relative moves, such as discounts and adjustments, not fresh random prices. A product near a filter boundary can still cross it. A fresh random price would move almost every product across boundaries and overstate the work price changes cause.
9. **Price-range filters (30% of queries):** a band between two quantiles of the starting price distribution. The width is uniform between 10% and 50% of the products, and the start is uniform over the positions where it fits.
   - Reason: a band defined by quantiles never starts empty, and it keeps 10–50% of the catalogue, which is how shoppers use price filters. Its edges fall where products are dense, so price changes really do cross them.
10. **Categories:** each product gets one of 20 categories uniformly, independent of its topic cluster. A category filter (50% of queries) picks one category uniformly.
    - Reason: there is no data on how categories relate to text topics. Independence is the simplest assumption, and it is stated, not hidden.
11. **Products picked for deletes and updates:** uniformly at random among live products. An insert creates a new product from the same generator, with a new random ID.
    - Reason: we have no data on which products change. Uniform choice is neutral. It does not favour products that are in popular results, which would make every change hit more cached lists, or products that are in none. This is a stated limitation.
12. **Text change:** the product's text is regenerated from its own cluster (new length, new tokens), and its vector is redrawn around its cluster centroid. Category and price stay the same.
    - Reason: a text edit means a rewritten description, which also needs a new embedding (brief Section 3.3).
13. **Change arrivals:** before each request, a change happens with probability rate / 1,000 (Bernoulli). Each change's type follows the mix.
    - Reason: changes arrive at random times, not on a fixed beat. A fixed beat could line up with TTL expiry times.

### Third clarification of 2026-12-22: how the decision is computed (requested in the Stage A review)
**Context.** Seven small trial runs existed when this was written (Stage A, runs/m2/timing and runs/m2/timing-parallel). They used α = 0.9 only and a tenth of the full length, and no comparison was drawn from them. **No threshold changes:** 1% stale rate, 30% fewer searches, 4 of 8 cells, both sizes, median of 5 seeds all stay as written above. This clarification removes ambiguity only. The program is `Decision.java` (`decide` command).

- **Medians over the 5 seeds.** For each cell and each TTL value, take the median stale rate and the median list-searches over the seeds.
- **Qualifying TTL.** A TTL value qualifies if its median stale rate is at most 1% (equal to 1% qualifies).
- **Best TTL.** The qualifying TTL value with the lowest median list-searches; on a tie, the smaller TTL. If no TTL qualifies, C1 compares with no cache.
- **C1.** Median repair searches ≤ 0.70 × the best TTL's median searches.
- **C2.** Median repair searches ≤ 0.70 × delete-affected's median searches. Repair and delete-affected use the main budget (1,500 full entries).
- **Winning cell.** A cell wins if C1 and C2 both hold. Equality counts as meeting a limit. All comparisons use exact integer arithmetic.
- **Order of the verdict.** 0 winning cells at either size → no-go. Otherwise, 1 to 3 at either size → stop and discuss. Otherwise → go. Before this, D9 gave two answers for a case like 0 at one size and 2 at the other; it is no-go.
- **No verdict** if any of the 80 decision runs (8 cells × 2 sizes × 5 seeds) is missing or duplicated, or if the runs come from different commits or from an uncommitted version.
  - Two further no-verdict conditions, proposed by Claude and approved by the student on 2026-12-22, for the same reason (the data would not be what D9 describes):
    - a run with other settings than D9 (warm-up 20,000, measured 200,000, 5,000 queries);
    - an exact strategy (no cache, clear-all, delete-affected, repair) returning a stale result, which would be a simulator bug.
  - Runs of other cells (stress tests) are ignored by the decision.

## Result of D9 — 2026-12-23: NO_GO
Simulated data. The student accepted this result on 2026-12-23. The rules and numbers of D9 above are unchanged.

- **Verdict:** NO_GO. Repair wins 1 of 8 cells at 10,000 products and 0 of 8 at 100,000. No winning cell at one size is a no-go.
- **Source:** 80 decision runs of version `3c73c8c` in runs/m2/decision. The report, as printed, is runs/m2/decision-report/decision.md. A second program, written from the text of D9, gave the same medians in all 16 cells and the same verdict.
- **Where repair lost:** it needed 23–46% more list-searches than delete-affected in 14 of the 16 cells.

**Reason: its entries are too large.** Checked from the saved runs, for the main budget. Medians over the 40 runs at 100,000 products, unless stated.
- A repair entry takes 4,844 bytes and a delete-affected entry 3,441. So 1,634 queries fit, against 2,302.
- Refills were 0 in all 80 runs, at all three budgets. The 50 spare entries per list cost memory and never ran short.
- Most delete-affected searches came from eviction, not from product changes. In each of the 40 runs, eviction caused 59–96% of them, and changes 0.2–16%.
- Repair never searched because of a change. Apart from requests for queries it had not seen before, all its searches came from eviction.

**Limits of this explanation.**
- At 10,000 products it holds only in part: changes caused more delete-affected searches than eviction did in 15 of the 40 runs.
- The other budgets do not affect the verdict. With 5,000 entries nothing is evicted, and repair needs fewer searches than delete-affected in all 16 cells. With 500 entries it needs more in all 16.
- 6 of the 80 runs took more than twice as long as the fastest seed of their cell, because the laptop was busy. Search counts do not depend on speed. CPU times from those runs are unreliable.

## D10. Adaptive spare entries (Yi et al., Section 7): proposed for M6, not in M1 — 2026-12-22
- Yi et al. adjust `k_max` at runtime. They aim the refill interval at the observed ratio of refill cost to update cost (α = 2, β = γ = 0.5).
- Proposal: if M2 says go, add "adaptive R per entry" as one more M6 ablation next to fixed R = 0, 10, 50, 100. It is a few dozen lines of code, and per-entry adaptation could save memory on rarely changed queries. Needs the student's approval.

## D11. Input bounds — 2026-12-22 (limits set by the M1 review)
- `L` and `R` are each at most 10,000. `rrfK` is at most 1,000.
- With these limits, the exact RRF comparison (up to about `2 × (rrfK + L)^3`, below 3e12) stays far inside a `long`, and `D + 1` cannot overflow an `int`.
- A filter category must be `>= 0`, or `-1` for any category.
- Bad values throw `IllegalArgumentException` with a message that names the value.
- Found by the adversarial review: each value used to be accepted and then crashed, or disagreed with the checker. The `bug_*` tests in `AdversarialTest` now expect the exception.
- Alternative: `BigInteger` fractions in the core. Rejected: slower on every fusion, for settings nobody needs.

## D12. Known limits of the M1 core (accepted for now) — 2026-12-22
- **The cache key is trusted.** Entries are found by `Query.key()` alone. Two different queries with the same key would share an entry. The key must be built from the normalized query (terms, filter, vector) in M3 or M5.
- **`apply` is not atomic if scoring throws.** For example, a vector of the wrong length can leave one list repaired and the other not. Inputs are validated where products enter the system (M4 and M5). Until then, a throw is a programming error, not a data error.
- **Vectors are not copied.** `Product` and `Query` keep the caller's `float[]`. Callers must not change the array later.
- **Late or gapped `seq` values** are dropped or not detected. This is trap 4, handled in M4.

## D13. How the M2 simulator measures (implementation choices, not D9 rules) — 2026-12-22
These choices were made while building Stage A, before any comparison. None of them changes a D9 rule.

- **Lockstep.** All strategies see one event stream. Before each read, the backend computes the fresh top K. That fills a memo (per query and list, cleared by every change), so each strategy's own searches for that read are answered from the memo. Every strategy still pays for its own searches in the list-search count.
- **CPU time.** Each strategy call (`read`, `change`) is timed with `System.nanoTime`. The backend's search work is therefore *not* in these times. They measure the cache's own work: lookups, matching, repair, fusion, LRU. A report must say so. Times are noisy on this laptop (Intel i7-1360P with 4 performance and 8 efficiency cores; other apps running). List-search counts and stale rates do not depend on timing.
- **Latency histogram.** 32 buckets per power of two. A percentile reports its bucket's upper edge, so it is never below the true value and at most 1/32 above it.
- **Hit.** A read that sent no search to the backend.
- **TTL in logical time.** An entry created at request t serves requests t to t + T − 1. TTL = 1 never serves a hit.
- **Delete-affected detail.** A list is invalid after a change if the product was in its first L entries with another score or no longer matches, or if a new match ranks above the L-th entry, or if the list holds fewer than L entries (it held every match) and a new match appears. A list holding exactly L entries is full: a new match that ranks after its L-th entry leaves the first L unchanged and invalidates nothing (D9). *(Wording corrected on 2026-12-22: it said "held every match", which also covered a list of exactly L matches. The code always followed D9; the reference comparison found the wording.)* An invalid list holds nothing until the next read searches it again (cost 1, searching L + 1 to know whether more matches exist).
- **Memory model (logical bytes, `MemoryModel.java`).** Entry overhead 48; key 8; term 4 each; vector 4 per float; filter 20; result ID 8 each; list entry 16; list header 24 per list; timestamp 8; sequence number 8. The M2 matcher scans every entry on a change and keeps no index, so the index costs 0 bytes. A full repair entry (3 terms, 64 floats, K = 10, two lists of D = 150) is 5,280 bytes. The main budget is 1,500 × 5,280 = 7,920,000 bytes; sensitivity budgets 2,640,000 and 26,400,000.
- **LRU.** Reads make an entry most recent. A size change after a product change does not. The entry being read is evicted last, and only if it alone exceeds the budget.
- **Deterministic BM25.** `Query` keeps terms in a `Set` whose order changes between JVM runs, and floating-point addition depends on order. BM25 adds terms in sorted order, so a seed gives identical scores in every run. Found while profiling, before any comparison.
- **Speed-ups that change no result.** The backend uses flat arrays, an early reject before the heap, and four vector sums at a time, each still added in index order. It also caches idf and uses one BM25 function for both paths. Checks: `SimBackendTest` compares every search with the brute-force oracle across thousands of changes. Three timing cells were run before and after the speed-ups; all 24 non-timing fields of all 58 strategy rows were identical (runs/m2/timing vs runs/m2/timing-parallel).

### D13 details for an independent reimplementation — 2026-12-22 (added after the Stage A review, before any comparison)
These state what the Stage A code already does, so a second implementation can be written from the documents alone.

- **Events and time.** The workload is a list of events: a read of a query, or a change (insert/update as one upsert, or a delete). Reads are numbered 0, 1, 2, … including warm-up; this number is the logical time `now` passed to TTL. Changes do not advance `now`.
- **Warm-up.** The first W reads are warm-up. Measurement starts at read number W. Changes that come after read W − 1 but before read W are not measured. List-search counts start from zero at read W (searches made earlier are not counted). With W = 0, measurement starts before the first event, so every change is measured.
- **Fresh result and stale.** For each read, the fresh result is the top K of RRF over the first L entries of the exact text and vector lists of the live catalogue (ties as in CORRECTNESS.md). A strategy's answer is stale if it is not exactly equal (same IDs, same order).
- **Hit.** A measured read during which the strategy sent no search.
- **No cache.** Each read: one text search and one vector search of depth L. 2 searches.
- **TTL(T).** Stores the fused top K with its creation time c. A read at `now` is a hit if an entry exists and `now − c < T`. Otherwise: search both lists at depth L (2 searches), fuse, store with c = `now` (replacing any old entry). Changes are ignored. Bytes: `ttlEntry(number of result IDs)`.
- **Clear-all.** Stores the fused top K. A read of a stored query is a hit. A miss searches both lists at depth L (2 searches). Any change removes every entry. Bytes: `clearAllEntry(number of result IDs)`.
- **Delete-affected.** Per list, stores the first min(L, matches) entries of a search of depth L + 1, plus whether that search returned at most L entries ("held every match"). A miss searches both lists (2 searches). A read of a stored query re-searches each invalid list (1 search each), searches nothing else, and fuses again if any list was re-searched. Invalidation rule: as written in D13 above; an invalid list holds 0 entries until searched. Bytes: `listEntry(query, number of IDs of the last fused result, text entries held, vector entries held)`, re-measured after every read and after every change that invalidates a list.
- **Repair.** The M1 `RepairingCache` with lazy refill (rules in CORRECTNESS.md), capacity D = L + R per list, searches of depth D + 1. A miss costs 2 searches, a refill 1. Bytes: `listEntry(query, number of IDs of the last fused result, text list size, vector list size)`, re-measured after reads and after changes.
- **Memory constants.** As listed in D13 above. `ttlEntry(n) = 48 + 8 + 8n + 8`; `clearAllEntry(n) = 48 + 8 + 8n`; `listEntry = 48 + 8 + 4·terms + 4·vector length + 20 + 8·resultIds + 2·24 + 16·(text entries + vector entries) + 8`. Budget for b full entries = b × 5,280 bytes.
- **LRU.** One budget per strategy instance. A read makes its entry most recently used (a new entry is added as most recent). A size change caused by a product change keeps the entry's recency. After a read, while total bytes exceed the budget, evict least recently used entries other than the one just read; evict that one only if it alone exceeds the budget. After a change (repair), evict least recently used entries until the total fits. An evicted entry is gone; the next read of it is a miss.

### D13 changes after the Stage A review — 2026-12-22 (no D9 rule changes)
- **TTL and clear-all run once per cell**, under the smallest budget, and the row stands for every budget (`budgetIndependent: true`). They hold at most one entry per query: 5,000 × 144 bytes = 720,000 bytes, below the smallest budget (2,640,000). If one ever evicts, the run stops.
- **Kept backend results survive harmless changes.** A kept list is dropped only if the change can alter it: the product was in the list and now no longer matches or has another score; or it was not in the list, now matches, and either the list held every match or the product ranks above the last kept entry.
- **Every 100th read**, both kept lists of the query are compared with a full search of the same depth; a difference stops the run. `checkSearches` counts these searches.
- **Searches by cause** (reporting only): no cache, first request, evicted, expired, cleared, invalidated, refill. They add up to the list-search count (tested).
- **Repair re-measures only entries whose lists changed.** `RepairingCache.apply` now returns those entries. A result's size changes only on reads, which re-measure anyway.
- **Checks of these changes.**
  - The 4 saved trial cells were rerun. All 7 counts of all 58 old rows are identical (runs/m2/trial-v2 against runs/m2/timing-parallel).
  - The 100k cell needed 8,299 full searches instead of 34,372.
- **Independent reference.** `RefSimulation` (test code) was written by a separate agent from D9 and D13 only, without reading the strategy classes. `ReferenceComparisonTest` compares every count over 3 mixes × 2 budgets × R ∈ {0, 5, 50}. R = 0 triggers 37–116 refills.
  - The comparison found one wrong sentence in D13 (corrected above, marked). The code was right.
- **Planted bugs.** `simulator/mutations.py` plants 21 bugs one at a time; all 21 make a test fail (runs/m2/mutations.txt).

### D13 addition after the M2 verdict — 2026-12-23 (tests only, no change to the simulator)
- Three D9 settings had no test of their own: the 0.6 share of topic words, the 0.8 share of query vectors drawn near the query's own topic, and random product IDs. `WorkloadTest` now checks all three.
- Topics are not visible from outside the generator, so the tests read a topic from the vector (nearest of 50 centres). That is wrong for about 1% of vectors, so the expected values are 0.60 and 0.79, not 0.608 and 0.80. The comments in the tests explain this.
- **Planted bugs.** Topic words at 0.5, query vectors at 0.7, and product IDs in creation order: each makes exactly its own test fail (runs/m2/mutations-d9-settings.txt). `simulator/mutations.py` now plants 24 bugs. The other 21 were not run again, because no code outside the tests changed.

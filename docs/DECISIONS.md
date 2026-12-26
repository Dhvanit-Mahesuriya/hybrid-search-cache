# Decisions

Each entry gives the choice, the alternatives, and the reason. Dates are when the decision was made.

## D1. Java 25 (LTS) and Gradle 9.9.4 wrapper — 2026-12-22
- Alternatives: the installed Java 23 (not LTS, out of support); Maven.
- Reason: the brief asks for the current LTS. Approved by the student in M0.

## D2. JUnit 6.1.3 with seeded random tests; no jqwik — 2026-12-22 (revised the same day)
- First version: JUnit 5.14.4, because jqwik 1.10.2 needs JUnit Platform 1.14.
- Revised after the M1 review: jqwik and its property test were removed.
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
  - Two further no-verdict conditions, approved by the student on 2026-12-22, for the same reason (the data would not be what D9 describes):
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
- **Independent reference.** `RefSimulation` (test code) was written independently, from D9 and D13 only, without reading the strategy classes. `ReferenceComparisonTest` compares every count over 3 mixes × 2 budgets × R ∈ {0, 5, 50}. R = 0 triggers 37–116 refills.
  - The comparison found one wrong sentence in D13 (corrected above, marked). The code was right.
- **Planted bugs.** `simulator/mutations.py` plants 21 bugs one at a time; all 21 make a test fail (runs/m2/mutations.txt).

### D13 addition after the M2 verdict — 2026-12-23 (tests only, no change to the simulator)
- Three D9 settings had no test of their own: the 0.6 share of topic words, the 0.8 share of query vectors drawn near the query's own topic, and random product IDs. `WorkloadTest` now checks all three.
- Topics are not visible from outside the generator, so the tests read a topic from the vector (nearest of 50 centres). That is wrong for about 1% of vectors, so the expected values are 0.60 and 0.79, not 0.608 and 0.80. The comments in the tests explain this.
- **Planted bugs.** Topic words at 0.5, query vectors at 0.7, and product IDs in creation order: each makes exactly its own test fail (runs/m2/mutations-d9-settings.txt). `simulator/mutations.py` now plants 24 bugs. The other 21 were not run again, because no code outside the tests changed.

## D14. Strategy "shrink": full entries become small when memory is full — approved 2026-12-23
**Status: approved by the student on 2026-12-23, with changes that are included below.** This text was committed before any code for it was written. **Do not change it after seeing results.**

**Why.** Repair failed D9 because its entries are too large. Apart from first requests, its searches came from eviction, not from product changes ("Result of D9"). Shrink keeps an answer for many more queries in the same memory.

**Credit.** This design combines known ideas: spare entries and refills (Yi et al. 2003), deleting a cached result by comparing scores with a stored score (Blanco et al. 2010, Bai and Junqueira 2012), and large and small cache entries (Altingovde et al. 2011, Ozcan et al. 2013). The main idea of a small entry is therefore known. See RELATED_WORK.md.

### Design
`K = 10`, `L = 100`. A **key** is a (score, product ID) pair. The higher score ranks first, then the lower ID.

1. **Miss.** Search both lists (cost 2) and store a **full entry**: both lists, kept correct by the M1 repair code, with `R = 10`.
2. **Memory full.** Shrink the full entry that was read longest ago. A **small entry** keeps the query, the final top 10, and for each list the key at place `L`, or a flag if the list has fewer than `L` matches.
3. **Refill needed.** If a list of that full entry needs a refill, remove the entry instead of shrinking it.
4. **Eviction.** Evict small entries, the one read longest ago first, only when no full entry is left to shrink.
5. **Product change.** Each change event carries the old and the new version of the product. For every small entry and each list, compute the old and the new key.
   - If they are equal, or the product matches in neither version, nothing changed.
   - Otherwise delete the small entry if the old or the new key ranks at or above the stored key, or if the list has fewer than `L` matches.
6. **Reading a small entry** costs 0 searches and keeps it small.

Details that the rules leave open (approved with this decision):
- **Fuse before shrinking.** The M1 code fuses only on reads. If a list changed since the last read, fuse again before storing the top 10. Otherwise a small entry could start with an old answer.
- **Order.** Shrinking is not a read. The entry just read is the last full one to be shrunk, but it is shrunk before any small entry is evicted (rule 4).
- **When.** Room is made after a miss, after a refill, and after a change that made lists longer.
- **Causes.** Searches after rule 3 or 4 count as "evicted", searches after rule 5 as "invalidated".
- **Old versions** are added to the simulated events without a new random draw. A seed still gives the same workload.

### Why a small entry can never return a wrong result
A small entry is never edited, only kept or deleted. So it is enough to show that it is right when it is made, and stays right while it is kept.

1. **What the answer depends on.** RRF uses only the IDs and places of the first `L` matches of each list.
2. **Right when made.** The first `L` entries of a full entry are the first `L` matches of a fresh search, unless a refill is needed (CORRECTNESS.md). In that case the entry is removed instead (rule 3).
3. **What the stored key says.** A match is among the first `L` exactly when its key ranks at or above the key at place `L`. No two products share a key, because the key contains the ID.
4. **One product changes.** Scores are fixed, so only this product's key can change. For each list:
   - Equal keys, or no match in either version: the list is the same.
   - Fewer than `L` matches: every match is among the first `L`, so the change may matter. The entry is deleted.
   - The old key ranks at or above the stored key: the product was among the first `L`. The new key does: it enters them. In both cases the entry is deleted.
   - Otherwise the product was not among them and does not enter them. These matches, their order and the key at place `L` stay the same.
5. **Many changes.** After each change, the entry is gone, or both lists still have the same first `L` matches and the stored keys are still right. So step 4 also holds for the next change.

The old version is needed because a small entry does not store which products are among its first `L`. The rule may delete an entry whose top 10 would not have changed. That costs searches, but never gives a wrong result.

*Example* with stored key (7.5, ID 8). Product 5 rises from score 3.0 to 7.5. Its key (7.5, 5) ranks above (7.5, 8), so the entry is deleted. If product 9 does the same, (7.5, 9) ranks below (7.5, 8), so the entry is kept.

**Assumptions:**
- Scores are fixed within a statistics epoch. Entries of an older epoch are never used (M3).
- Every change reaches the cache, in order, with the exact old version. A repeated change does no harm. A lost change or a wrong old version could leave a wrong entry, so the outbox must store both versions (M4).
- Keys come from the same scoring code as the searches, so equal scores are equal bit for bit.
- No change comes between the searches of a miss and storing the entry (D8, M4).
- Searches are exact (CORRECTNESS.md, assumption 2).

### Test
As D9 with its clarifications, except:

1. **Seeds 6 to 10,** because the design was chosen after looking at seeds 1 to 5. No strategy has been run on seeds 6 to 10. Development and timing runs never use them. (Two unit tests use seeds 6 and 7 for small workloads, without any strategy.)
2. **Strategies.** No cache, TTL (16 values), clear-all, delete-affected, shrink, and the two parts of shrink alone. D9's repair with `R = 50` is not run again.
   - *Full entries only:* the M1 repair cache with `R = 10`.
   - *Small entries only:* a miss costs 2 and stores a small entry at once.
3. **Counted vector size: 384 dimensions.** The real system (M3) will use a small embedding model, and these usually have 384 dimensions. So the memory model counts 1,536 bytes for every stored query vector. This applies to every strategy that stores the query vector: delete-affected, shrink, full entries only and small entries only.
   - This size decides C1, C2, the verdict and the simplicity rule.
   - Only the counted bytes change. The simulated vectors and all scores stay at 64 dimensions.
4. **Budgets.** The same bytes as in D9. The 1,500-entry budget (7,920,000 bytes) decides. 500 (2,640,000) and 150 (792,000) are sensitivity checks.
5. **Conditions and verdict.** Shrink takes the place of repair in C1, C2 and the verdict order.
6. **Simplicity rule.** Keep full entries only if shrink needs at least 30% fewer list-searches than small entries only (median ≤ 0.70 × median, main budget), in at least 4 of 8 cells at one of the sizes (one is enough). Otherwise use small entries only.
   - This rule is applied only after a "go" for shrink. Small entries only may then replace shrink only if it would get a "go" itself, by the same C1, C2 and verdict order. If it would not, the result is "stop and discuss". (Accepted by the student.)
7. **8-byte check.** Repeat the main budget with 8 instead of 16 bytes per list entry, for delete-affected, full entries only, and the full entries of shrink. The vector size stays at 384. The budget in bytes and all other sizes stay the same. Small entries only stores no lists, so its result does not change. This is a sensitivity check.
8. **64-dimension check.** Repeat the main budget with 256 bytes per stored query vector, for the same four strategies as in point 3. This is a sensitivity check.
9. **No verdict** under the conditions of D9, with seeds 6 to 10. The exact strategies are now no cache, clear-all, delete-affected, shrink, full entries only and small entries only.
10. **Reported beside the verdict:** C1 and C2 for small entries only, searches by cause, full and small entries at the end, and CPU time per change and per read.

The D9 plan and its decision program stay as they are, so the D9 verdict can still be reproduced.

### Sizes (memory model of D13, only the vector size is new)
| Entry with 3 terms, 10 results and full lists | 384 dimensions (decides) | 384, 8 bytes per list entry | 64 dimensions |
|---|---|---|---|
| Full entry, `R = 10` | 5,280 | 3,520 | 4,000 |
| Delete-affected | 4,960 | 3,360 | 3,680 |
| Small entry | 1,760 | 1,760 | 480 |

- **384 dimensions.** The main budget holds 1,500 full entries or 4,500 small ones. The 500-entry budget holds 500 or 1,500, the 150-entry budget 150 or 450. (A full entry takes exactly as many bytes as a full entry of D9, which had 64 dimensions and `R = 50`.)
- Not all 5,000 queries fit as small entries, so small entries can be evicted at the main budget. A full entry takes the room of three small ones. By rule 4, full entries stay only while there is room beside the small ones, for example after product changes deleted some.
- **64 dimensions.** All 5,000 queries fit as small entries in 2,420,000 bytes. Beside them, the main budget has room for about 1,570 full entries. No small entry is ever evicted.

### Known before the test
**What was known when.** The student set the design, the seeds, the budgets and the 30% limits first. Then the facts below became known. After that, the student changed the counted vector size from 64 to 384 dimensions.

1. **Calculated from the saved D9 runs (seeds 1 to 5). True only for 64 dimensions,** where the main budget never evicts a small entry.
   - Small entries only misses exactly the reads on which delete-affected with 5,000 entries (no evictions) had to search. So its list-searches are 2 × (reads − hits) of that saved row. It would win 3 of 8 cells at 10,000 products and 7 of 8 at 100,000.
   - Shrink never needs more searches than small entries only. If no change touched the first `L` matches since the last read, both answer without a search. Otherwise small entries only pays 2, the most that shrink can pay.
   - With 384 dimensions, small entries can be evicted. Then neither statement has to hold.
2. **A quick prototype by an outside reviewer,** on seed 1 only, in all 16 cells at the main budget. Its code and output are not in this repository. The student passed on these counts:

| Cells out of 8 | 384 dimensions: 10,000 products | 100,000 products | 64 dimensions: 10,000 products | 100,000 products |
|---|---|---|---|---|
| Shrink wins | 8 | 8 | 8 | 8 |
| Small entries only wins | 5 | 8 (corrected, see below) | 3 | 7 |
| Shrink needs at least 30% fewer list-searches than small entries only | 2 | 0 | 7 | 4 |

**Correction, 2026-12-23, before the 80 runs.** The table first said 7 instead of 8. The reviewer's prototype kept deleted small entries in memory until they were evicted. D14 deletes them at once, and the simulator gives 8 of 8 on seed 1 (runs/m2/check-seed1.txt). No rule changed.

So the simplicity rule will probably choose small entries only. This was known when 384 was chosen. The reason for 384 is that it matches the real system.

### Limits
- Seeds 6 to 10 come from the same workload model. They show whether the result depends on the random draws, not whether it holds for real traffic.
- The result depends on the vector size. With 384 dimensions the vector takes 1,536 of the 1,760 bytes of a small entry. With a larger model, fewer small entries fit.
- Only the counted bytes use 384 dimensions. The rankings, how often a change matters, and the CPU times are those of 64-dimension vectors. Scoring a 384-dimension vector takes longer.
- Every change is checked against every entry, with up to four scores per small entry (two lists, two versions). RELATED_WORK.md names two ways to avoid this.

## D15. How the simulator implements D14 (implementation choices, not D14 rules) — 2026-12-23
Written before the code and before any result. The simulator and the independent reference both follow this text. Everything not named here is as in D13.

- **One order.** Every entry, full or small, remembers the number of its last read. "Read longest ago" means the lowest number. A change, a shrink and a new size do not alter it.
- **Making room.** This happens after a read, and after a change has reached every entry. Repeat while the total exceeds the budget:
  1. If there is a full entry, take the one read longest ago. If one of its lists needs a refill, remove the entry. Otherwise store it as a small entry. If a list changed since the last read, fuse first.
  2. If there is no full entry, remove the small entry read longest ago.
- **Keys.** The old version of a product is the live one just before the change, or none. The new version is none after a delete. A version that does not pass the filter, or does not match, has no key.
- **Small entries only.** A miss searches both lists to depth `L`. If a search returns fewer than `L` matches, the flag is set. Otherwise the last match is the stored key.
- **Bytes.** An entry with lists takes `48 + 8 + 4·terms + 4·V + 20 + 8·result IDs + 2·24 + E·(text entries + vector entries) + 8`.
  - `V` is the counted vector size, 384 or 64. `E` is the size of a list entry, 16 or 8.
  - A small entry has no list entries. The 24 bytes of each list header hold the stored key (score 8, ID 8) and the flag.
  - "Result IDs" is the length of the last fused result. Sizes are taken again after a read, after a change of a list, and after shrinking.
- **Searches by cause.** A miss counts 2 under the reason why the query is not stored: first request, evicted (rule 3 or 4), or invalidated (rule 5). A refill counts 1.
- **TTL and clear-all** store no query vector. They run once under the smallest budget, as in D13. At most 5,000 × 144 = 720,000 bytes are needed, below the 792,000 of that budget.
- **Rows.** Each run has 37:
  - 18 that do not depend on the budget: no cache, 16 TTL values and clear-all;
  - 12 with 384 dimensions: delete-affected, shrink, full entries only and small entries only, at three budgets;
  - 3 for the 8-byte check;
  - 4 for the 64-dimension check.
- **Old versions.** Each change event of the simulator carries the old version. The reference does not use it. It looks the old version up in its own catalogue, so a wrong old version in an event shows up as a difference in the counts.

### Checks on seed 1, before the 80 runs
- **Same D9 counts.** The 16 D9 cells were run again with the new code. All 384 rows are identical to the saved D9 runs in all 33 fields that are not times.
- **Formula.** Small entries only at 64 dimensions and the main budget needs exactly 2 × (reads − hits) list-searches, as calculated in D14, in 16 of 16 cells.
- **No stale results.** No exact strategy returned one, also with CHURN at 100 changes per 1,000 reads. At 100,000 products that CHURN run was shortened to 25,000 reads.
- **Time of one full run,** alone on the machine (α = 0.9, 10 changes per 1,000 reads, BALANCED): 317 s with 10,000 products and 461 s with 100,000. The other seed-1 runs shared the machine with two more, so their times must not be used.
- **Planted bugs.** The tests catch all 22 bugs planted for D14 (runs/m2/mutations-d14.txt) and again all 24 older ones (runs/m2/mutations-d9-again.txt).
- **Outside review of commit b5b67fc: passed.** It found one gap in the tests: C1 and C2 always agreed in the made-up results. Two new tests check each condition alone. The programs did not change after b5b67fc.

`python simulator/check_seed1.py` repeats the first three checks on the saved runs. Its output is runs/m2/check-seed1.txt.

## Result of D14 — 2026-12-24: GO_WITH_SMALL_ENTRIES_ONLY
Simulated data. The student accepted this result on 2026-12-24. The rules and numbers of D9, D14 and D15 above are unchanged.

- **Verdict:** go, with small entries only. Shrink gets a "go" (8 of 8 cells at both sizes). Small entries only gets one too (5 of 8 at 10,000 products, 8 of 8 at 100,000).
- **Why the simpler design:** by the simplicity rule, full entries stay only if shrink needs at least 30% fewer list-searches than small entries only in 4 of 8 cells at one size. It did in 2 of 8 and 0 of 8.
- **Source:** 80 runs with seeds 6 to 10 in runs/m2/d14. The report, as printed, is runs/m2/d14-report/decision.md.
- **Version:** the runs name `b52aa59`. This commit has the same files as `c38ec1d` in the public history (see runs/README.md).
- **Checks:** a separate script, written from the text of D14, gave the same numbers in all 16 rows of the first table and all 10 of the second. No exact strategy returned a stale result in 336,000,000 measured reads.

Winning cells out of 8. Only the first two rows decide:

| Setting | Products | Shrink wins | Small entries only wins | Shrink at least 30% below small entries only |
|---|---|---|---|---|
| Main budget, 384 dimensions (decides) | 10,000 | 8 | 5 | 2 |
| Main budget, 384 dimensions (decides) | 100,000 | 8 | 8 | 0 |
| A third of the memory | 10,000 | 4 | 4 | 0 |
| A third of the memory | 100,000 | 1 | 1 | 0 |
| A tenth of the memory | 10,000 | 1 | 1 | 0 |
| A tenth of the memory | 100,000 | 0 | 0 | 0 |
| 8 bytes per list entry | 10,000 | 8 | 3 | 4 |
| 8 bytes per list entry | 100,000 | 8 | 7 | 0 |
| 64 dimensions | 10,000 | 8 | 3 | 7 |
| 64 dimensions | 100,000 | 8 | 7 | 4 |

**Limits of this result.**
- **Many changes and few products.** At 10,000 products with 10 changes per 1,000 reads, small entries only won 1 of 4 cells. In two of the other three it needed more list-searches than delete-affected (29% and 11% more). There, 84–97% of its searches came from entries deleted after a change.
- **Less memory.** With a third of the memory it won 4 of 8 and 1 of 8 cells. With a tenth, 1 of 8 and 0 of 8.
- **Vector size.** With 64 dimensions, or with 8 bytes per list entry, it won only 3 of 8 cells at 10,000 products. That would not have been a "go". The choice therefore depends on 384 dimensions.
- **A close cell.** At 100,000 products, α = 0.9, 1 change per 1,000 reads and BALANCED, it needed 0.696 times the searches of the best TTL. The limit is 0.70.
- **Known in advance.** Seed 1 had shown the same win counts before the 80 runs (see "Known before the test"). Seeds 6 to 10 confirm that they do not depend on the random draws. They say nothing about real traffic.

## D16. Real search with Lucene (M3) — approved 2026-12-24
Written before the M3 code. The student approved the plan with changes, which are included here.

**Library and text**
- **Lucene 10.6.1, pinned to exactly this version.** `IndexSearcher.termStatistics` and `collectionStatistics` are marked experimental, so another version could change them. A test fails if another version is on the class path.
- **Analyzer: Lucene's `StandardAnalyzer`,** without stop words. It splits text into words by the Unicode rules and makes them lower case. It does not reduce words to a stem, so "mugs" does not match "mug". This changes which products match, not whether the cache is exact.
- **Text:** product title and brand, in one field. Queries use the same analyzer.
- **A repeated word in a query counts once,** in the search and in the cache. Plain Lucene query parsing would count it twice. This changes the ranking of such queries, not whether the cache is exact.
- **BM25 with `k1 = 1.2` and `b = 0.75`,** as in D9.

**One scoring path**
- The old and the new version of a changed product go through the same analyzer, the same Lucene length rounding, the same Lucene scoring object and the same frozen statistics as the index.
- Vectors are stored as raw `float` values. Search and cache call the same Lucene function on them. Vectors must have length 1.

**Statistics epochs**
- The statistics are counted from the live products when an epoch starts. Lucene's own numbers still contain deleted products until segments are merged, so they are not used.
- A term that no product had at that moment counts as if one product had it. Lucene does not accept 0.
- Every entry of the cache stores the number of its epoch. An entry of another epoch counts as a miss and is replaced by a new search. A product change does not score such an entry. It takes memory until it is read or evicted. It is evicted first, because it was read longest ago.
- The epoch number needs no extra bytes in the memory model of D9 and D14: the 8 bytes for a sequence number are free, because a small entry stores no sequence number.
- The epoch length is a parameter: the number of changes after which a new epoch starts by itself.
- How long an epoch may be is measured by the rules below ("Decision B"). It changes nothing in D14.

**Ties**
- The first `L` matches are chosen by score, then product ID, inside Lucene, with early stopping switched off. Sorting Lucene's own first 100 afterwards would not be enough: at place 100, Lucene may already have dropped the product with the lower ID. Tests include ties exactly at place 100.

**Small entries only**
- The code moves from the simulator to `core`, and the simulator uses it from there. No copy. After the move, the 16 runs in `runs/m2/d14-seed1` are run again, one after another, with the same heap limit as before. Every row must equal the saved one, apart from the measured times, else the work stops. The D9 and CHURN folders are not run again: the move touches only shrink and small entries only.

**Data**
- ESCI products and queries (English), 384 dimensions from all-MiniLM-L6-v2. Computed once with ONNX Runtime on the CPU. PyTorch is not needed.
- 1,000 products are embedded first, and the time is reported before more are done.
- Before the replay on real data, the expected time is reported. If it is more than 1 hour, the student decides first.
- The replay checks for every score that the sum of the word scores is exact, and records the longest query. Real queries can have more than the 8 words of the random tests.
- **Category = brand** (real data). The price is simulated. Brands are compared after trimming and in lower case.
- **Products without a brand** get category 0, "no brand". No query filters on category 0, so they never pass a brand filter. They appear in all other results.
- The number of filtered lists with fewer than 100 matches is recorded. For such a list, every change of a matching product deletes the small entry (D14), so many short lists would weaken the cache.

**Files of step 6** (downloaded on 2026-12-25 to `../data`, outside Git; checked by `python search/prepare_esci.py verify`)

| File | Source | Bytes | SHA-256 |
|---|---|---|---|
| `shopping_queries_dataset_products.parquet` | ESCI | 1,108,857,465 | `25124442d064d64b26f74082d6fa09438d679efc0c183cf28d19064a2b65a265` |
| `shopping_queries_dataset_examples.parquet` | ESCI | 51,286,808 | `4a735b693b4a424a6fc67f5be6e4c811495c488bbf66d02a602d308b2744263a` |
| `onnx/model.onnx` | model | 90,405,214 | `6fd5d72fe4589f189f8ebc006442dbb529bb7ce38f8082112682524616046452` |
| `tokenizer.json` | model | 466,247 | `be50c3628f2bf5bb5e3a7f17b1f74611b2561a3a27eeab05e5aa30f411572037` |

- **ESCI:** Shopping Queries Dataset, https://github.com/amazon-science/esci-data, commit `7916cdf6ab75a462e77f20ab40428a10923998d5`. **Licence: Apache-2.0** (file `LICENSE` there).
- **Model:** https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2, revision `1110a243fdf4706b3f48f1d95db1a4f5529b4d41`. Licence: Apache-2.0.
- The sources publish the SHA-256 of the three large files, and these are equal. For `tokenizer.json` the source publishes only the Git hash (SHA-1, `cb202bfe2e3c98645018a6d12f182a434c9d3e02`). It is equal too. The SHA-256 above is our own calculation.
- Python 3.14.4 with onnxruntime 1.32.0, numpy 2.4.6, pyarrow 23.0.1 and tokenizers 1.0.1 (from PyPI, without huggingface-hub).

**Vectors**
- Mean over the tokens that the attention mask marks, then length 1. Texts are cut at 256 tokens. The tokenizer file itself asks for 128 tokens with padding, so both settings are replaced.
- Check with 6 hand-written pairs of texts (`prepare_esci.py pairs`): similar pairs 0.541, 0.676 and 0.719; unrelated pairs -0.074, 0.026 and 0.065.

**Choice of products and queries** (seed 401, fixed before any replay)
- 5,000 of the 97,345 different English queries, at random.
- Half of each catalogue are products that ESCI judged for these queries, taken in rounds: one product for each query in a round. The other half are other English products, at random. Products without a title are left out.
- The 10,000 products are part of the 100,000. 5,000 more products, with the same two halves, are set aside for inserts and text changes.

**Replay** (seed 402, fixed before the replay)

| Products | Reads | Changes | New epoch after | Room in the cache |
|---|---|---|---|---|
| 10,000 | 50,000 | 5,000 | 1,000 changes | 2,500 entries |
| 100,000 | 30,000 | 3,000 | 1,000 changes | 2,500 entries |

- Real: product titles, brands, queries and vectors. Simulated: prices, filters, popularity and changes.
- Prices, price changes and price ranges follow D9. The change shares are BALANCED. Popularity is Zipf with 0.9.
- 50% of the queries get a brand filter, 30% a price range. The brand is that of the query's first judged product that has one. If the catalogue has no product of this brand at the start, or if no judged product has a brand, the query gets no brand filter. So fewer than 50% have one.
- Only half of the queries fit in the cache, so entries are also evicted.
- Every answer is compared with a fresh Lucene search. Every text score that search returns must equal the score of the cache in every bit. For every text score, the sum of the word scores must be exact. One difference is a failure.
- **This is a test of correctness, not of savings.** The replay has 1 change for every 10 reads. That is 10 times the highest rate in D14. **Its hit rates are not savings and must not be presented as savings anywhere.**
- The search index was kept in memory in M3, because opening many small files is slow on Windows. **Any speed number in M6 must say whether the index was in memory or on disk.**

**Result of the replay (2026-12-25, version `c08456a`, runs/m3/replay):** 0 differences in 50,000 answers with 10,000 products and in 30,000 answers with 100,000 products. Details: docs/CORRECTNESS.md, step 6.

| Counted before the replay | 10,000 products | 100,000 products |
|---|---|---|
| Queries with at least one matching product, of 5,000 | 4,889 | 4,953 |
| The same after the filter | 4,220 | 4,450 |
| Products without a brand | 547 | 5,616 |
| Filtered text lists with fewer than 100 matches | 2,885 of 3,207 | 2,555 of 3,226 |
| Filtered vector lists with fewer than 100 matches | 2,380 of 3,207 | 2,318 of 3,226 |

**Consequence for M6:** most filtered lists are short, because real brands have few products. In M2, a simulated category held about 5% of the products. For a short list, every change of a matching product deletes the entry. So the savings of D14 cannot be assumed for real brands. They have to be measured in M6.

### Decision B: how long may a statistics epoch be? — rules, written 2026-12-25 before any run
**Status: approved by the student on 2026-12-25**, with the 5% limit and the 1,000-change line.

**Question.** Long epochs are good for the cache, because every new epoch makes all stored answers useless at once. But the longer an epoch lasts, the older the word counts are that BM25 uses. After how many product changes does this change the top 10?

**What is measured**
- An epoch starts, and its statistics are frozen. Then product changes follow, one at a time.
- At a checkpoint, each query is answered twice by Lucene, on the same live products: once with the frozen statistics, once with statistics counted at that moment. Both answers are the final top 10 after RRF (`K = 10`, `L = 100`, constant 60). The cache takes no part.
- An answer **differs** if the 10 product IDs or their order are not the same. Reported beside it: how often the IDs differ, and not only the order.
- **First difference** of a query: the first checkpoint at which its answer differs. Reported: the earliest one, the median, and how many queries never differ. In the median, a query that never differs counts as later than the last checkpoint.
- **Drift** at a checkpoint: the share of queries whose answer differs at that checkpoint. A difference can also disappear again, so drift and first difference are both reported.
- **Longest good epoch:** the last checkpoint up to which the drift is at most 5% at every checkpoint. If the drift is above 5% at the first checkpoint already, the value is 0. The median over the seeds decides; the worst seed is reported.
- A median of an even number of values is the lower one of the two in the middle, so the shorter epoch. (Fixed before the first run.)

**Changes**
- The shares are those of D9: BALANCED (25% inserts, 25% deletes, 40% prices, 10% texts) and PRICE_HEAVY (10%, 10%, 75%, 5%). Price changes count as changes, although they do not alter the statistics. Epochs are counted in the same way. The product to change or delete is chosen at random, and new prices follow the rule of D9.
- Two kinds of new texts:
  - **SAME:** new texts are chosen at random, so they are like the old ones.
  - **NEW COLLECTION:** all new texts come from one topic. This is the harder case, because the counts of a few words grow quickly.

**Data 1: the small catalogue** (24 invented products). It tests the program and gives a first view. **It decides nothing:** one change there touches 4% of all products.
- 40 queries of 1 to 4 words, written by hand with their vectors, and committed before the run. 20 have no filter, 10 a brand, 10 a price range.
- 240 changes. Every change is a checkpoint, so the first difference is exact.
- Insert: a copy of a catalogue product with a new ID and price, in which one word is replaced by a random word of the catalogue. Text change: one word is replaced, the vector stays. NEW COLLECTION: the copied products all have one brand, chosen by the seed.
- Seeds 301 to 310.
- Details fixed before the run:
  - An inserted copy has the price of its product, changed by the rule of D9. It keeps the brand of the filter, even if a brand word in its text is the word that is replaced.
  - Every different word of the 24 product texts is equally likely as the new word.
  - NEW COLLECTION limits only which products are copied. Text changes are the same in both kinds.
  - If no product is left, the next change is an insert, as in D9.

**Data 2: ESCI** (after step 6), with 10,000 and with 100,000 products. **This decides.**
- 1,000 queries, chosen by the seed from the 5,000 of the replay. Each counts once. Brand filter for 50% and price filter for 30%, as in M2.
- 10,000 changes. Checkpoints after 1, 2, 5, 10, 20, 50, 100, 200, 500, 1,000, 2,000, 5,000 and 10,000 changes. So a first difference is known only as "at or before this checkpoint".
- 5,000 further ESCI products are set aside for new texts. An insert takes the next one. A text change gives a product the text, vector and brand of the next one; ID and price stay. NEW COLLECTION: they are used in the order of their distance to one of them, chosen by the seed, nearest first.
- Real are products, queries and vectors. Simulated are prices, filters and all changes.
- Seeds 311 to 315. The expected time is reported before the run. If it is more than 1 hour, the student decides first.
- Details fixed before the run (approved run, 2026-12-25):
  - The catalogue at the start is the first 10,000 or 100,000 products of the replay. The seed gives the prices, the filters, the order of the IDs, the 1,000 queries and the changes.
  - Filters are drawn as in the replay. So fewer than 50% of the queries have a brand filter.
  - NEW COLLECTION starts with one of the 5,000 products set aside. The others follow by their vectors, the most similar one first.
  - The three outcomes below are computed by the program (`EsciDrift.decide`), which was committed before the run.

**How long an epoch must be for the cache.** This is arithmetic on the saved D14 report (`simulator/needed_epoch_length.py`), done before the measurement:
- It assumes the worst: after each new epoch, all 5,000 queries are searched again, and only small entries only pays for epochs.
- Small entries only then still win 4 of 8 cells, the limit for "go", if an epoch lasts at least 614 changes with 10,000 products and 873 with 100,000. The next checkpoint above both is **1,000**.

**What the result means**
- **No danger:** the longest good epoch is at least 1,000 changes with SAME and with NEW COLLECTION, for both sizes and both change mixes. The default epoch length becomes the smallest of these values.
- **Danger only for new collections:** SAME reaches 1,000 everywhere, NEW COLLECTION does not. The default epoch length is the smallest value of SAME. The README names the limit.
- **Danger:** SAME does not reach 1,000 everywhere. Then the savings of D14 do not hold for a cache with exact statistics epochs of that length. The work stops, and the student decides what follows before M4.
- In every case the cache stays exact: within an epoch it returns what a fresh search returns. Drift is a question of ranking quality, not of correctness.
- **D14 stays as it is:** its rules, numbers and verdict. No limit above is changed after a result is known.

**Limits of this measurement.** The 5% limit is a choice, not a law. Every query counts the same, although popular ones matter more. Changes are simulated, because ESCI has none.

**Result on the small catalogue (2026-12-25, version `1d43e2f`, runs/m3/drift-small). It decides nothing.** Simulated changes on 24 invented products, 40 queries, seeds 301 to 310:

| Change mix, new texts | Longest good epoch: median | Worst seed | Queries that differ after 240 changes | Other products, not only another order |
|---|---|---|---|---|
| BALANCED, SAME | 121 | 45 | 4.0% | 0.0% |
| BALANCED, NEW COLLECTION | 59 | 31 | 5.3% | 1.0% |
| PRICE_HEAVY, SAME | 209 | 78 | 2.5% | 0.0% |
| PRICE_HEAVY, NEW COLLECTION | 218 | 100 | 3.3% | 0.8% |

240 was the highest possible value. The numbers cannot be carried over to 10,000 products: here, 240 changes are ten times the catalogue. The program works, and the ESCI data can be measured with it.

**Result on ESCI (2026-12-25, version `801f3c8`, runs/m3/drift-esci). This decides. Outcome by the rules above: DANGER.**
Real products and queries; simulated prices, filters and changes. 1,000 queries for each of the seeds 311 to 315. The search index was on disk.

| Products | Change mix, new texts | Longest good epoch: median | Worst seed | Differ after 1,000 changes | Differ after 10,000 | Other products after 10,000, not only another order |
|---|---|---|---|---|---|---|
| 10,000 | BALANCED, SAME | **200** | 200 | 9.12% | 17.48% | 4.40% |
| 10,000 | BALANCED, NEW COLLECTION | **200** | 100 | 9.52% | 19.06% | 5.38% |
| 10,000 | PRICE_HEAVY, SAME | **500** | 500 | 6.10% | 15.18% | 3.94% |
| 10,000 | PRICE_HEAVY, NEW COLLECTION | **500** | 200 | 6.82% | 16.64% | 4.54% |
| 100,000 | BALANCED, SAME | 10,000 | 5,000 | 1.12% | 4.60% | 1.10% |
| 100,000 | BALANCED, NEW COLLECTION | 10,000 | 5,000 | 1.48% | 4.92% | 1.24% |
| 100,000 | PRICE_HEAVY, SAME | 10,000 | 10,000 | 0.72% | 2.62% | 0.56% |
| 100,000 | PRICE_HEAVY, NEW COLLECTION | 10,000 | 10,000 | 0.94% | 2.96% | 0.80% |

- SAME does not reach 1,000 changes everywhere: with 10,000 products it reaches 200 and 500. That is the third outcome. There is no default epoch length.
- With 100,000 products every median is 10,000, the last checkpoint. The true value may be higher.
- So the savings of D14 do not hold for a cache with exact statistics epochs of 200 or 500 changes on 10,000 products. **The work stops here. The student decides what follows before M4.**
- D14 keeps its rules, its numbers and its verdict. The cache stays exact in every case.
- A second calculation from the 40 raw files gave the same medians and the same outcome.

**What follows (decided by the student on 2026-12-25, after the result)**
- The outcome stays DANGER. No rule, limit or number above is changed, and D14 stays as it is.
- **The claim is narrowed.** The savings of small entries only are claimed for large catalogues (100,000 products), not for 10,000 products.
- **Default epoch length for 100,000 products: 10,000 changes.** This applies the rule "the smallest of these values" to the four cells with 100,000 products. The rules above give no default when the outcome is DANGER, so this is a decision of the student and not an outcome of the rules. The student confirmed it on 2026-12-25 when approving M3. 10,000 is also the longest epoch that was measured. Longer epochs are not covered.
- With 10,000 products and epochs of 200 changes (BALANCED) and 500 changes (PRICE_HEAVY), small entries only win 3 of 8 cells in the worst case of `simulator/needed_epoch_length.py`. With 100,000 products and 10,000 changes they win 7 of 8.

### Changes after the attack at the end of M3 (2026-12-25)
An independent review got the code and the claim, but not our documents, and tried to break the claim. It succeeded twice. docs/CORRECTNESS.md, "M3, step 7", has the details. These rules are new. None of them changes a rule or a number of D9, D14 or decision B.

- **A query must have a text score that does not depend on the order of adding its words.** The sum of the BM25 weights of its words must be below 2^53 times the smallest unit of these weights (`LuceneScoring.requireExactSums`). Otherwise the search refuses the query with a clear error. Reason: Lucene and the cache add the words in another order. The rule can refuse only queries that mix words of nearly every product with many rare words. With 100,000 products, a word that every product has allows about 180 rare words next to it. The longest ESCI query has 25 words.
- **If scoring fails during a change, the cache deletes every entry,** counts the change as applied, and passes the error on. Before, it kept every entry and the change could be repeated. That was wrong if another change came in between.
- **Every vector in a catalogue has the same length,** also the vector of a query. A query vector with NaN or with a too large length is refused, even if no product matches.
- Change numbers start at 1, a search needs a limit of at least 1, and the budget of a cache cannot be negative.
- A summary of decision B uses only complete runs of its own version. Outside a Git repository the programs stop, because there is no version to write down.

## D17. Database and change pipeline (M4) — plan approved 2026-12-25
The student approved the plan of M4 (`../M4_PLAN.md`, not in this repository) with three additions, which are included here. Module `pipeline`. The results are in docs/CORRECTNESS.md, "M4", and in runs/m4.

**Database**
- **PostgreSQL 18.7 started by the tests, without an install or Docker:** `io.zonky.test:embedded-postgres` 2.2.3 with zonky's binaries for this system. The brief names Testcontainers, which needs Docker. Not using it is the student's choice. The program code uses plain JDBC (`org.postgresql:postgresql` 42.7.15), so it works with any PostgreSQL.
- The binaries are unpacked into `pipeline/build/postgres` (110 MB on this computer, on D:), the database files into `pipeline/build/test-tmp`.

**Outbox: one transaction per change**
- A change writes the product row and an outbox row (number, product, old version, new version, commit time) in one transaction.
- **The number comes from a counter row, not from a PostgreSQL sequence** (brief, trap 4). A sequence hands out numbers before the commit, so number 8 can be visible before number 7, and a reader that has seen 8 skips 7. The counter row is locked until the commit, so the next writer waits. The numbers are committed in order and without gaps, and a rolled-back change also rolls back its number. The price: product writes run one at a time.
- **The old version is exact,** because it is read while the counter row is locked. A wrong old version can leave a wrong answer in the cache (D14).
- **Rule and limit: every product change must go through `ProductStore`.** A change written directly with SQL skips the outbox. The index and the cache would never see it, and the cache could return answers for a catalogue that no longer exists. Nothing in M4 detects such a change. The crash tests compare the index with the database only because they wrote every change through `ProductStore`.

**Delivery: in order, exactly once**
- One relay thread reads the outbox after the last applied number, in batches. It applies a row only if its number is the applied number plus 1. At a missing number it stops and reads again later; it never skips. A row with a number at or below the applied number is ignored. The counts of both cases are reported.
- **The last applied number is stored in the Lucene commit,** as commit data (`seq`, and the vector length). Lucene writes the commit data and the index changes in one atomic step, so after a crash the index and its number belong together.
- The index is committed after each batch, outside the lock. Changes applied after the last commit are lost in a crash. They are still in the outbox, so a restart applies them again. The database is the source of truth.
- **Without an index commit,** at the first start or after the index folder was deleted, the index is rebuilt from the `products` table. The products and the highest number are read in one `REPEATABLE READ` transaction, so they belong to the same moment.
- If scoring fails in the cache during a change, the cache deletes every entry (D16, changes after the attack). The relay counts this, and goes on: the change has already reached the index.
- Outbox rows are kept.

**One read-write lock: searches and changes take turns**
- **Rule:** one fair `ReentrantReadWriteLock`. A search holds the read lock from the cache lookup until a missed answer is stored. A change holds the write lock while it reaches the index (with the refresh of the reader) and the cache, and while a new statistics epoch starts. **No change runs during a search.**
- **The race it prevents** (brief, trap 3; D8): a miss searches the index at change 41. Change 42 reaches the index and the cache; the cache has no entry for this query yet, so it deletes nothing. Then the miss stores the answer of change 41. From then on the cache returns an answer that is too old, and maybe no later change ever deletes it. With the lock, change 42 waits until the miss has stored its answer, and is then checked against it like any other entry. A test pauses a miss at this point and shows that the change waits.
- **Limit:** changes wait for running searches, and searches wait while a change is applied. The brief's protocol with pending entries and buffered changes would avoid this waiting. It is not built.
- **Change from the plan:** the plan said that several searches can run at the same time. The cache is for one thread, so its lookups and misses also take a small lock of their own. In M4 one cache read runs at a time; only the fresh searches of the checks run beside it. **Limit: cached reads also take turns behind this small lock. M6 must measure what this costs** (the time searches wait for it, with several searching threads).
- Because this small lock is held for the whole lookup, it also makes a change wait before it reaches the cache, so the stale answer of the race would still be deleted. The read lock is still needed: a planted bug that searched without it made a search use a reader that a change had just closed (`AlreadyClosedException`), and without it the two lists of one miss can come from different index states.
- **Note for M6:** the reader is refreshed after every change. Refreshing once per batch would be faster. It is not done in M4. On this computer a refresh on disk took about 50 ms, so M4 makes no speed claim.
- Two implementation choices made the tests faster without changing what is on disk after a commit: the product store keeps its database connections (a new one took about 80 ms on Windows), and new small index segments stay in memory until the commit (Lucene's `NRTCachingDirectory`).

**Restart**
- The index opens at its last commit, or is rebuilt from the database. The outbox rows after its number are applied before any search is served. Then a new statistics epoch starts, with an empty cache. The cache is never saved, so epoch numbers may start again at 1.
- The default epoch length for 100,000 products stays 10,000 changes (D16).

**Crash tests**
- Mostly crashes forced at fixed points: a test hook throws at the n-th time a point is reached, the index writer loses everything after its last commit, and the database connections are closed. Then a new pipeline starts on the same database and index folder. Three real process kills of a second JVM complete the tests.
- After every restart: the applied number equals the highest outbox number; every product in the database is in the index with the number of the change that wrote it, and the index has no other products; every answer of the cache equals a fresh search made under the same read lock.

**Not in M4**
- The HTTP API, the metrics endpoint and the demo (M5). Speed measurements and HNSW (M6).
- Parallel changes: one relay thread, and product writes one at a time.
- Several machines, replicas or a cluster.
- The brief's protocol with pending entries and buffered changes.
- A crash of PostgreSQL itself or of the disk. PostgreSQL's durability is trusted, and the Lucene commit relies on the operating system's sync.
- Keeping the cache across a restart.
- Deleting old outbox rows.
- Changes that do not go through `ProductStore` (see above).
- Kafka, Debezium, logical replication, Redis, Flyway.

### Changes after the attack at the end of M4 (2026-12-25)
An independent review got the brief, the code and the claim of M4, but not our documents or results. It found no wrong answer, lost change or reused number in normal use, but six ways to stop the relay or the start, or to make the counts wrong. docs/CORRECTNESS.md, "M4", has the details. These rules are new. None of them changes a rule or a number of D9, D14 or D16.

- **The relay goes on after a database error.** It waits and reads again; the failed connection is closed, not kept. The number of such retries is reported. Any other error stops the relay, and the relay can then be started again.
- **The relay counts an `Error` from scoring like any other scoring failure** and goes on, as the cache already did.
- **The start refuses** a vector length other than the one in the index, and an index whose last change is higher than the database's. Both are checked before the store can write anything.
- **A query with a vector of another length is refused,** also while the catalogue is empty.
- **The number of a row is checked under the write lock,** so two callers that read the same batch apply each row once.
- A batch and an epoch length must be at least 1.

## D18. HTTP API and the Rank Lab (M5) — plan approved 2026-12-25

The plan is `../M5_PLAN.md` (outside the repository). The student approved it with four additions: the Origin and Host checks, the first load as a stated exception to D17, no TTL cache beside the cache in M5, and no download.

**Server**
- The JDK's own HTTP server (`com.sun.net.httpserver`, module `jdk.httpserver`): no download and no library. No Spring. The JDBC driver is pinned to 42.7.15, the version already in the Gradle cache (embedded-postgres asks for 42.7.14); all M5 builds ran with `--offline`.
- Answers are written by `Json` (output only, with escaping, also of `<`, `>` and `&`). Requests come as URL parameters and form fields, so the server parses no JSON.
- The server binds to 127.0.0.1 only. Each request runs on its own virtual thread, and the JDK server closes a request that has not started its answer after 20 s, or whose answer takes longer than 20 s to send (changed after the attack, see below). **Limit:** no login and no HTTPS. It is a local demo.
- **Host check (student's addition):** every request must name `127.0.0.1` or `localhost` with this port in its `Host` header, or it gets 403. Otherwise a web page on another site could reach the server through a DNS name that points to 127.0.0.1.
- **Origin check (student's addition):** POST and DELETE must carry the `Origin` of this server (`http://127.0.0.1:<port>` or `http://localhost:<port>`), or they get 403. A missing Origin is refused too: browsers always send one with these methods. So another site cannot change products from the user's browser. Reads need no Origin.
- The page loads only its own three files (`Content-Security-Policy: default-src 'self'`, no inline script, no framing). Text from the server is set with `textContent`, never as HTML.
- Refused requests: a body over 4 KB (413), a body that is not form-encoded (415), a parameter given twice (400), an unknown path (404), a wrong method (405 with `Allow`). Every refusal by the API is a JSON object `{"error": ...}` with a clear message. **Limit:** a request the JDK server cannot parse (a broken request line, header or URI, a bad `Content-Length`, an unknown transfer coding) is refused by the JDK server itself, with its own short HTML page (400, or 501 for the transfer coding), before the API sees it; very large headers close the connection without an answer. These refusals are not counted in `refusedRequests`. An error inside the engine gives 500 with its reason, is counted in the metrics (`serverErrors`), and the server goes on.

**Endpoints:** `/api/search`, `/api/explain`, `/api/suggest`, `/api/brands`, `POST /api/products/{id}/price`, `DELETE /api/products/{id}`, `POST /api/products/add`, `/api/products/set-aside`, `/api/changes/recent`, `/api/metrics` (hits, misses, lag, applied and database change number, epoch, cache emptied because scoring failed, scoring failures, duplicates ignored, gaps waited, relay retries, whether the relay stopped, refused requests, server errors), and `/` for the Rank Lab.

**Rules for the answers**
- Search and explain take the read lock of D17. Explain makes the cached answer, both lists and their fusion under **one** read lock, so all come from one index state; the page shows whether the cached answer equals the fresh fusion. It must always be equal.
- The two list searches of explain are not counted as hits or misses: the metrics count only what the cache did.
- Products are shown from stored fields of the Lucene index (text, price and brand are now stored), so they come from the same index state as the lists, not from a newer database row.
- The cached answers a change deleted are counted by the cache's own removal listener (`Removal.CHANGED`), not by a second count. A change whose scoring failed is shown as "cache emptied".
- Queries: only the 5,000 ESCI queries can be searched, each with the vector computed in M3. **Limit: M5 runs no embedding model**, so another query text is refused (400), and product texts cannot be changed.

**Changes go through `ProductStore` (the D17 rule)**
- Reprice, delete and add are each one transaction (`reprice`, `deleteExisting`, `insertNew`). The current version is read after the counter row is locked, so a product deleted meanwhile is not brought back, and a product cannot be added twice. A change that does not fit the current version is refused with 409, and nothing is written.
- Only the 5,000 products set aside in M3 (rows 100,000 to 104,999, ID = row + 1) can be added: their vectors exist. The form field is `id`, not `row` as in the plan.

**The first load: an exception to D17 (student's addition)**
- `ProductStore.loadInitial` writes the products with change number 0 and **without outbox rows**, in one transaction. It is the only write without an outbox row. **It is allowed only into an empty store at change 0:** it locks the counter row and checks both, and otherwise refuses and writes nothing. The index is then built from a snapshot, as after any start without an index (D17).
- At a first start the demo refuses to go on if the index folder already holds an index: an index without its database may come from another one.

**Real data**
- The 100,000 ESCI products of M3 (rows 0 to 99,999, ID = row + 1) and the 5,000 queries. Prices are simulated by the rule of M3 with seed 402; brand filters as in M3 (D16). The savings claim of M3 is only for this size.
- The demo's PostgreSQL is the embedded one of the tests, with its files in a state folder on D: (outside Git), bound to 127.0.0.1.
- **Durability (student's addition after M5):** `fsync` and `synchronous_commit` are **on** for the Rank Lab server, so a committed change survives a crash of the computer. The M4 and M5 tests use the library's defaults (both **off**). That is fine for them: they kill only the Java process (the crash points, and `destroyForcibly` of a second JVM in the kill test), never PostgreSQL or the computer, and a running PostgreSQL keeps every committed transaction without fsync. So the tests show nothing about a power loss.
- **Limit (until M7; replaced by D20, section 1, which gives it a password):** this PostgreSQL accepts local connections without a password (embedded-postgres sets up `trust`). Any program on the same computer could change products directly and skip the outbox (the limit of D17). Run the demo only on your own computer.

**Not in M5**
- A live embedding model (see above).
- From the brief's Rank Lab: the guided A, B and N story, a TTL cache beside the cache that turns visibly stale (the student's decision: maybe in M7), and live counts of stale answers.
- Login, HTTPS, rate limits.
- Speed measurements and HNSW (M6). The cost of the small cache lock (D17) is measured in M6.
- A start of the demo without the real data, except with `--small` (the hand-written catalogue).

### Changes after the attack at the end of M5 (2026-12-26)
An independent review attacked what is new in M5. It got the brief, the claims and the code, not these documents, the results or the planted bugs. Two findings, both of the claim that nothing makes the server stop answering:
1. **Fixed.** Four connections that send half a request, or a GET that announces a body and never sends it, took all 4 threads of the first build, with no time limit: nobody got an answer until those connections closed. Now each request runs on its own virtual thread, so a slow client holds only its own thread, and the JDK server closes a request after 20 s (`sun.net.httpserver.maxReqTime` and `maxRspTime`). The limit must be longer than a search can wait for the read lock, because the JDK server counts that wait too. A first try with a 2 s limit and the 4 threads failed for that reason: it also closed a normal request that waited for a free thread.
2. **Claim narrowed, not fixed.** Malformed HTTP gets the JDK server's own HTML refusal, not a JSON error (see "Refused requests" above). Another HTTP parser would be needed to change this. The server goes on answering after each one; a test checks that.
Two planted bugs were added for the fix.

## D19. Measurements on the real system (M6) — approved 2026-12-26, before any code or run
**Status: approved by the student on 2026-12-26, with the changes in section 8** (written in before any code or run). They are frozen: results are reported as they come out, and no rule, seed or setting is changed after a result is seen. Every result says: real ESCI products and queries; simulated prices, popularity, traffic and changes.

### 1. Savings: list-searches per 1,000 requests
- **Data:** the 100,000 ESCI products and 5,000 queries of D16 (vectors of 384 dimensions), real brand filters by the rule of D16 (50% of the queries get a brand filter, 30% a price range), prices simulated with seed 402 as in D16. The index is built from the products at the start of each run.
- **Traffic:** as D9 and D13. Popularity Zipf α ∈ {0.9, 1.2}; 1 and 10 changes per 1,000 requests; change mix BALANCED (25/25/40/10) and PRICE_HEAVY (10/10/75/5). Inserts and text changes take products set aside in D16. These are the 8 realistic cells of D9. 20,000 warm-up requests, then 200,000 measured requests.
- **Seeds 501 to 505**, fixed now, never used before. Seed 500 is for development and timing only and is never reported as a result.
- **Strategies:** no cache; TTL with the 16 values of D9; delete-affected; small entries only. The code of the simulator is used as it is, on the real index; only the backend is new.
- **Budget:** the main budget of D14, 7,920,000 counted bytes, with the memory model of D14 (384 dimensions). Real entries have as many terms as the real query, so fewer or more entries fit than in D14.
- **Epochs:** a new statistics epoch after 10,000 changes (D16). A run has at most 2,200 changes, so **no epoch ends inside a run.** The cost of epochs is therefore added by arithmetic: every cache that stores scores (delete-affected, small entries) loses every entry at each new epoch, at most 2 list-searches per stored entry. The bound added is 2 × E × r / 10,000 list-searches per 1,000 requests, with E the entries at the end of the run and r the changes per 1,000 requests (for example 9 with 4,500 entries at r = 10). TTL does not store scores and gets no addition.
- **Stale answers:** an answer is stale if it differs from a fresh search at the same moment. A TTL setting qualifies if at most 1% of its measured answers are stale (D9). The best TTL is the qualifying one with the fewest list-searches.
- **The fresh answer:** a full search for every read of every strategy would take days. So the fresh lists of each query are kept by an exact helper: it searches Lucene again for a list only when a change could have changed that list (the rule of delete-affected, without a memory limit). The helper's lists are compared with a full Lucene search, every score bit for bit, **at every read during the first 2,000 measured reads of each run, and at every 100th read after that.** **One difference stops the run,** and it is reported. A test compares the helper with a full search at every read on a smaller catalogue.
- **Conditions per cell (median of the 5 seeds), as in D9 and D14,** for small entries only:
  - **C1:** at least 30% fewer list-searches than the best qualifying TTL; if no TTL qualifies, than no cache.
  - **C2:** at least 30% fewer list-searches than delete-affected.
  - Both are computed with the epoch addition above. They are also reported without it.
- **Outcome, about the README claim "savings only for 100,000 products":**
  - C1 and C2 hold in at least 4 of the 8 cells: **the claim holds on real products and queries.**
  - In 1 to 3 cells: **the claim is narrowed** to those cells.
  - In no cell: **the claim is withdrawn** for real products.
- **Reported beside it:** median and min–max of every strategy, the stale rate of every TTL value, hits, list-searches by cause (first read, evicted, changed), entries at the end, and the time of each run.

### 2. Short brand lists
- A query is **short** if its text list or its vector list (with the filter) has fewer than 100 matches when it is read.
- For small entries only and for delete-affected, report: the share of reads that are short; the share of list-searches that are short; and of the searches caused by a change, the share that are short. Also the number of short queries at the start (D16 counted 2,555 of 3,226 filtered text lists).

### 3. Speed of one search
- The pipeline of M4 with PostgreSQL and the index **on disk** (`FSDirectory` under `NRTCachingDirectory`, as in the Rank Lab), 100,000 products, in-process (no HTTP).
- The traffic of cell α = 0.9, no changes, seed 500. 20,000 warm-up reads, then 50,000 measured reads. Hits and misses timed apart: median, p95, p99.
- Run twice: as the Rank Lab runs (no vector module), and with `--add-modules jdk.incubator.vector`. Both are reported; neither is chosen after the result.
- Reported with: the computer (13th Gen Intel Core i7-1360P, 16 logical processors, 15.6 GB, SSD, Windows 11), JDK 25.0.5 (Temurin), heap `-Xmx1g`. The file cache of Windows is warm after the warm-up; a cold start is not measured.

### 4. The cache lock (D17)
- 1, 2, 4 and 8 reader threads, each running the traffic of cell α = 0.9 (seed 500), for 30 s after 20 s of warm-up. Three repeats, the median is reported.
- Two kinds of traffic: the normal one (hits and misses), and **hits only** (the 1,000 most popular queries, all in the cache before the start). Hits only shows the lock best.
- Each without changes, and with 10 changes per second through `ProductStore` and the relay (BALANCED mix). With changes, "hits only" cannot stay hits only; it is reported as it comes.
- Reported: searches per second, hits per second, median and p99 time per search. The processor has performance and efficiency cores, so the scaling is not linear for that reason alone.

### 5. Memory per cache entry
- Fill the cache with small entries for the most popular queries until the main budget is full, and measure the used heap after repeated full garbage collections, before and after. Bytes per entry = difference / entries. Three repeats.
- The same for delete-affected entries.
- Compared with the counted bytes of the D14 model for exactly these entries. No library is downloaded for this.

### 6. Reader refresh
- The pipeline refreshes the index reader after every change (D17 note). Measure on a copy of the index on disk, with 2,000 changes (BALANCED): time per change for the index update, the refresh and the cache, with a refresh after every change.
- **The pipeline is not changed in M6.** A comparison with a refresh after every 10 and every 100 changes was planned and was **dropped by the student to save time.** (A refresh once per batch would also let a search miss changes that are already applied, so it would need new rules first.)

### 7. Not in M6
- **HNSW** or any approximate vector search: it can miss products that an exact search finds, so a cached answer could no longer be compared with a fresh one bit for bit. The exactness claim would break.
- D10 (adaptive spare entries) and the eager refill of D6: the chosen design has no spare entries.
- Passwords for the demo database (decided for M7), the TTL cache beside the Rank Lab, a live embedding model: possibly M7.

### 8. Changes by the student at approval (2026-12-26), and the run rules
**Changes**
1. The helper check at every read during the first 2,000 measured reads of each run, besides every 100th read (section 1).
2. Reader refresh: only the time per change of the current pipeline; the batch comparison is dropped (section 6).
3. The attack on the code covers only the helper and the counting, about 45 minutes.
4. One harness measures speed, the lock and memory (sections 3 to 5).
5. The demo database password stays for M7.

Every number above stays as approved: 5 seeds (501 to 505), 200,000 measured requests, 16 TTL values, 8 cells, 3 repeats, and all helper checks.

**Before the 40 runs. All must pass, then the student is asked, and the runs start only on the word "start".**
- a. The helper equals a full search at every read in a test on 10,000 ESCI products, and its planted bugs are all caught.
- b. The decision program for C1, C2 and the outcome is written and tested on made-up results, before any real result exists.
- c. A timing run on seed 500, one cell. Its time and the estimate for the 40 runs are reported.
- d. Parallel check: seed 500 once alone and once beside a second run. Every counted number must be the same.
- e. Everything is committed, and the working tree is clean.
- f. The program is built once and copied to a fixed folder outside the repository (as for D9 and D14). The 40 runs use only this copy, so code written during the night cannot change them. Each run records the commit and refuses to start if the copy does not match it.
- g. Free disk space on C: and D:, and free memory, are reported. Results go to D: only.

**During the 40 runs**
- 2 runs at a time, or 3 if free memory stays above 1 GB, each with a fixed heap limit.
- Each run writes its own result folder when it is complete. After a stop, a restart skips finished runs and repeats only the unfinished ones.
- A log file records the start, end and result of each run, and the free memory.
- If the helper check fails in any run, all runs stop and it is reported: then every number would be wrong.
- If free memory falls below 700 MB, no new run starts until it rises again.
- Meanwhile the code for sections 3 to 6 may be written and tested, but no timed measurement runs until the 40 runs are finished. The fixed copy is not touched.
- On "pause": the running runs finish or are stopped cleanly, and it is said which are done.

**After the 40 runs**
- Check: 40 result folders, each complete, one commit, no helper failure, no stale answers for the exact strategies. Then the decision program runs.
- Then the speed, lock and memory runs on a quiet machine, section 6, the attack, the documents. The milestone stops with the report, before pushing.

### 9. How the savings runs are built (written before any run, 2026-12-26)
Implementation choices, as D15 is for D14. They change no rule, seed or setting of sections 1 to 8.
- **Module `measure`**, with the classes in the packages `hybridcache.sim` and `hybridcache.search`, because the strategies and the replay code are package-private there. No other module is changed. The strategies (no cache, TTL, delete-affected, small entries only) are the simulator's classes, unchanged.
- **The exact helper** (`LuceneExact`) is the kept-list rule of the simulator's backend (`SimBackend`), over the real Lucene index: each list is kept at depth D + 1 = 111 and searched again only when a change could alter it. A new statistics epoch drops every kept list. The check compares both kept lists of the query with a full Lucene search of the same depth, every score bit for bit, **after** the fresh answer of that read is made (so the lists that were used are the ones checked). It also runs at every 100th read of the warm-up, as in the simulator.
- **The loop** (`M6Simulation`) is a copy of the simulator's loop with the check above and the short counts. A test shows that it gives the same counts as the simulator's loop on the same events.
- **The catalogue** is that of D16: `EsciReplay.start` with seed 402 (product IDs, prices, filters), the first 100,000 rows, products set aside from row 100,000. The run seed s drives only the traffic, with the random streams of the simulator's workload: changes from stream 2, arrivals and popularity draws from stream 3, the order of popularity from stream 6 (a shuffle of the 5,000 queries).
- **TTL** gets the main budget (section 1) with `stopOnEviction`, and is marked budget-independent, as in D14 (where it had the smallest budget): a TTL entry holds only the top K, so all 5,000 queries fit, an eviction stops the run, and without evictions the budget changes nothing.
- **Short** (section 2): a read is short if, at that read, the helper's text or vector list of the query (depth 111, with the filter) has fewer than 100 entries. For each strategy the run counts the short reads, the list-searches made at short reads, and those of them caused by a change (cause "invalidated"). The short queries at the start are counted over all 5,000 queries before the warm-up; this fills the helper's lists, and the strategies, which count their own searches, are not affected.
- **No epoch inside a run:** small entries only stops the run if an epoch ends (the code of the simulator), and the decision program refuses such a run.
- **The index** is on disk: `FSDirectory` under `NRTCachingDirectory` (5 MB, 60 MB), in `D:/Projects/Project-1/.tmp/m6-index/<run>-index`, deleted after a complete run and rebuilt from the start after a run that stopped.
- **The fixed copy and the driver:** `measure/make_fixed_copy.py` builds the program from a clean commit into `D:/Projects/Project-1/m6-program/<commit>/` with a manifest of the commit and the SHA-256 of every jar, and makes the files read-only. `run_m6.py` runs from there with `-Xmx1500m` per run. Results go to `D:/Projects/Project-1/m6-runs/`.
- **The decision program** (`DecisionM6`) works in whole numbers: list-searches times 10,000,000, so the epoch addition 2 × E × r / 10,000 per 1,000 requests becomes 2 × E × r × 200,000 exactly. The median of 5 values is the third. It was tested on made-up results before any real result existed.
- **Test seeds** are 600 and up; they are never results.

### 10. Result of section 1 — 2026-12-26: HOLDS
The 40 runs (seeds 501 to 505, 8 cells) ran from the fixed copy of commit 3090c8a from 10:06 to 12:33. All 40 are complete, all of one commit; the helper never differed from a full search; the exact strategies gave no stale answer; no epoch ended in a run. The decision program of section 9 then gave, unchanged: **C1 and C2 hold in 8 of the 8 cells, with the epoch addition and without it. The claim "savings only for 100,000 products" holds on real products and queries.** Real ESCI products and queries; simulated prices, popularity, traffic and changes. Files: runs/m6/savings, runs/m6/savings-decision.txt, runs/m6/savings-log.txt.

List-searches per 1,000 requests, medians of 5 seeds (small entries only and delete-affected with the epoch addition):

| Cell | No cache | Best TTL (≤ 1% stale) | Delete-affected | Small entries only | Small / best TTL | Small / delete-affected |
|---|---|---|---|---|---|---|
| α 0.9, 1 change, BALANCED | 2,000 | 76.0 (TTL 100,000) | 356.8 | 48.0 | 0.63 | 0.13 |
| α 0.9, 1 change, PRICE_HEAVY | 2,000 | 76.0 (TTL 100,000) | 356.7 | 47.2 | 0.62 | 0.13 |
| α 0.9, 10 changes, BALANCED | 2,000 | 299.3 (TTL 20,000) | 363.8 | 77.4 | 0.26 | 0.21 |
| α 0.9, 10 changes, PRICE_HEAVY | 2,000 | 148.8 (TTL 50,000) | 362.4 | 64.6 | 0.43 | 0.18 |
| α 1.2, 1 change, BALANCED | 2,000 | 65.3 (TTL 100,000) | 98.7 | 31.9 | 0.49 | 0.32 |
| α 1.2, 1 change, PRICE_HEAVY | 2,000 | 65.3 (TTL 100,000) | 98.5 | 30.1 | 0.46 | 0.31 |
| α 1.2, 10 changes, BALANCED | 2,000 | 175.1 (TTL 20,000) | 106.9 | 66.0 | 0.38 | 0.62 |
| α 1.2, 10 changes, PRICE_HEAVY | 2,000 | 104.2 (TTL 50,000) | 104.6 | 53.1 | 0.51 | 0.51 |

What this does and does not show:
- **Why small entries win over delete-affected: size, not changes.** With the same counted budget, delete-affected keeps about 2,300 entries and small entries only about 3,850 to 4,550 (median at the end). Most of delete-affected's searches are caused by evictions (about 68,000 per run at α 0.9 and 14,000 at α 1.2), few by changes (76 to 1,715). Small entries are dropped by changes more often (406 to 10,468 searches per run) but evicted far less (0 to 5,952). This is the effect of small entries known from Bai and Junqueira (SIGIR 2012), measured here on real data; it is not a new idea.
- **TTL at the end of the sweep:** in the four cells with 1 change per 1,000 requests, the best TTL is the largest value of the sweep, 100,000 (stale 0.06% to 0.31% of reads). A longer TTL might search less; the 16 values were fixed in D9 and are not extended after the result. In these cells small entries only is at 0.62 to 0.63 of the best TTL (α 0.9) and 0.46 to 0.49 (α 1.2): the smallest margins of C1.
- **The smallest margin of C2** is α 1.2, 10 changes, BALANCED: 0.62 (limit 0.70).
- **Short lists (section 2):** 58.6% (α 0.9) and 65.0% (α 1.2) of the reads are of short queries; 2,706 of the 5,000 queries are short at the start, and 2,555 of the 3,226 filtered text lists (as D16). Of the list-searches of small entries only, 24.8% to 52.8% are made at short reads; of delete-affected, 50.6% to 54.0%. Of the searches caused by a change, 14.7% to 17.4% (small entries) and 14.8% to 19.7% (delete-affected) are at short reads.
- **Run times are not comparable before and after 10:35:25** (see the note in runs/m6/savings-log.txt): a process not of this work used about one CPU core until then. The seed-501 runs and the checks on seed 500 ran while it was running. No counted number depends on it.
- 100,000 products, 5,000 queries, one traffic model. Nothing here says anything about other catalogues, other budgets or real users.

Stated by the student after checking the 40 runs (2026-12-26):
- In the 4 cells with rate 1, the best TTL is the longest value tried (100,000). A longer TTL might search less; the 16 values were fixed in D9 and not extended. These cells have the smallest C1 margins (0.62 to 0.63).
- Correction (2026-12-26, found by docs/check_numbers.py): the smallest margins against TTL are only in the two cells with alpha 0.9 and rate 1 (0.62 and 0.63). The two cells with alpha 1.2 and rate 1 are at 0.46 and 0.49. No rule, outcome or measured number changes.
- Small entries win mostly because about twice as many entries fit in the same budget (about 4,500 against 2,300; 3,846 to 4,549 in the medians), the effect described by Bai and Junqueira (SIGIR 2012), here measured on real products and queries.
- Compared with no cache, small entries only needs 96% to 98% fewer list-searches (96.1% to 98.5% in the medians); every answer stays exact.

### 11. How sections 3 to 6 are measured (written before the timed runs, 2026-12-26)
- One program, `M6System` in module `measure`, with the modes `speed`, `lock`, `memory` and `refresh` (change 4). It runs from the repository's build at a committed, clean commit (`git describe` is written into every output), one mode at a time, with `-Xmx1g`, and with nothing else of this work running. Output and work files go to D: only.
- **The system (sections 3 and 4):** the pipeline of M4 as the Rank Lab starts it: embedded PostgreSQL 18.7 with fsync and synchronous_commit on, `ProductStore.loadInitial` with the 100,000 products, `Pipeline.start` with `Settings.defaults()` and the index on `FSDirectory` (under the pipeline's own `NRTCachingDirectory`), and the relay polling every 10 ms. In process, no HTTP. The products and queries are those of the savings runs (D16, seed 402, with the real brand filters).
- **Speed:** the time of `Pipeline.answer`, which the API calls: the top 10 with their products, from the call to its return. A hit is an answer from the cache. All values are kept; percentiles are nearest-rank.
- **Lock:** each reader thread has the popularity order of seed 500; reader 0 has the draws of seed 500, reader i > 0 its own stream (`subSeed(500, 100 + i)`). With the same draws, all readers would read the same queries at the same moment and hit the answers of each other's misses. Before every run the pipeline is closed and started again: every run starts with an empty cache in a new epoch. For "hits only", the 1,000 most popular different queries are searched after the restart and before the warm-up. The changes come from one thread through `ProductStore.upsert` and `delete`, from the BALANCED change stream, 10 per second on a fixed schedule; the relay applies them. Changes go on from run to run, so the catalogue moves by about 500 changes per run with changes.
- **Memory:** the index is built with `LuceneCatalog` on `FSDirectory`. The caches are the strategies of the savings runs, with the main budget and the counting model (384, 16), so the counted bytes are those of section 1. The cache gets a new copy of each query, in order of popularity, made after the first measurement; what it keeps of a query, its vector too, is counted for it. Used heap = the smallest of 6 readings, each after `System.gc()`. One round of both caches before the 3 repeats warms up the index and the JVM and is not reported.
- **Refresh:** the steps of `Pipeline.applyOne`, in the same order, timed one by one in the harness: the index update, `refresh()` and the cache. The pipeline's code is not changed and not called for this (section 6). The catalogue is opened as the pipeline opens it (`openForPipeline`, the same `NRTCachingDirectory`), the cache is `SmallEntryCache` with `Settings.defaults()` and is filled by 20,000 reads of seed 500 first. A commit after every 100 changes, as the pipeline's batch, is timed apart. The lock and the database are not in these steps.
- Short smoke runs with fewer reads, changes or seconds (in D:/Projects/Project-1/m6-runs/system-smoke) test the program only and are never reported. They found three faults, fixed before any timed run: the readers ran in lockstep; the cache was carried from one lock run to the next; and the memory copies were made before the first measurement, so copies the cache dropped made its bytes look smaller.

### 12. Results of sections 3 to 6 — 2026-12-26
Measured from 13:23 to 14:44 on commit ae7ed31, one mode at a time (log: runs/m6/system/log.txt; CPU load 0% to 29% at the starts). Summary: runs/m6/system-summary.txt, made from the saved files by `measure/summarize_system.py`. 13th Gen Intel Core i7-1360P, 16 logical processors, 15.6 GB, SSD, Windows 11, JDK 25.0.5 (Temurin), `-Xmx1g`, G1. Real ESCI products and queries; simulated prices, popularity, traffic and changes. The times are of this one computer; they say nothing about another.

**Speed of one answer (section 3),** 50,000 answers after 20,000 of warm-up, in microseconds:

| | Hits: median | p95 | p99 | Misses: median | p95 | p99 |
|---|---|---|---|---|---|---|
| Without the vector module (as the Rank Lab) | 280 | 707 | 1,027 | 8,296 | 120,108 | 145,961 |
| With `jdk.incubator.vector` | 356 | 653 | 870 | 8,432 | 66,234 | 69,626 |

- 48,848 of the 50,000 answers were hits and 1,152 misses: the pipeline's cache has room for 10,000 entries (`Settings.defaults()`), so after the warm-up almost every query of this traffic is in it. The miss times rest on 1,152 values.
- A hit includes loading the 10 products of the answer from the index. A miss searches both lists of 111 and stores the answer.
- With the vector module the slow misses take about half as long (p95 66 ms instead of 120 ms); hits and the median miss are about the same. Both are reported; neither is chosen.

**The cache lock (section 4),** medians of 3 runs of 30 s after 20 s of warm-up; every run starts with an empty cache:

| Changes | Traffic | 1 reader | 2 | 4 | 8 readers |
|---|---|---|---|---|---|
| none | hits only | 4,504 /s | 12,850 /s | 19,139 /s | 24,363 /s |
| none | normal | 123 /s | 123 /s | 138 /s | 133 /s |
| 10 per second | hits only | 939 /s | 4,817 /s | 8,656 /s | 13,030 /s |
| 10 per second | normal | 43 /s | 37 /s | 38 /s | 53 /s |

- **Hits scale with readers:** 5.4 times as many with 8 readers as with 1 (the processor has performance and efficiency cores).
- **Normal traffic does not scale:** misses take the cache's own lock one at a time (D17), and in a 50-second run from an empty cache most of the time goes to misses. Median times per answer grow with the readers: 0.4 ms with 1, 42 ms with 8; p99 84 ms with 1, 259 ms with 8.
- **With changes, one reader of hits gets fewer answers** (939 instead of 4,504 per second, p99 38 ms): the lock is fair, so a reader waits while a change holds the write lock, and a change takes about 46 ms (section 6).
- **With changes and normal traffic, the changes fall behind:** about 300 changes were written in each 30 s. With 4 readers 266 to 297 were applied, and 40 to 75 were waiting at the end; with 8 readers 197 to 210 were applied and 162 to 198 were waiting. A change needs the write lock and waits while misses hold read locks. With 1 and 2 readers, and with hits only, every change was applied. This is a limit of the design of D17; M6 does not change the pipeline.

**Memory per entry (section 5),** 3 repeats with the main budget (7,920,000 counted bytes):

| | Entries | Counted (D14 model) | Measured | Measured / counted |
|---|---|---|---|---|
| Small entries only | 4,547 | 1,741.6 bytes | 2,486.8 to 2,504.2 bytes | 1.43 to 1.44 |
| Delete-affected | 2,289 | 3,459.2 bytes | 6,699.7 to 6,700.7 bytes | 1.94 |

- The D14 model counts too few bytes for both: it counts the vector and the list entries, not the Java objects around them. For delete-affected it is further off (1.94 against 1.43).
- Measured, a delete-affected entry is 2.7 times a small entry; counted, 2.0 times. The savings runs used the counted bytes, as D19 fixed, and their result stands as it is. How the searches would change with a budget in measured bytes was not measured.

**Reader refresh (section 6),** 2,000 changes (BALANCED) with a refresh after every change, in milliseconds:

| Step | Median | p95 | p99 | Mean |
|---|---|---|---|---|
| Index update | 0.86 | 1.39 | 1.92 | 0.72 |
| Reader refresh | 54.0 | 69.8 | 78.3 | 44.1 |
| Cache | 0.90 | 2.51 | 3.32 | 1.12 |
| All three | 56.0 | 71.9 | 80.3 | 45.9 |
| Commit, once per 100 changes | 37.5 | 70.7 | 111.3 | 42.3 |

- The refresh is 96% of the time per change. At about 46 ms per change, the pipeline applies at most about 20 changes per second on this computer, and searches wait for each one (section 4).
- A comparison with a refresh after every 10 or 100 changes was dropped by the student to save time (section 6); the pipeline is not changed.

### Changes after the attack at the end of M6 (2026-12-26)
The attack found that the decision program did not enforce all of section 8's reasons for no verdict (runs/m6/attack-findings.md). The rules of D19 are not changed; the program now enforces them as written:
- the cell (alpha, rate, mix) and the seed of every run must be values of D19, and duplicates are found by the values;
- the checked reads must be exactly those of the schedule of section 8 (4,180 per run), not only at least 2,000;
- a missing field gives no verdict instead of an error, and so does a HELPER-FAILURE file in the runs folder;
- the manifest of the fixed copy may not list a file twice.

The 40 runs were checked against each finding: none of them has any of these faults. The fixed program, run on them, gives the same output byte for byte (runs/m6/savings-decision-after-attack.txt). The result of section 10 stands unchanged.

## D20. The finished repository (M7) — approved 2026-12-26, before any code
**Status: approved by the student on 2026-12-26**, with the optional TTL panel. Written and committed before any code of M7.

### 1. A password for the Rank Lab database (the open item of D18)
- **What zonky does:** embedded-postgres 2.2.3 runs `initdb -A trust` only when the data folder has no `postgresql.conf` yet, or when it is told to clean the folder. The Rank Lab never cleans it. So `pg_hba.conf` is written once, at the first start, and never again. This was checked in the bytecode of `EmbeddedPostgres` (the call to `initdb` depends on `cleanDataDirectory` and on `postgresql.conf` existing).
- **First start:**
  1. PostgreSQL starts with `trust`, as now.
  2. Before anything else (before the first load, before the HTTP port opens), the server makes a password: 32 bytes of `SecureRandom`, written as 64 hex characters.
  3. It writes the password to `rank-lab-state/database-password`, sets it for the user `postgres` (`ALTER ROLE ... PASSWORD`, stored as SCRAM), changes the method of every rule in `pg_hba.conf` from `trust` to `scram-sha-256`, and reloads the configuration (`pg_reload_conf()`).
- **Every start:**
  - The server connects with the password from the file.
  - It checks that a connection without a password is refused. If it is not refused, the start stops with an error.
  - All connections of the pipeline and the store use the password.
- **A database made by M5** (its `pg_hba.conf` still says `trust`, and there is no password file) gets the same change at its next start. Its products and changes stay as they are, and it needs no new first load.
- **A database with `scram-sha-256` but no password file, or an empty one:** the start stops with a message that says which file is missing. A new password is never made silently: it could not be set without the old one.
- **What it protects:** other programs and other users of the computer that cannot read the file can no longer change products directly and skip the outbox.
- **What it does not protect:**
  - A program that runs as the same user can read the file.
  - At the very first start, between PostgreSQL starting and the reload, a local program could connect without a password. This takes milliseconds, before any product is loaded.
  - The server still listens on 127.0.0.1 only, and "run the demo only on your own computer" stays.
- **The tests of the pipeline** keep the library's default (`trust`, fsync off; D18): they start and stop their own databases.
- **Added after a security review of the first version (same day, before the end of M7):**
  - The password file is readable by its owner only: POSIX `rw-------`, or on Windows an access list with only the owner. A file with wider rights (for example one copied back by hand) is narrowed in place at the next start.
  - Only a refused login counts as "refused" (SQL states 28P01, 28000, and 08004 from pgjdbc). A server that is down does not pass the check.
  - Right after the change, every other session that was opened while the database was open is ended.
  - A login role that the Rank Lab did not make stops the start, at every start (not only the first), so a role made in the open window is found later too.
  - The owner-only rights are set when the file is made, not after. The file's owner must be the user that runs the Rank Lab (found from a file it has just made), checked before the password is read. On POSIX the state folder is made `rwx------` before the database starts.
  - At every start, other client sessions are ended, and any role other than `postgres` stops the start if it was made after `initdb` (OID 16384 and up) or can log in or has a raised right; built-in roles are known by their OID, not their name. These queries fix `search_path` to `pg_catalog`.
  - **Limit:** on Windows the state folder keeps the rights of the folder it is in; another user who can write there could change the database's files. Keep the state folder where only you can write.

### 2. The TTL panel in the Rank Lab
- **What it shows:** beside the exact cache, the Rank Lab shows what a simple TTL cache would answer for the same search, and whether that answer is stale, meaning it differs from a fresh search made at the same moment.
- **TTL: 10,000 requests**, a value of D9's sweep. It is fixed in the code and cannot be changed from the page. The clock is the panel's own count of answers: each call of `/api/explain` counts 1. With a person clicking, 10,000 is rarely reached, so after a change the TTL cache keeps showing the old answer. That is what the panel is for.
- **How it works:**
  - The TTL cache lives in the server module (`TtlPanel`). It never reads or writes the pipeline's cache, and it never answers `/api/search`.
  - It makes no search of its own: on a miss it stores the fresh answer that `explain` has already made under the read lock.
  - It holds at most one entry per query; only the 5,000 ESCI queries can be searched.
  - It starts empty at every start.
- **Added while coding:** the key includes the filter, so price bands could make keys without end. The panel keeps at most 10,000 entries; the oldest kept goes first. The TTL value is unchanged.
- **The page shows:**
  - the TTL answer and its age in requests;
  - a "stale" mark when it differs from the fresh answer;
  - since the start: how many TTL answers there were and how many were stale.
- **Never counted as a saving.** The savings of TTL caches are those of D9, D14 and D19, measured with stale rates; this panel only shows the effect.

### 3. The repository
- The file of local working notes at the root is removed from the repository with `git rm --cached`, kept on the computer, and added to `.gitignore`. The history is not rewritten.
- **Reviews:** the reviews that tried to break the code are called "an independent review" or "an attack on the code".
- **Wording only:** phrases naming who proposed a rule are shortened in D9, D14, D16 and D19, and the reason given for removing jqwik (D2) is cut to the fact of its removal. No rule, number or date changes. Hand-written note lines in two run files (runs/m5/m4-mutations-on-m5-code.txt and runs/m6/attack-brief.md) lose the name of the local notes file; no measured value changes.
- **The README** starts with one sentence on what this is, then the headline table, a screenshot of the Rank Lab, and two diagrams. The long result sections move unchanged to `docs/RESULTS.md`, and the design decisions and their trade-offs are written for an engineer in `docs/DESIGN.md`.
- **The chosen design is called "small entries only" (D14)** everywhere it is named as the result. "Shrink" is the design that was tested with it, and was not chosen.

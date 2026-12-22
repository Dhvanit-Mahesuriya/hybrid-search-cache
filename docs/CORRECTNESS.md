# Correctness

This document states what the repair core promises, why each rule keeps the promise, and what it assumes.

Credit: keeping spare entries below the top `k`, and searching again ("refill") only when the list runs short, is the technique of Yi, Yu, Yang, Xia and Chen, "Efficient Maintenance of Materialized Top-k Views", ICDE 2003. This project applies it to two lists per cached query, fused with RRF. See [RELATED_WORK.md](RELATED_WORK.md) and [DECISIONS.md](DECISIONS.md) D3.

## Terms
- `K`: results shown. `L`: entries of each list used in fusion (`L >= K`). `R`: spare entries. `D = L + R`: the most entries a list stores.
- **Rank order:** higher score first, then lower product ID. Code: `ScoredId.RANK_ORDER`.
- **Key** of an entry: its (score, product ID) pair, compared in rank order. "Above" means earlier in rank order.
- **Match:** a live product that passes the query's filter, and that the scorer scores for this list. A text match needs a shared term. Every product that passes the filter is a vector match.
- `floor`: a key. `exhausted`: true when the list holds every match.

## The invariant
For each cached query and each of its two lists:

> **I1.** The list holds exactly the matches whose key is at or above `floor`, in rank order. If `exhausted`, it holds every match.
>
> **I2.** It holds at most `D` entries.

Code: `RankedList`. The checker tests I1 and I2 after every random operation: `BruteForceOracle.checkInvariant`.

## Why the first L entries are the fresh top L
Take a list with at least `L` entries that is not exhausted. Every entry is at or above `floor` (all rules keep this), and every match missing from the list is below `floor` (I1). So no missing match can rank above any stored entry, and the first `L` stored entries are the first `L` matches of a fresh search.

If the list is exhausted, it is the full fresh list, so this holds for any length.

If the list is shorter than `L` and not exhausted, this does not hold. That is exactly when a refill is required before fusing.

## Why each rule keeps the invariant

| Rule | Code | Why I1 and I2 still hold |
|---|---|---|
| **Build:** search for `D + 1`. If at most `D` come back, keep all and set `exhausted`. Otherwise keep `D` and set `floor` to the last kept key. | `RankedList.build` | The search returns the true best matches, so every match at or above the last kept key is kept. The extra result only proves that more matches exist. |
| **Insert:** add a match when the list is exhausted or its key is at or above `floor`. | `RankedList.offer` | The set of matches at or above `floor` grew by exactly this product, and it was added. A match below `floor` is not required. |
| **Overflow:** if the list now has `D + 1` entries, drop the last, set `floor` to the new last key, and set `exhausted = false`. | `RankedList.offer` | Raising `floor` to the new last key shrinks the required set to exactly the stored entries. The dropped entry is below the new `floor`, so it is no longer required. I2 is restored. |
| **Delete:** remove the product. `floor` does not move. | `RankedList.remove` | The product is no longer a match, so the required set lost exactly this product. Nothing below `floor` became required. (Yi et al. raise the threshold here instead. See D7.) |
| **Update:** remove, then offer the new version, as one step. | `RepairingCache.repair` | Delete then insert keep I1 one after the other. If the stored entry already equals the new (score, ID) pair, nothing changes. Example: a price change that keeps filter membership. |
| **Refill:** if a list has fewer than `L` entries and is not exhausted, rebuild that list only. | `RepairingCache.refillShortLists` | Same as Build. The other list is untouched and still satisfies I1. |
| **Fuse:** RRF over the first `L` entries of each list, whenever either list changed. | `Rrf.fuse` | By the section above, these are the fresh top-`L` lists once no refill is pending. |
| **Duplicate change:** skip a change with `seq <= lastAppliedSeq`. | `RepairingCache.apply` | Applying an old change again could re-insert a deleted product. Skipping it keeps the entry equal to the catalogue after `lastAppliedSeq`. |

### Lazy and eager refill
- **Lazy (default):** a short list is refilled on the next read, before fusion. Changes keep being applied meanwhile. A short list still satisfies I1, so insert and delete stay correct. An insert can even bring the list back to `L`, and then no search is needed.
- **Eager:** the refill happens after the change that left the list short. The check runs only after the whole change, so an update never triggers a refill between its delete and its insert.

## Exact RRF
- `rrf(d) = sum of 1 / (rrfK + rank)`. Two different rank pairs can give the same value: (80, 3) and (30, 24) both give 29/1260. Their `double` sums differ in the last bit, which would order the tie by rounding noise instead of by product ID.
- The core therefore keeps RRF as a fraction (`RrfScore`) and compares by cross-multiplying `long` values with `Math.multiplyExact`, which throws on overflow. With two lists, the denominator is at most `(rrfK + L)^2`. Overflow needs `L` near a million, far beyond this project's settings.
- The checker uses its own `BigInteger` fractions, so a bug in `RrfScore` cannot hide in both.

## Scores
- A score of `-0.0` is stored as `0.0`. Otherwise `Double.compare` would rank two equal scores apart (a dot product such as `-2 × 0` gives `-0.0`).
- Scores must be finite.

## Assumptions (what M1 does not prove)
1. **Fixed scores.** A product's score depends only on the query and the product. BM25 statistics break this. M3 freezes them per epoch and rebuilds entries from older epochs.
2. **Exact search.** The backend returns the true best matches. HNSW does not; M6 measures it separately.
3. **Single thread, changes in order.** The caller applies each change to the backend, then to the cache, before the next read. Fills and refills that race with changes need the pending-and-buffer protocol (M4, D8).
4. **Same scoring path.** The cache and the backend call the same `Scoring`. With Lucene in M3 this must stay true.

## Evidence (M1)
- Golden test from the brief (`GoldenExampleTest`), both on fusion alone and through the cache.
- One unit test per rule (`RankedListTest`, `RepairingCacheTest`, `RrfTest`), including the 29/1260 tie.
- `RandomOpsTest`: 300 seeds × 250 operations × 2 refill policies = 150,000 operations. After each operation, the invariant is checked for every entry. Each read is compared with brute force. The test uses small vocabularies, 2-dimensional integer vectors, tiny price ranges, filters that match nothing, and `L` 1–5, `R` 0–3, `rrfK` ∈ {0, 1, 60}.
- `RepairProperties`: jqwik generates the operation lists (300 tries), so a failure shrinks to a short case.
- **Mutation check:** six deliberate bugs were injected one at a time. The random tests caught each one:
  1. Rejecting the floor key
  2. Keeping `exhausted` after overflow
  3. Breaking RRF ties by the higher ID
  4. Never refilling
  5. No duplicate check
  6. Skipping any product already present
- The exact-tie case is too rare for the random test, because ranks stay small. `RrfTest` covers it on fusion alone. `RepairingCacheTest.exactRrfTieThroughTheCache` covers it through the cache (L = 80). With RRF summed as doubles, that test fails. This mutation was checked.
- After every miss, the random test also checks that `floor` and `exhausted` are exactly what a fresh search implies. Without this check, a bug that only loses information (a floor set too high, `exhausted` never set) keeps reads correct but adds refills. That would distort the M2 search counts.
- **Adversarial review (independent subagent, given the brief and the code but not these conclusions):**
  - It found no sequence that breaks the claim.
  - It confirmed 3 defects, all from configuration or input values that were accepted but not handled: a huge `rrfK`, a huge `L + R`, and a category below -1. All are now rejected (D11) and kept in `RegressionCasesTest`.
  - Its probes stay in `AdversarialTest`. They cover reused product IDs, deletes of unknown IDs, -0.0 scores, old changes replayed to both the catalogue and the cache, and an update at exactly `L` entries. The random part runs 400 seeds × 300 operations × 2 policies.
  - The concerns it raised outside the claim are in DECISIONS D8 and D12.

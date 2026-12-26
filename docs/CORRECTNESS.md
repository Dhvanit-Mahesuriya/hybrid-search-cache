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
- The core therefore keeps RRF as a fraction (`RrfScore`) and compares by cross-multiplying `long` values with `Math.multiplyExact`, which throws on overflow. With two lists, the denominator is at most `(rrfK + L)^2`. A comparison multiplies values up to about `2 × (rrfK + L)^3`. `CacheConfig` limits `L` to 10,000 and `rrfK` to 1,000, so this stays below 3e12, far inside a `long` (D11).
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
Saved run: [`runs/m1-tests.txt`](../runs/m1-tests.txt).

- **Golden test** from the brief (`GoldenExampleTest`), both on fusion alone and through the cache.
- **One unit test per rule** (`RankedListTest`, `RepairingCacheTest`, `RrfTest`), including the 29/1260 tie.
- **`RandomOpsTest` (small and dense).**
  - 300 seeds × 250 operations × 2 refill policies = 150,000 operations.
  - After each operation, the invariant is checked for every entry, and each read is compared with brute force.
  - Settings: small vocabularies, 2-dimensional integer vectors, tiny price ranges, filters that match nothing, `L` 1–5, `R` 0–3, `rrfK` ∈ {0, 1, 60}.
  - It makes ties and empty lists common. But the catalogue holds only about 9 live products, so only about 9% of lists have a floor (external review). That is why the next test exists.
- **`LargeRandomOpsTest` (production-sized).**
  - Setup: one fixed seed, about 2,000 products, `K = 10`, `L = 100`, `R = 50`, 50,000 changes for each refill policy.
  - Change mix: 30% insert, 30% delete, 25% price, 15% text and vector.
  - Product IDs are random, so new products do not always lose ties.
  - Every read (25,000 per policy) is compared with brute force. The full invariant is checked on every entry every 250 changes.
  - It prints and asserts the share of non-exhausted lists (at least 50%; about 94% measured) and that refills happen.
  - Refills are few here (9 per policy). With `R = 50` and balanced inserts and deletes, lists rarely fall below `L`. The refill path is exercised mainly by `RandomOpsTest` (971 lazy and 1,794 eager refills).
- **Tightness after a build.** After every miss, `RandomOpsTest` checks that `floor` and `exhausted` are exactly what a fresh search implies. Without this check, a bug that only loses information (a floor set too high, `exhausted` never set) keeps reads correct but adds refills. That would distort the M2 search counts.
- **Exact ties end to end.** The exact-tie case is too rare for the random tests. `RrfTest` covers it on fusion alone. `RepairingCacheTest.exactRrfTieThroughTheCache` covers it through the cache (`L = 80`). With RRF summed as doubles, that test fails (mutation checked).
- **Mutation check.** Six deliberate bugs were injected one at a time, and the random tests caught each one:
  1. Rejecting the floor key
  2. Keeping `exhausted` after overflow
  3. Breaking RRF ties by the higher ID
  4. Never refilling
  5. No duplicate check
  6. Skipping any product already present
- **No property-testing library.** jqwik was removed because it prints a notice asking AI agents not to use it (D2). The seeded random tests remain. A failure prints its seed, and the case is kept as a permanent test.

## Reviews of M1
**Adversarial review (an independent subagent, given the brief and the code but not these conclusions):**
- It found no sequence of operations that breaks the claim.
- It confirmed 3 defects, all from inputs that were accepted but not handled:
  - `rrfK = 2,000,000` overflowed the exact comparison.
  - `L + R` near `Integer.MAX_VALUE` overflowed `D + 1`.
  - Category -2 meant "category -2" to the core but "any" to the checker.
- Inputs are now validated (D11): `L, R <= 10,000`, `rrfK <= 1,000`, category `>= -1`. The `bug_*` tests in `AdversarialTest` expect a clear `IllegalArgumentException`.
- Its probes stay in `AdversarialTest`: reused product IDs, deletes of unknown IDs, -0.0 scores, old changes replayed to both the catalogue and the cache, and an update at exactly `L` entries. The random part runs 400 seeds × 300 operations × 2 policies.
- The concerns it raised outside the claim are in DECISIONS D8 (a refill can mix states when the backend is ahead of the cache) and D12 (trusted cache key, `apply` not atomic if scoring throws, vectors not copied, late `seq` values).

**External review (AI-assisted, requested by the student):**
- It judged the repair logic correct.
- It found that `RandomOpsTest` alone rarely exercises non-exhausted lists. `LargeRandomOpsTest` was added for this.
- It required the input limits above.
- It asked for jqwik to be removed.
- It asked for the M2 workload clarifications now in D9 (query length, BM25 with frozen statistics, random IDs, the text–vector cluster link and a top-100 overlap check).

## M3, step 2: scores on Lucene
**Claim:** within one statistics epoch, the cache's score of a product equals the score of a Lucene search in every bit. This holds for live products and for old versions of changed and deleted products.

**Why it should hold:**
- Index and cache use the same analyzer, the same Lucene rounding of the length, the same scoring object and the same frozen statistics (`LuceneScoring`, `FrozenStatistics`).
- Lucene may add the word scores in another order. Each word score is a `float` and the sum is a `double`. As long as the sum loses nothing, the order does not matter. The test compares every sum with an exact one (`BigDecimal`).

**Evidence** (`ScoreBitsTest`, output in `runs/m3/step2-tests.txt`):
- 1,191,792 comparisons with 6 seeds and 3 epochs each: no difference.
- Texts of 1 to 20,000 words: no difference.
- An independent BM25 formula agrees within 1e-5, and plain Lucene agrees in every bit once no deleted copies are left. These two checks catch mistakes that search and cache share.
- 17 of 17 planted bugs are caught (`runs/m3/step2-mutations.txt`). In the first run it was 14: two bugs were missed and one did not compile. The tests had almost no words that were new in an epoch, and the deletion test had no deleted copies left in the index. Both are fixed.

**Not shown by this step:** the choice of the first 100 (step 3, below), the cache itself (step 4), and real product data (step 6). The exactness of the sum was only tested here. Step 7 found a query that breaks it, and replaced the test by a rule.

## M3, step 3: exact search on Lucene
**Claim:** both lists of `LuceneCatalog` equal the first `L` of a full sort of all live products that pass the filter, by score, then product ID.

**Why it should hold:**
- Text: Lucene itself chooses the first `L` by score and the stored product ID. The filter is a clause that adds nothing to the score, and at least one word must match.
- Vector: every live product that passes the filter is scored. A heap keeps the best `L` by the same order.
- Both lists use one filter query. It must mean the same as `Filter.passes`, which the cache uses.

**Evidence** (`ExactSearchTest`, output in `runs/m3/step3-tests.txt`):
- A tie from place 96 to place 145: the lowest IDs win. The expected IDs are written down by hand. 20 random insert orders for each list, several segments, also after an update and a delete.
- 38,400 random searches with 6 seeds equal a full sort. 7,630 of them have a tie across place 100, 3,572 of these with a filter.
- 30 of 30 planted bugs are caught (`runs/m3/step3-mutations.txt`): the 17 of step 2 again, and 13 new ones.

**Early stopping** is switched off (D16). As a trial it was switched on, and all tests still passed. So it is a precaution, not a proven need.

**Not shown by this step:** the cache itself (step 4, below) and real product data (step 6).

## M3, step 4: small entries only, in core and on Lucene
**Claim:** within one statistics epoch, every answer of `SmallEntryCache` equals a fresh search, if the caller applies each change to the backend first, then to the cache with the exact old version, before the next read.

**The move changed nothing:** the simulator now uses the code in `core`; there is no copy. The 16 runs in `runs/m2/d14-seed1` were run again with version fdca27b, one after another, each with its saved heap limit. 592 of 592 rows are the same in all 36 fields that are not measured times (`runs/m3/step4-compare.txt`).

**Evidence on Lucene** (`CacheOnLuceneTest`, output in `runs/m3/step4-tests.txt`):
- 110,000 product changes with 20 seeds. After each one, 12 queries are compared with a fresh Lucene search: no difference.
- 849,654 of these answers came from the cache. For 99,261 of them, the changed product matches a word of the query and passes its filter, and the stored answer was still right.
- Every 50 changes, a second check with its own sorting, filter and RRF agrees.
- Every third seed has room for only 8 of the 12 queries, so entries are also evicted.
- 11 of 11 planted bugs are caught (`runs/m3/step4-mutations.txt`): 9 by the random test, the other two by the hand-written tests in `core`. The 22 bugs of D14 are caught again after the move.

**Two weaknesses in the first version of the random test:** queries were read in a fixed order, so a cache with little memory never had a stored answer. And the count of answers that survived a matching change measured something else. Both were fixed before the numbers above.

**Not shown by this step:** several epochs (step 5, below), real product data (step 6), and changes that arrive while a search is running (M4).

## M3, step 5: statistics epochs
**Claim:** the claim of step 4 holds across epochs. An entry of an older epoch is never used, and within an epoch nothing but a new epoch changes the statistics.

**Why it should hold:**
- Every entry stores the number of the epoch it was searched in. A read compares it with the number of the backend. A different number counts as a miss.
- `LuceneCatalog.scoring()` always uses the statistics of the current epoch, so search and cache cannot use different ones.
- The statistics are a copy. Changes and merges alter the index, not the copy.

**Evidence** (output in `runs/m3/step5-tests.txt`):
- `EpochTest`: five small cases. A stored answer that is wrong in the new epoch is not used. A word that is new in the epoch works. The scores of 60 unchanged products do not move by one bit during 300 changes and a merge, and do move in the next epoch.
- `CacheOnLuceneTest`: 32,000 changes with 16 seeds and epochs of 1, 7, 50 and 400 changes, 9,336 epochs in total. After each change, 12 queries are compared with a fresh Lucene search: no difference. 76,816 times the stored entry was of an older epoch. 7,464 of these answers would have been wrong.
- 10 of 10 planted bugs are caught, and the 41 of steps 2 to 4 and the 22 of D14 are caught again (`runs/m3/step5-mutations.txt`).
- The simulator has one epoch per run, so its results must not change. Two runs of `d14-seed1`, one with 10,000 and one with 100,000 products, were repeated: 74 of 74 rows are the same (`runs/m3/step5-compare.txt`).

**Not shown by this step:** real product data (step 6, below), and a new epoch that starts while a search is running (M4).

## M3, step 6: real products and queries
**Claim:** the claim of steps 4 and 5 also holds on real product texts, queries and vectors.

**Evidence:** a replay of ESCI products and queries (rules in D16, output in `runs/m3/replay`, version `c08456a`). Prices, filters, popularity and changes are simulated.

| | 10,000 products | 100,000 products |
|---|---|---|
| Answers compared with a fresh Lucene search | 50,000 | 30,000 |
| **Differences** | **0** | **0** |
| Answers from the cache | 29,376 | 20,893 |
| Product changes | 5,000 | 3,000 |
| Statistics epochs | 6 | 4 |
| Entries deleted by a change / evicted / of an older epoch | 13,288 / 164 / 4,747 | 2,448 / 1,730 / 2,429 |
| Text scores checked: sum of the words exact | 2,368,963, all | 1,439,890, all |

- Every text score that search returned was also computed by the cache's scoring, and was equal in every bit.
- The longest query has 25 different words. The largest number of words that one product shared with a query, so the longest sum, was 12.
- 7 of 7 planted bugs in the replay are caught (`runs/m3/step6-mutations.txt`).

**Limits:** one seed for each size. The fresh search and the cache share Lucene's scoring; the independent checks are in steps 2 to 4. The savings were not measured here: with 1 change for every 10 reads, 10 times the highest rate in D14, the number of answers from the cache says nothing about savings.

**Not shown by this step:** changes and new epochs while a search is running (M4).

## M3, step 7: an attack on the claim
A separate agent got the brief, the code and the claim of steps 2 to 6, but not our documents, saved results or planted bugs. Its task was to break the claim. **It succeeded twice.** Each finding came with a running test and was checked against the code before anything was changed.

**Wrong answers, now fixed**

| Finding | What happened | Now |
|---|---|---|
| The order of adding | Lucene and the cache add the word scores in another order. With 990 query words on 100,000 products the sum in `double` was rounded, the two scores differed, and the cache kept a wrong answer | Such a query is refused |
| An error during a change | One query with a bad vector was stored, because no product matched it. Later changes then failed at this entry, and the cache kept wrong answers for other queries. Repeating the failed change after another one had no effect | Bad vectors are refused, and an error empties the cache |

**Why no order of adding matters now.** Lucene's score of one word is `weight - weight / (1 + x)` with `x >= 0`, computed in `float`.
- It is at most the weight.
- It is a multiple of half an ulp of the weight. If the subtracted part is at least half the weight, the subtraction is exact. If not, the result is at least half the weight, and has no smaller digits.
- So every partial sum is a multiple of the smallest such unit, and at most the sum of the weights. If that is below 2^53 units, a `double` holds it without rounding, in every order and for every product.

`LuceneScoring.requireExactSums` checks this once per search. `SumOrderTest` tests the two properties of the word score with 200,000 random cases. All 5,000 ESCI queries pass with both catalogue sizes.

**Weak tests and programs, now fixed**
- The replay compared text scores only, not vector scores. No test showed that it reports a wrong answer.
- Its check of the word sums looked at one order only.
- Two planted mistakes in the program of decision B were not caught by its tests: swapped kinds of new products, and the best seed in place of the median. The program itself was right in both places.
- The summary of decision B accepted runs of another version. All 40 saved runs have the same version, so this did not matter for the result.

**What the attack did not break:** 64,400 random changes and 429,158 answers against its own oracle, which has its own words, BM25, filter, order and RRF. 30,000 difficult texts. All 65,536 inputs of the decision rule that it tried. The drift measurement against its own oracle. A shorter version of the random attack stays as `AttackRandomTest`.

**Evidence after the fixes** (version `f66333f`)
- 238 tests pass (`runs/m3/step7-tests.txt`).
- 84 of 84 planted bugs of M3 are caught (`runs/m3/step7-mutations.txt`).
- Both replays were repeated: 0 differences in 50,000 and 30,000 answers, with the same counts as before (`runs/m3/step7`). Every vector score that search returned is now compared too.
- Decision B was repeated for seed 311: 8 of 8 runs are the same (`runs/m3/step7/drift-compare.txt`).

**The claim at the end of M3:** for one thread, if every change goes to the catalogue first and then to the cache, with the exact old version, before the next read, then every answer of the cache equals a fresh search in the same epoch, fused with RRF. Queries and products that break the input rules are refused with an error.

**Not shown yet:** changes and new epochs while a search is running, and crashes (M4). The attack did not examine the Panama vector code of Lucene, an index that already contains products when it is opened, or the simulator.

## M4: the database and the change pipeline
The rules are in docs/DECISIONS.md, D17. Every number here comes from the saved files in `runs/m4`.

**Why no change is lost or applied twice**
- The database is the source of truth. A change and its outbox row are committed together, or not at all. The numbers are committed in order without gaps, because every writer waits for the counter row.
- The index stores the number of the last change it contains in its own commit. Lucene writes both in one step. After a crash the index opens at a commit whose content and number belong together.
- On restart, every outbox row after that number is applied, in order, before any search is served. A row at or below the number is ignored, and the relay never skips a missing number.
- So after a restart the index holds exactly the changes 1 to the highest number, each once.

**Why every cached answer equals a fresh search after a restart**
- The cache is not saved. It starts empty in a new statistics epoch, after the index has caught up. Every answer it then gives was searched on that index and kept up to date by the rules of M3, with the exact old version from the outbox.
- While running, a change waits for every search that holds the read lock, and a search waits while a change is applied. So the race of the brief's trap 3 cannot happen (D17).

**Evidence**

| Test | Result |
|---|---|
| Crashes forced at 14 fixed points (database writes, relay, a miss, the start and the rebuild), 6 seeds, 2 counts each | 168 forced crashes, 294 restarts, 1,134 checks: every check passed, 27,216 cached answers equal to fresh searches ([output](../runs/m4/crash-6-seeds.txt); the same rows again after the attack fixes: [output](../runs/m4/crash-6-seeds-after-attack.txt)) |
| Three real kills of a second JVM (`destroyForcibly`) while it writes, applies and searches | After each restart the index equals the database and every answer equals a fresh search. 14, 19 and 37 changes were applied again ([output](../runs/m4/kills-and-readers.txt)); after the attack fixes 14, 22 and 33 ([output](../runs/m4/kills-and-readers-after-attack.txt)) |
| Three readers compare the cache with a fresh search while 500 changes and 13 epochs come in | 3,772 answers compared, all equal ([output](../runs/m4/kills-and-readers.txt)); after the attack fixes 4,216, all equal ([output](../runs/m4/kills-and-readers-after-attack.txt)) |
| A miss is paused between its searches and storing its answer; a change comes in | The change waits; afterwards the cached answer equals a fresh search |
| Rows delivered twice, and a row missing | Duplicates ignored, the relay stops at the gap |
| A scoring failure during a change | Counted once, the cache emptied, the relay goes on |
| 14 planted bugs | First run 11 of 14. Two tests were missing, and one planted bug was not a bug. After two added tests and a replaced bug: 14 of 14 ([first](../runs/m4/mutations-first-run.txt), [second](../runs/m4/mutations-second-run.txt)). After the attack, 5 planted bugs were added for its fixes: 19 of 19 on the fixed code ([output](../runs/m4/mutations-after-attack.txt)) |
| All tests | 268, 0 failures ([output](../runs/m4/all-tests.txt)); after the attack fixes 276, 0 failures ([output](../runs/m4/all-tests-after-attack.txt)) |

The numbers of changes applied again count work, not errors: they are changes that were in the outbox but not yet in an index commit.

**An attack on the claim of M4**

A separate agent got the brief, the code and the claim of M4, but not our documents, saved results or planted bugs. It attacked only the new parts. Each finding came with a failing test and was checked against the code before anything was changed. **It found no sequence in normal use that leaves a wrong answer in the cache, an index that differs from the database, a lost change, or a skipped or reused number.** It found six other faults:

| Finding | What happened | Now |
|---|---|---|
| An `Error` from scoring | The cache emptied itself, but the relay caught only exceptions. It stopped for good, and the failure was not counted | Counted, and the relay goes on |
| Lost database connections | When the kept connections were ended (as an idle timeout or a network reset does), the relay's next read failed and the relay stopped for good. A stopped relay could not be started again | The relay waits and reads again on a new connection. A relay stopped by another error can be started again |
| A start with another vector length | The store accepted a product that the index could never take. From then on every start failed | Refused at the start, before the store can write |
| A batch of 0 | The start read no rows and never caught up | Refused |
| A query of another length on an empty catalogue | Answered and kept; later, fresh searches refused it | Refused, also on an empty catalogue |
| Two callers apply the same batch | Each row passed the number check twice; index and cache ignored the second time, but the counts were doubled | The number is checked under the write lock |

The agent also suspected that an index kept while the database is replaced would ignore every new change as a duplicate. The start now refuses an index that is ahead of its database. `AttackFindingsTest` has a test for each finding, one for this suspicion, and one that starts a stopped relay again. All 8 tests failed on the code before the fix.

**What the tests do not show**
- A crash of PostgreSQL itself or of the disk. The Lucene commit trusts the operating system's sync.
- Changes written without `ProductStore`.
- Speed. The index of the tests is small, and on this computer a reader refresh on disk took about 50 ms.

## M5: the HTTP API and the Rank Lab
The rules are in docs/DECISIONS.md, D18. Every number here comes from the saved files in `runs/m5`.

**Why an answer of the API equals a fresh search**
- Search and explain use the pipeline of M4 and its read lock; the server adds no cache of its own.
- Explain makes the cached answer, both lists and their fusion under one read lock, so no change can come between them. The page shows whether the two are equal.
- Products are shown from the stored fields of the same index state, not from a newer database row.

**Why another web site cannot change products**
- The server listens on 127.0.0.1 only.
- The `Host` header must be `127.0.0.1` or `localhost` with this port, or the request gets 403. A page on another site that points its own DNS name at 127.0.0.1 sends its own name, so it is refused.
- POST and DELETE need the `Origin` of this server; a missing Origin is refused too. Browsers send an Origin with every POST and DELETE a page makes, so the page of this server is never refused.

**Evidence**

| Test | Result |
|---|---|
| Every search and explain on the small catalogue, for each query without a filter, with a price band and with each brand, twice | Every answer equals a fresh search; the second round comes from the cache |
| Explain checked against an independent RRF in `BigInteger`, ranks checked against both lists | Equal |
| Explain while products are deleted and added again (`ExplainDuringChangesTest`) | 3,003 answers during 12,368 changes, all equal to a fresh search of the same moment (all misses: in the small catalogue each change touches every answer) |
| Real data: 200 searches and 50 changes through the API (`server/check_real_data.py --seed 6`, 100,000 products) | 0 differences; 70 answers from the cache; the 50 changes deleted 36 cached answers; 0 server errors |
| Host, Origin, wrong method, unknown path, large or wrong body, repeated parameter, unknown query or brand, bad price, change of a missing product | 403, 405, 404, 413, 415, 400 or 409 with a JSON message; nothing written |
| The database closed under the server | 500 with its reason; the server goes on answering |
| The first load into a store with products, after a change, or with vectors of another length | Refused; nothing written |
| 20 planted bugs in the server and in the code M5 added to the pipeline (`server/mutations.py`), and 2 more for the fix after the attack | 20 of 20, then 2 of 2 caught |
| The 19 planted bugs of M4 on the changed pipeline code | 19 of 19 caught |
| Every test of every module, offline | 317 tests before the attack, 327 after its fix; 0 failures each time |
| Real data again after the fix (`--seed 7`) | 200 searches, 0 differences; 43 from the cache; 50 changes deleted 38 cached answers; 0 server errors |
| The attacker's slow-client script against the real-data server | Before the fix: no answer in 8 s with 4 slow clients. After: answered at once |

**Limits.** No login and no HTTPS. The embedded PostgreSQL accepts local connections without a password, so a program on the same computer can change products without the outbox. The page was checked by hand in one browser (keyboard only, phone width, a search, a delete and a price change); it has no automatic browser test.

**The attack at the end of M5.** A separate agent got the brief, the claims and the code (not these documents, the results or the planted bugs) and tried to break the claims. It found two breaks, both of "nothing makes the server stop answering":
- Four clients that send half a request stopped every answer, with no time limit. Fixed: one virtual thread per request, and the JDK server closes a request after 20 s. With 4 such clients a normal request is now answered at once (9 ms in `AttackTest`); a stalled request is closed after the limit (`StalledRequestTest`).
- Malformed HTTP is refused by the JDK server itself with an HTML page, not a JSON error. The claim was narrowed (D18); the test checks that each is refused and that the server goes on.
What held: answers with filters while prices cross the filter bounds and with cache hits (23,400 answers, 18,915 from the cache, all equal to a fresh search), the arithmetic and ranks of explain against the agent's own exact RRF, exact filter results over every brand and price bound, refused changes writing nothing, and the Host and Origin checks. On the real server: 2,880 explains during 40 reprices across the filter bounds, 0 differences. The agent's tests are kept in `AttackTest`.

## M6: measurements on the real system
The rules are in docs/DECISIONS.md, D19. Every number here comes from the saved files in `runs/m6`.

**Why the savings counts are of exact answers**
- The helper `LuceneExact` keeps the 111 best products of both lists of every query read, and updates them on every change without searching again unless the change can alter them. The simulator's strategies get their lists from it.
- During the first 2,000 measured reads of every run, and at every 100th read, the helper's lists are compared bit for bit with a full Lucene search. One difference stops the run and leaves a HELPER-FAILURE file.
- The three exact strategies (no cache, delete-affected, small entries only) must give the fresh answer at every read; a stale answer of one of them gives no verdict.
- The 40 runs used only a fixed copy of the program (commit 3090c8a, read-only, with the hashes of its jars). Every run checked the copy before it started.

**Evidence**

| Test | Result |
|---|---|
| Helper against a full search at every read, in 3 cells on 10,000 ESCI products, across epochs, with the D9 traffic and with the change mix (`EsciExactTest`) | Equal at every read |
| 46 planted bugs in the helper, the loop, the traffic, the cell, the decision and the fixed copy | 46 of 46 caught ([output](../runs/m6/mutations.txt)) |
| The decision program on made-up results, before any real result (`DecisionM6Test`) | Every rule and every reason for no verdict |
| The same run alone and beside a second run (seed 500) | Every counted number equal ([check](../runs/m6/checks-before-runs.txt)) |
| The 40 runs | 40 complete, one commit, no helper failure, no stale exact answer, no epoch ended, 4,180 checked reads each ([decision](../runs/m6/savings-decision.txt)) |
| Every test of every module, offline, before the runs | 368, 0 failures ([output](../runs/m6/all-tests.txt)) |

**The attack at the end of M6.** A separate agent got an export of the code without the runs (commit 436e8a7), the brief and D19, but not our documents, results or planted bugs. It attacked only the helper and the counting ([brief](../runs/m6/attack-brief.md), [findings](../runs/m6/attack-findings.md)).
- **It found no break in the helper.**
- **It broke the decision's reasons for no verdict.** Runs with a wrong alpha, rate or mix, runs without the first 2,000 checks, and a seed written another way would have been decided. A run without a rate field stopped the program. The manifest of the fixed copy could list a jar twice.
- Every finding was checked in the repository and against the 40 saved runs. **None of the 40 runs has any of these faults**: they are exactly the 8 cells × 5 seeds, each with 4,180 checked reads. All of it is fixed, with 7 new planted bugs. The fixed program gives the same decision, byte for byte: HOLDS, 8 of 8.
- The change before the first measured read is counted as warm-up in the reported number of changes, as in the frozen simulator of D9 and D14. This is kept; it changes that number by at most 1 per run and decides nothing.

**Not shown:** savings with real traffic or real changes; other catalogues, budgets or traffic models; a budget in measured bytes (the counted bytes are too low for both caches, D19 section 12); approximate vector search (not in M6).

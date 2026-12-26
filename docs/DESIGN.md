# Design notes

For an engineer reading the code: the choices that shaped it, what each one costs, and where to find it. The rules behind every choice are in [DECISIONS.md](DECISIONS.md) (D1 to D20), the proofs in [CORRECTNESS.md](CORRECTNESS.md), the numbers in [RESULTS.md](RESULTS.md).

## What "exact" means here

A cached answer must equal what a fresh search returns at the same moment, product for product and in the same order. Three things make that testable:

- **RRF without floating point.** The fused order compares the exact fractions `1/(60 + rank)`, cross-multiplied in `long` ([`Rrf`](../core/src/main/java/hybridcache/core/Rrf.java)). Ties go to the lower product ID. A `double` sum can order two products differently from one run to the next; a fraction cannot.
- **Exact lists.** The text list (BM25) and the vector list (cosine) are complete: every live product that passes the filter and matches, down to place `L = 100`, ordered by score and then by ID ([`LuceneCatalog`](../search/src/main/java/hybridcache/search/LuceneCatalog.java)).
- **Frozen statistics.** BM25 scores depend on counts over the whole catalogue. Within one statistics epoch those counts are frozen ([`FrozenStatistics`](../search/src/main/java/hybridcache/search/FrozenStatistics.java)), so a score never changes unless its own product changes. Scores of different epochs are never compared.

Every test that checks a cache compares it with a fresh search; the checker in `testFixtures` has its own RRF in `BigInteger`.

## The first design: repair (D9), a no-go

The idea (from Yi et al., ICDE 2003): keep both lists of a query, with spare entries below the top 10. When a product changes, correct the lists in place; search again only when a list runs short ([`RepairingCache`](../core/src/main/java/hybridcache/core/RepairingCache.java)).

It is exact, and it repairs well. It lost anyway. The rules, fixed before the code, asked for at least 30% fewer searches than the better of the two usual caches (TTL and delete-affected) in 4 of 8 traffic settings, for 10,000 and for 100,000 products. Repair got there once in 16 cases, and in 14 it needed more searches than the best simple cache.

**Why:** memory. A repairable entry holds two lists of 100 keys. At 100,000 products it is about 4,840 bytes against 3,440 for a delete-affected entry, so about 1,630 queries fit in the same budget instead of 2,300. The extra evictions cost more searches than repair saved. The result is frozen and was not tuned afterwards.

## The chosen design: small entries only (D14)

Shrink, the second design, kept recent answers repairable and shrank old ones to a **small entry**: only the final top 10, and for each list the key (score, ID) at place `L`, about a third of the memory. A rule fixed before its runs kept the repairable part only if it saved 30% over small entries alone in 4 of 8 settings for one size. It did in 2 at 10,000 products and in 0 at 100,000. So the code keeps **small entries only** ([`SmallEntryCache`](../core/src/main/java/hybridcache/core/SmallEntryCache.java), [`SmallEntry`](../core/src/main/java/hybridcache/core/SmallEntry.java)).

How a small entry stays exact:

- It is never edited, only kept or deleted.
- A change carries the old and the new version of the product. For each list, the entry is deleted if the old or the new key ranks at or above the stored key at place `L`, or if the list had fewer than `L` matches. Otherwise the product was not among the first `L` and does not enter them, so the top 10 cannot change.
- The rule may delete an entry whose answer would have stayed the same. That costs a search, never a wrong answer.

Storing only the answer and deleting it by comparing a score is known from web search caches: Blanco et al. (SIGIR 2010) and Bai and Junqueira (SIGIR 2012). Most of the saving here is their effect: about twice as many entries fit in the same budget (about 4,500 against 2,300 on the real index).

**Trade-off:** the deletion test needs the exact old version of every product. A lost change, or a wrong old version, could leave a wrong entry. That is why the change pipeline below stores both versions and applies every change exactly once, in order.

## Epochs, and why 10,000 products failed

Freezing the BM25 counts makes scores comparable, but the frozen counts get old. A new epoch makes every cached answer useless at once, so long epochs save searches and short ones waste them.

How long an epoch may last was measured on real ESCI products and queries with simulated changes, with a limit fixed before the run: at most 5% of the queries may get another top 10 than with fresh counts ([`EpochDrift`](../search/src/main/java/hybridcache/search/EpochDrift.java), D16).

- **100,000 products:** 10,000 changes, the longest that was measured (median of 5 seeds; the worst seed 5,000). The default epoch there is 10,000 changes.
- **10,000 products:** only 200 to 500 changes. Every change moves the counts of a small catalogue more. If each new epoch empties the cache, small entries only win 3 of 8 settings, and 4 are needed.

So the savings are claimed for large catalogues only. The cache stays exact in both cases: it equals a fresh search in the same epoch. The ranking drift is a property of frozen statistics, not of the cache.

## The outbox and one relay (D17)

Products live in PostgreSQL (embedded, no Docker). The index and the cache must see every change exactly once, in order, also after a crash.

- **One transaction per change** ([`ProductStore`](../pipeline/src/main/java/hybridcache/pipeline/ProductStore.java)): it writes the product row and an outbox row with the old and the new version. A counter row gives each change its number (`seq`), so numbers have no gaps and no two writers get the same one. This is the transactional outbox pattern.
- **One relay** ([`Pipeline`](../pipeline/src/main/java/hybridcache/pipeline/Pipeline.java)) polls the outbox every 10 ms and applies rows in `seq` order to the Lucene index and then the cache. One relay keeps the order trivial; nothing has to be merged.
- **The last applied `seq` is stored in the Lucene commit data**, in the same commit as the index change. After a crash the relay starts after that number; a change with `seq <= lastAppliedSeq` has no effect, so applying a row again is harmless.
- **A restart starts with an empty cache** and a new statistics epoch. The cache is never persisted, so it can never be older than the index.

**Trade-off:** every change must go through `ProductStore`. A change written with plain SQL skips the outbox and the cache never sees it. The Rank Lab's database therefore has a random password (D20), which keeps other users out; it does not stop a program running as the same user.

Crashes were forced at 14 points in the writes, the relay and the restart, and 3 processes were killed for real. After every restart the index equalled the database, and 27,216 cached answers equalled fresh searches.

## The read-write lock, and what it costs

A search that misses the cache reads the index, then stores its answer. If a change reaches the index and the cache between those two steps, the cache has no entry yet, deletes nothing, and then stores an answer from before the change. Nothing would ever delete it.

The fix is one fair `ReentrantReadWriteLock`: searches hold the read lock from lookup to store, the relay holds the write lock while it applies a change. The cache itself is for one thread, so it has a small lock of its own. Both were measured on one laptop with 100,000 products (D19, section 12):

| What | Measured |
|---|---|
| Cache hits only, 1 and 8 readers | 4,504 and 24,363 answers per second (with 10 changes per second: 939 and 13,030) |
| Normal traffic from an empty cache, 1 to 8 readers | 123 to 138 answers per second: misses run one at a time |
| Heavy reading with changes, 8 readers | only about 200 of 300 changes applied in 30 s; the lag is shown in the metrics |
| One product change | 46 ms on average, 96% of it for opening a fresh index reader |

Answers stay exact under all of this: they equal a fresh search of the index. What suffers is throughput for misses, and how far the index falls behind the database. A protocol that lets changes run during searches was not built.

## HNSW left out

The vector list is an exact scan of 100,000 vectors of 384 dimensions. An approximate index such as HNSW would be faster, but it can miss products that an exact scan finds. A cached answer could then differ from a "fresh" search for reasons that have nothing to do with the cache, and the central check of this project (cached equals fresh) would no longer mean anything. A search that misses the cache costs 8.3 ms at the median (p99 146 ms); that is the price of exact lists.

## The memory model

The simulator counts bytes with a fixed model (16 bytes per list entry, 384-dimension vectors). Measured on the real JVM, entries are larger: small entries about 2,490 bytes against 1,742 counted, delete-affected about 6,700 against 3,459. Both caches grow, delete-affected more, but the savings with measured bytes were not measured. A budget in measured bytes is the honest next step.

## The Rank Lab and its TTL panel (D18, D20)

The demo page uses the real pipeline on 127.0.0.1. Beside the exact answer it shows what a TTL cache of 10,000 requests would answer, and marks it stale when it differs from the fresh search. The panel never searches (it keeps the fresh answer that the page already made), never answers `/api/search`, and is never counted as a saving ([`TtlPanel`](../server/src/main/java/hybridcache/server/TtlPanel.java)).

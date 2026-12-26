<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="hybrid-search-cache: products sell out and prices change, the cached answer stays right. The animation shows a text list and a vector list that add up to one answer. A product sells out and leaves all three, and a spare entry moves up.">
</p>

<p align="center">
  <a href="https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Dhvanit-Mahesuriya/hybrid-search-cache/ci.yml?branch=main&style=flat-square&label=tests" alt="Tests"></a>
  <img src="https://img.shields.io/badge/Java-25-4a9cf0?style=flat-square" alt="Java 25">
  <img src="https://img.shields.io/badge/savings-simulated%20data-e76624?style=flat-square" alt="The savings come from simulated data">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-00b093?style=flat-square" alt="MIT license"></a>
</p>

<p align="center">
  <a href="#how-it-works">How it works</a> &nbsp;|&nbsp;
  <a href="#results">Results</a> &nbsp;|&nbsp;
  <a href="#how-the-results-are-checked">Checks</a> &nbsp;|&nbsp;
  <a href="#quick-start">Quick start</a> &nbsp;|&nbsp;
  <a href="#documents">Documents</a> &nbsp;|&nbsp;
  <a href="#prior-work">Prior work</a>
</p>

Hybrid product search asks two indexes for every query: a text index (BM25) and a vector index. It merges both lists into one answer with Reciprocal Rank Fusion (RRF). A cache can save these searches, but products change all the time, and a stored answer can then be wrong.

This project builds caches that must always return what a fresh search would return, and a simulator that measures whether they are worth building.

> [!NOTE]
> Research project in progress. The savings come from simulated data and are claimed only for large catalogues (100,000 products). The Rank Lab (below) is a local demo, not a production server.

## How it works

| Cache | When a product changes | Old answers possible? |
|---|---|---|
| Expiry time (TTL) | Nothing. The answer expires later | Yes |
| Delete affected | Every answer that the change could alter is deleted | No |
| **Repair** | The stored lists are corrected. Spare entries fill the gaps | No |
| **Shrink** | Recently used answers are repaired. Older ones keep only the answer and are deleted if the change could alter it | No |

The first two are the usual ways. Repair and shrink are the designs that this project tests. This is the life of an answer in the shrink design:

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/shrink-dark.svg">
  <img src="docs/assets/shrink-light.svg" width="100%" alt="The life of an answer in the shrink design. A new query costs 2 searches and is stored as a full entry of 5,280 bytes: both lists with spare entries. When a product changes, its lists are corrected. When memory is full, it becomes a small entry of 1,760 bytes: only the answer. A small entry is deleted when a change could alter its answer.">
</picture>

A **full entry** is repaired when a product changes. When memory is full, the full entry read longest ago shrinks to a **small entry**. The sizes are counted for vectors of 384 dimensions, as small real models use.

## Results

The rules were fixed before the code was written. A design passes only if it needs at least 30% fewer searches than both usual ways, in at least 4 of 8 traffic settings, with 10,000 and with 100,000 products.

### Repair: no-go

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/repair-dark.svg">
  <img src="docs/assets/repair-light.svg" width="100%" alt="Searches that repair needs, compared with the best simple cache, in 8 traffic settings and for two catalogue sizes. Repair wins at 0.7 times or less. It gets there once, with 0.69 times at 10,000 products. In 14 of 16 cases it needs more searches than the best simple cache, up to 6.5 times as many.">
</picture>

Each row is one traffic setting. The best simple cache is the better one of the two usual ways. An expiry time counts only if at most 1% of its answers are old. Repair had to reach the green zone in 4 of 8 rows for both sizes, and it got there once ([full report](runs/m2/decision-report/decision.md)).

**Why it lost:** an answer that can be repaired takes more memory. At 100,000 products it is about 4,840 bytes, against 3,440 for the cache that deletes affected answers. With the same memory, about 1,630 queries fit, against 2,300. The extra evictions cost more searches than repair saved.

### Shrink: go, with small entries only, for large catalogues

Shrink attacks exactly this problem: an old entry keeps only its answer and takes a third of the memory. Its 80 runs tested two designs:

- **Shrink** passed. It won in 8 of 8 settings for both sizes.
- **Small entries only** is shrink without the full entries: every answer is stored small from the start. It passed too, and it is simpler. A rule fixed before the runs keeps the full entries only if shrink needs at least 30% fewer searches than small entries only, in 4 of 8 settings for one of the sizes. It did in 2 with 10,000 products and in 0 with 100,000. So the project continues with small entries only.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/small-dark.svg">
  <img src="docs/assets/small-light.svg" width="100%" alt="Searches that small entries only need, compared with the best simple cache, in 8 traffic settings and for two catalogue sizes. They win at 0.7 times or less. That happens in 5 of 8 settings with 10,000 products and in 8 of 8 with 100,000. The best value is 0.21 times. With 10,000 products and 10 changes per 1,000 reads they win in only 1 of 4 settings, and the worst value is 1.3 times.">
</picture>

Settings won, out of 8. Only the first row decides ([full report](runs/m2/d14-report/decision.md)):

| Memory and sizes | Small entries only: 10,000 products | 100,000 products | Shrink: 10,000 products | 100,000 products |
|---|---|---|---|---|
| **Main memory budget** | **5** | **8** | **8** | **8** |
| A third of the memory | 4 | 1 | 4 | 1 |
| A tenth of the memory | 1 | 0 | 1 | 0 |
| 8 instead of 16 bytes per list entry | 3 | 7 | 8 | 8 |
| Vectors of 64 instead of 384 dimensions | 3 | 7 | 8 | 8 |

### The claim holds for large catalogues only

BM25 counts how often each word occurs in the catalogue. These counts change with every product, and then old and new scores cannot be compared. So the counts are frozen for a while, called an **epoch**. A new epoch makes every stored answer useless at once. Long epochs are good for the cache, but the frozen counts get old and change the ranking.

The savings above were simulated with one epoch for the whole run. How long an epoch may be was measured afterwards, on real products and queries (ESCI) with simulated changes. The limit was fixed before: at most 5% of the queries may get another top 10 than with fresh counts.

| Catalogue | An epoch may last | Savings claimed? |
|---|---|---|
| 100,000 products | 10,000 changes, the longest that was measured (median of 5 seeds; worst seed 5,000) | **Yes** |
| 10,000 products | only 200 to 500 changes | **No** |

- **10,000 products:** if every new epoch has to fill the whole cache again, small entries only win 3 of 8 settings, and 4 are needed. This is a worst case, calculated from the saved runs.
- **100,000 products:** the same worst case with epochs of 10,000 changes leaves 7 of 8 settings.
- Most of the differences are only in the order of the top 10. After 10,000 changes, at most 5.4% of the queries had another product in it.
- The cache itself stays exact in both cases: it returns what a fresh search returns in the same epoch.

The rules were written before the run and gave the outcome "danger" because of the small catalogue ([output](runs/m3/drift-esci/summary.txt), [rules](docs/DECISIONS.md)).

### On real products and queries: the claim holds

The savings were measured again on the real Lucene index: 100,000 ESCI products and their 5,000 queries, with real brand filters. Prices, popularity, traffic and changes are simulated, as before. The rules (D19) and the program that decides were fixed before the 40 runs. Small entries only met both conditions in **8 of the 8 settings**.

| Setting | No cache | Best TTL | Delete affected | Small entries only |
|---|---|---|---|---|
| α 0.9, 1 change per 1,000 requests, BALANCED | 2,000 | 76.0 | 356.8 | **48.0** |
| α 0.9, 1 change, PRICE_HEAVY | 2,000 | 76.0 | 356.7 | **47.2** |
| α 0.9, 10 changes, BALANCED | 2,000 | 299.3 | 363.8 | **77.4** |
| α 0.9, 10 changes, PRICE_HEAVY | 2,000 | 148.8 | 362.4 | **64.6** |
| α 1.2, 1 change, BALANCED | 2,000 | 65.3 | 98.7 | **31.9** |
| α 1.2, 1 change, PRICE_HEAVY | 2,000 | 65.3 | 98.5 | **30.1** |
| α 1.2, 10 changes, BALANCED | 2,000 | 175.1 | 106.9 | **66.0** |
| α 1.2, 10 changes, PRICE_HEAVY | 2,000 | 104.2 | 104.6 | **53.1** |

List-searches per 1,000 requests, medians of 5 seeds. Delete affected and small entries only include the cost of new epochs.

- Compared with no cache, small entries only needs 96% to 98% fewer list-searches. Every answer stays exact: it is the answer of a fresh search, checked in every run.
- Small entries win mostly because about twice as many entries fit in the same budget (about 4,500 against 2,300). This is the effect described by Bai and Junqueira (SIGIR 2012), here measured on real products and queries.
- In the 4 settings with 1 change per 1,000 requests, the best TTL is the longest value tried (100,000 requests). A longer TTL might search less; the 16 values were fixed before the first simulation and were not extended. These settings have the smallest margins against TTL: 0.62 to 0.63 of its searches, where at most 0.70 is allowed.
- Of the reads, 59% (α 0.9) and 65% (α 1.2) are of queries whose filtered list has fewer than 100 matches.

The runs, the log and the output of the decision program are in [runs/m6](runs/m6/); the rules and the result are in [docs/DECISIONS.md](docs/DECISIONS.md), D19.

### On the real pipeline: speed, lock and memory

Measured on one laptop (Intel Core i7-1360P, Windows 11, JDK 25, 1 GB heap) with the pipeline of the Rank Lab: PostgreSQL, the outbox, the index on disk, 100,000 products. The times hold only for this computer.

| What | Result |
|---|---|
| An answer from the cache | median 0.28 ms, p99 1.0 ms (with the vector module: 0.36 ms, 0.87 ms) |
| An answer that searches | median 8.3 ms, p99 146 ms (with the vector module: 8.4 ms, 70 ms) |
| Answers per second, cache hits only, 1 and 8 readers | 4,504 and 24,363 without changes; 939 and 13,030 with 10 changes per second |
| Answers per second, normal traffic from an empty cache, 1 to 8 readers | 123 to 138: searches that miss run one at a time |
| Memory per entry, measured (counted by the model of the simulation) | small entries 2,490 bytes (1,742); delete affected 6,700 bytes (3,459) |
| Time per product change | 46 ms on average, 96% of it for opening a fresh index reader after every change |

**Limits found:**

- **Normal traffic does not scale with readers.** About 130 searches per second with 1, 2, 4 or 8 readers, because searches that miss the cache run one at a time.
- **Under heavy reading the index falls behind the database.** With 8 readers of normal traffic, only about 200 of 300 changes were applied in 30 s. Answers still equal a fresh search of the index, but the index is behind the database; the lag is shown in the metrics (`GET /api/metrics`, field `lag`, and on the Rank Lab page).
- **The memory model counts too few bytes.** Measured bytes per entry are higher than the D14 model for both caches: small entries 2,490 against 1,742, delete affected 6,700 against 3,459. The savings were measured with the counted bytes; savings with measured bytes were not measured.

None of these is changed in this milestone. Details in [D19](docs/DECISIONS.md), section 12, and [the summary](runs/m6/system-summary.txt).
- **Not done:** HNSW or any other approximate vector search. It can miss products that an exact search finds, so a cached answer could no longer be compared with a fresh one, and the claim of exact answers would break.

**Limits of small entries only:**

- With 10,000 products and 10 changes per 1,000 reads, it won only 1 of 4 settings. In two of them it needed more searches than the best simple cache.
- With a third of the memory it won 4 of 8 settings at 10,000 products and 1 of 8 at 100,000. With a tenth, 1 of 8 and 0 of 8.
- The verdict depends on large vectors. With 64 dimensions it won only 3 of 8 settings at 10,000 products, which is not enough to pass.
- The savings of the simulation were measured on simulated data. On the real search engine they were measured with real products and queries, but simulated traffic and changes, not real users (see above).
- With real brands, most filtered lists are shorter than 100 products. A cached answer with such a list is deleted by every change of a matching product. On real products, 25% to 53% of the list-searches of small entries only were made for such queries (D19).

The rules and the result are in [docs/DECISIONS.md](docs/DECISIONS.md), sections D14 and "Result of D14".

## Changes from a database

Products live in PostgreSQL. Every change writes the product and an outbox row with the old and the new version in one transaction. One relay applies the outbox to the Lucene index and the cache in order, exactly once, also after a crash. The number of the last applied change is stored in the index's own commit. After a restart the cache starts empty.

**Limit: searches and changes take turns.** One read-write lock keeps every change out while a search runs, and every search out while a change is applied. It prevents this race:

1. A search misses the cache and searches the index before change 42.
2. Change 42 reaches the index and the cache. The cache has no entry for the query yet, so it deletes nothing.
3. The search stores its answer, which is from before change 42. The cache now returns an old answer, maybe for a long time.

With the lock, change 42 waits until the answer is stored, and is then checked against it. The price is waiting on both sides. A protocol that lets changes run during searches is not built.

**Limit: cached reads also take turns.** The cache is for one thread, so every lookup and every miss also holds a small lock of its own. Only one cache read runs at a time, even when several searches hold the read lock. M6 must measure what this costs.

**Limit: every change must go through `ProductStore`.** A change written directly with SQL skips the outbox, and the cache would never see it.

The rules are in [docs/DECISIONS.md](docs/DECISIONS.md), D17.

## Rank Lab: watch the cache

A small local web page, served by the JDK's own HTTP server (no framework, no build tools). For one search it shows the text list (BM25), the vector list, how RRF adds `1/(60 + rank)` from each, whether the answer came from the cache, and whether it equals a fresh search made at the same moment. You can change a product's price, delete it or add a new one, and see which cached answers the change deleted.

It runs on 100,000 real ESCI products, the size for which the savings claim of M3 holds. Prices, brands for filters and all changes are simulated.

```
./gradlew :server:installDist
java -Xmx1g -cp "server/build/install/server/lib/*" hybridcache.server.Main --data ../data
```

Then open http://127.0.0.1:8080/. The first start loads the products into a PostgreSQL in the folder `rank-lab-state` and takes about half a minute; later starts take a few seconds. `--small` starts it with the hand-written catalogue of 20 products, without the real data.

**Limits of the demo**
- **Only the 5,000 ESCI queries can be searched.** M5 runs no embedding model, so a query needs a vector computed in M3. The box suggests queries while you type. Product texts cannot be changed either.
- It is for your own computer only. The server listens on 127.0.0.1, and refuses requests that name another host. Changes are accepted only from its own page. It has no login and no HTTPS.
- Its PostgreSQL accepts local connections without a password. Any program on the same computer could change products in it directly and skip the outbox.
- It measures no speed. Speed is measured in M6.

The rules are in [docs/DECISIONS.md](docs/DECISIONS.md), D18.

## How the results are checked

| Check | Result |
|---|---|
| Every measured answer is compared with a fresh search | 67.2 million answers of caches that must be exact, 0 wrong ([output](runs/m2/check-seed1.txt)) |
| A second simulation, written from the rules and not from the program | All counts match |
| The cache on Lucene with real products and queries (ESCI) and simulated changes, compared with a fresh search | 80,000 answers, 0 different ([output](runs/m3/step7)) |
| Crashes forced at 14 points in the database writes, the relay and the restart, and 3 real process kills | After every restart the index equals the database, and 27,216 cached answers equal fresh searches ([crashes](runs/m4/crash-6-seeds-after-attack.txt), [kills](runs/m4/kills-and-readers-after-attack.txt)) |
| Bugs planted on purpose, one at a time ([simulator](simulator/mutations.py), [search and cache](search/mutations.py), [pipeline](pipeline/mutations.py)) | The tests catch 149 of 149 |
| A separate reviewer tried to break the cache | Found 2 ways to get a wrong answer. Both are fixed ([details](docs/CORRECTNESS.md#m3-step-7-an-attack-on-the-claim)) |
| A separate reviewer tried to break the database and change pipeline | Found no wrong answer and no lost change in normal use. Found 6 faults (the relay could stop for good, some inputs were not refused, counts were doubled). All are fixed ([details](docs/CORRECTNESS.md#m4-the-database-and-the-change-pipeline)) |
| The helper of the 40 savings runs on real products, compared bit for bit with a full Lucene search | 167,200 checks (every read of the first 2,000 measured reads and every 100th read of each run), 0 different ([decision](runs/m6/savings-decision.txt)) |
| Bugs planted on purpose in the measurements ([measure](measure/mutations.py)) | The tests catch 53 of 53 (46 before the attack, 7 for its fixes) |
| A separate reviewer tried to break the helper and the counting of the savings runs | No break in the helper. The decision program would have decided runs with wrong settings; none of the 40 runs had wrong settings. Fixed; the decision is the same, byte for byte ([details](runs/m6/attack-findings.md)) |
| Automated tests | 392, 0 failures ([output](runs/m6/all-tests-after-attack.txt)). They run on every push on Linux, except the tests that need the real ESCI data, which is not in the repository |

## Quick start

You need JDK 25. The check scripts also need Python 3.

```
git clone https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache.git
cd hybrid-search-cache
./gradlew test
./gradlew :simulator:installDist
```

Make both reports again from the saved runs, 80 for each design. This takes a few seconds:

```
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --runs runs/m2/decision --out build/report
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --plan d14 --runs runs/m2/d14 --out build/report-d14
```

Simulate one traffic setting with every cache of the shrink test. This takes a few minutes:

```
java -Xmx1200m -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main cell --plan d14 --products 10000 --alpha 0.9 --rate 1 --mix BALANCED --seed 1 --out build/cell
```

## Repository layout

| Folder | Content |
|---|---|
| [`core/`](core) | Both caches in plain Java, without libraries: small entries only (the chosen design) and repair. Exact RRF |
| [`search/`](search) | Real search with Lucene: exact text and vector lists with filters, statistics epochs, and the measurements on real data |
| [`pipeline/`](pipeline) | PostgreSQL with an outbox, the relay to the index and the cache, and the crash tests |
| [`server/`](server) | The HTTP API and the Rank Lab page |
| [`simulator/`](simulator) | The simulated shop and its searches, every cache that is compared, and the decision programs |
| [`docs/`](docs) | Rules and decisions, correctness, related work, and the pictures of this page |
| [`runs/`](runs) | Saved results of the simulator and of the tests |

The Java packages and some documents still use the working name `hybrid-cache`.

## Documents

| Document | Read it to find out |
|---|---|
| [CORRECTNESS.md](docs/CORRECTNESS.md) | why a cached answer always equals a fresh one, and what was found when others tried to break this |
| [DECISIONS.md](docs/DECISIONS.md) | which choices were made and why, with the frozen go or no-go rules |
| [RELATED_WORK.md](docs/RELATED_WORK.md) | what others did before, and what is different here |

## Prior work

The ideas are not new. Keeping spare entries below the top k, and querying again only when the list runs short, comes from Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). Keeping only the answer and deleting it by comparing scores is known from web search caches, for example Bai and Junqueira, "Online Result Cache Invalidation for Real-time Web Search" (SIGIR 2012).

This project applies these ideas to cached results fused with RRF, with per-query filters, and evaluates them against simpler caches. BM25 statistics also drift when products change. This is handled with epochs, as described above. The differences are in [RELATED_WORK.md](docs/RELATED_WORK.md).

## License

[MIT](LICENSE)

<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="hybrid-search-cache: products sell out and prices change, the cached answer stays right. The animation shows a text list and a vector list that add up to one answer. A product sells out and leaves all three, and a spare entry moves up.">
</p>

<p align="center">
  <a href="https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Dhvanit-Mahesuriya/hybrid-search-cache/ci.yml?branch=main&style=flat-square&label=tests" alt="Tests"></a>
  <img src="https://img.shields.io/badge/Java-25-4a9cf0?style=flat-square" alt="Java 25">
  <img src="https://img.shields.io/badge/data-simulated-e76624?style=flat-square" alt="All data is simulated">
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
> Research project in progress. All results come from simulated data. There is no server or demo yet.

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

### Shrink: not decided yet

Shrink attacks exactly this problem: an old entry keeps only its answer and takes a third of the memory. The design is built and reviewed, and its 80 deciding runs come next. Its rules are fixed in [docs/DECISIONS.md](docs/DECISIONS.md), section D14.

## How the results are checked

| Check | Result |
|---|---|
| Every measured answer is compared with a fresh search | 67.2 million answers of caches that must be exact, 0 wrong ([output](runs/m2/check-seed1.txt)) |
| A second simulation, written from the rules and not from the program | All counts match |
| Bugs planted on purpose, one at a time ([script](simulator/mutations.py)) | The tests catch 46 of 46 |
| Automated tests | 162, on every push |

## Quick start

You need JDK 25. The check scripts also need Python 3.

```
git clone https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache.git
cd hybrid-search-cache
./gradlew test
./gradlew :simulator:installDist
```

Make the report of the repair design again from its 80 saved runs. This takes a few seconds:

```
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --runs runs/m2/decision --out build/report
```

Simulate one traffic setting with every cache of the shrink test. This takes a few minutes:

```
java -Xmx1200m -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main cell --plan d14 --products 10000 --alpha 0.9 --rate 1 --mix BALANCED --seed 1 --out build/cell
```

## Repository layout

| Folder | Content |
|---|---|
| [`core/`](core) | The repair cache in plain Java: ranked lists with spare entries, exact RRF, refills |
| [`simulator/`](simulator) | The simulated shop and its searches, every cache that is compared, and the decision programs |
| [`docs/`](docs) | Rules and decisions, correctness, related work, and the pictures of this page |
| [`runs/`](runs) | Saved results of the simulator and of the tests |

The Java packages and some documents still use the working name `hybrid-cache`.

## Documents

| Document | Read it to find out |
|---|---|
| [CORRECTNESS.md](docs/CORRECTNESS.md) | why a repaired answer always equals a fresh one |
| [DECISIONS.md](docs/DECISIONS.md) | which choices were made and why, with the frozen go or no-go rules |
| [RELATED_WORK.md](docs/RELATED_WORK.md) | what others did before, and what is different here |

## Prior work

The ideas are not new. Keeping spare entries below the top k, and querying again only when the list runs short, comes from Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). Keeping only the answer and deleting it by comparing scores is known from web search caches, for example Bai and Junqueira, "Online Result Cache Invalidation for Real-time Web Search" (SIGIR 2012).

This project applies these ideas to cached results fused with RRF, with per-query filters and BM25 statistics drift, and evaluates them against simpler caches. The differences are in [RELATED_WORK.md](docs/RELATED_WORK.md).

## License

[MIT](LICENSE)

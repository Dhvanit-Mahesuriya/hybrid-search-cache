# hybrid-search-cache

[![ci](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/actions/workflows/ci.yml/badge.svg)](https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/actions/workflows/ci.yml)

A result cache for hybrid product search, and a simulator that measures whether it is worth building.

Hybrid search asks two indexes for every query, a text index (BM25) and a vector index, and merges the two lists with Reciprocal Rank Fusion (RRF). A cache can save these searches. But products change all the time, and a stored result can then be wrong. The usual answers are to let results expire or to delete the affected ones. This project tests two other designs. Both must always return exactly what a fresh search would return.

- **Repair:** store spare entries below the top results, and correct the stored lists when a product changes.
- **Shrink:** like repair, but when memory is full, the entries read longest ago keep only their final answer. Such a small entry is deleted as soon as a change could alter its answer.

**Status:** research project in progress. All results come from simulated data. There is no server or demo yet.

## Results (simulated data)
The rules were fixed before the code was written. To pass, a design must need at least 30% fewer searches than both the best expiry time (TTL) and deleting affected entries, in at least 4 of 8 traffic settings, at 10,000 and at 100,000 products.

| Design | Won at 10,000 products | Won at 100,000 products | Result |
|---|---|---|---|
| Repair | 1 of 8 | 0 of 8 | **No-go** ([report](runs/m2/decision-report/decision.md)) |
| Shrink | – | – | Not decided yet. It is built and reviewed, and its 80 deciding runs come next |

**Why repair lost:** a result that can be repaired takes more memory. At 100,000 products it is about 4,840 bytes, against 3,440 for the cache that deletes affected entries. With the same memory, about 1,630 queries fit, against 2,300. The extra evictions cost more searches than repair saved.

The rules, the reasons and their limits are in [docs/DECISIONS.md](docs/DECISIONS.md): D9 for repair, D14 for shrink.

## How the results are checked
- **A fresh search is the judge.** The simulator compares every measured answer with a fresh search. One wrong answer from a cache that must be exact blocks the verdict.
- **A second, independent simulation.** It was written from the rules, not from the program. All its counts must match.
- **Planted bugs.** [simulator/mutations.py](simulator/mutations.py) puts 46 bugs into the program, one at a time. A test catches each of them.
- **Saved runs.** The output of the runs behind the results is in [runs/](runs).

## Quick start
You need JDK 25. The check scripts also need Python 3.

```
./gradlew test
./gradlew :simulator:installDist
```

Make the report of the first design again from its 80 saved runs (a few seconds):

```
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --runs runs/m2/decision --out build/report
```

Simulate one traffic setting with every cache of the second design (a few minutes):

```
java -Xmx1200m -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main cell --plan d14 --products 10000 --alpha 0.9 --rate 1 --mix BALANCED --seed 1 --out build/cell
```

## Repository layout
| Folder | Content |
|---|---|
| `core/` | The repair cache in plain Java: ranked lists with spare entries, exact RRF, refills |
| `simulator/` | The simulated shop and its searches, every cache that is compared, and the decision programs |
| `docs/` | Rules and decisions, correctness, related work |
| `runs/` | Saved results of the simulator and of the tests |

The Java packages and some documents still use the working name `hybrid-cache`.

## Documents
- [docs/CORRECTNESS.md](docs/CORRECTNESS.md): the invariant of the repair cache and why each rule keeps it.
- [docs/DECISIONS.md](docs/DECISIONS.md): choices, alternatives and reasons, including the frozen go or no-go rules.
- [docs/RELATED_WORK.md](docs/RELATED_WORK.md): prior work and honest differences.

## Prior work
The ideas are not new. Keeping spare entries below the top k, and querying again only when the list runs short, comes from Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). Keeping only the answer and deleting it by comparing scores is known from web search caches, for example Bai and Junqueira, "Online Result Cache Invalidation for Real-time Web Search" (SIGIR 2012). This project applies these ideas to cached results fused with RRF, with per-query filters and BM25 statistics drift, and evaluates them against simpler caches. See [docs/RELATED_WORK.md](docs/RELATED_WORK.md).

## License
[MIT](LICENSE)

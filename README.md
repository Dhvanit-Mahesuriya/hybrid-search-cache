# hybrid-search-cache

<p>
  <a href="https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Dhvanit-Mahesuriya/hybrid-search-cache/ci.yml?branch=main&style=flat-square&label=tests" alt="Tests"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-00b093?style=flat-square" alt="MIT license"></a>
</p>

A cache for hybrid product search (a BM25 list and a vector list fused with Reciprocal Rank Fusion) whose every answer equals a fresh search while prices change and products sell out, with the simulator and the measurements that test whether it saves work.

| | |
|---|---|
| **Design** | **Small entries only** (D14): a cached query keeps only its top 10; a product change deletes every cached answer it could alter |
| **Saving** | 96% to 98% fewer list-searches than no cache, on 100,000 real ESCI products and their 5,000 queries (medians of 5 seeds) |
| **Against the usual caches** | At most 0.70 times the searches of the best TTL cache and of a delete-affected cache in **8 of 8** traffic settings, by rules fixed before the runs |
| **Exactness** | Every answer equals a fresh search made at the same moment: 67.2 million simulated answers, 167,200 checks on the real index, 27,216 answers after forced crashes, 0 different |
| **Limits** | Claimed for 100,000 products only: at 10,000 the BM25 statistics must be renewed too often. About 130 searches per second for 1 to 8 readers, because searches that miss run one at a time. Under heavy reading the index falls behind the database. Measured bytes per entry are above the model (2,490 against 1,742) |

Real ESCI products and queries; simulated prices, popularity, traffic and changes. Details and every other limit: [docs/RESULTS.md](docs/RESULTS.md).

<img src="docs/assets/rank-lab.jpg" width="100%" alt="The Rank Lab page for the query 'wireless earbuds with microphone for iphone' on 100,000 real products. It says the answer came from the cache and equals a fresh search made at the same moment. Three columns show the text list with BM25 scores, the fused top 10 with the RRF fractions of each product, and the vector list with cosine similarities.">

*The Rank Lab, a local demo page on the real pipeline: one search, both lists, the RRF arithmetic, and the check against a fresh search.*

## How it fits together

```mermaid
flowchart LR
    page["Rank Lab page<br/>or any HTTP client"] -->|"search"| api["HTTP API<br/>JDK server, 127.0.0.1"]
    api -->|"read lock"| cache["Cache<br/>small entries only"]
    cache -->|"miss: 2 list searches"| index["Lucene index<br/>BM25 list, exact vector list"]
    index -->|"exact RRF, top 10"| cache
    api -->|"change a price, delete, add"| store["ProductStore"]
    store -->|"one transaction"| db[("PostgreSQL<br/>products and outbox")]
    db -->|"polled every 10 ms"| relay["One relay<br/>write lock"]
    relay -->|"apply in order"| index
    relay -->|"old and new version"| cache
```

```mermaid
sequenceDiagram
    participant C as Client
    participant S as ProductStore
    participant DB as PostgreSQL
    participant R as Relay
    participant I as Lucene index
    participant K as Cache
    C->>S: new price for product 42
    S->>DB: product row and outbox row (seq, old, new) in one transaction
    loop every 10 ms
        R->>DB: rows after the last applied seq
    end
    R->>I: replace product 42, commit with its seq
    R->>K: old and new version: delete every answer it could alter
    Note over R,K: under the write lock, so no search is half done
```

After a crash the relay starts after the `seq` stored in the index's own commit; a change applied twice has no effect. After a restart the cache starts empty. Why each piece is built this way: [docs/DESIGN.md](docs/DESIGN.md).

## How to run

You need JDK 25 (Gradle comes with the wrapper). The check scripts also need Python 3.

```
git clone https://github.com/Dhvanit-Mahesuriya/hybrid-search-cache.git
cd hybrid-search-cache
./gradlew test
```

The tests take about 6 minutes on the Linux CI, longer on a laptop. The tests that need the real data are left out; they run with `./gradlew :measure:esciTest` when the data is there.

**The Rank Lab with 20 hand-written products**, no data needed:

```
./gradlew :server:installDist
java -Xmx1g -cp "server/build/install/server/lib/*" hybridcache.server.Main --small --state rank-lab-small
```

Then open http://127.0.0.1:8080/. The products and the index are kept in the folder named by `--state`.

**The Rank Lab with 100,000 real products.** The data is not in the repository. Download the four files listed in [D16](docs/DECISIONS.md), about 1.25 GB, and save them as `../data/raw/products.parquet`, `../data/raw/examples.parquet` (ESCI, from the commit named there), `../data/model/model.onnx` and `../data/model/tokenizer.json` (all-MiniLM-L6-v2, from the revision named there). The script needs numpy, pyarrow, onnxruntime and tokenizers. Then:

```
python search/prepare_esci.py verify
python search/prepare_esci.py select
python search/prepare_esci.py embed
java -Xmx1g -cp "server/build/install/server/lib/*" hybridcache.server.Main --data ../data
```

The first start loads the products into PostgreSQL in `rank-lab-state` and takes about half a minute; later starts take a few seconds. Only the 5,000 ESCI queries can be searched: the demo runs no embedding model.

**The decisions again from the saved runs**, in a few seconds:

```
./gradlew :simulator:installDist
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --runs runs/m2/decision --out build/report
java -cp "simulator/build/install/simulator/lib/*" hybridcache.sim.Main decide --plan d14 --runs runs/m2/d14 --out build/report-d14
```

## How the results are checked

| Check | Result |
|---|---|
| Every measured answer is compared with a fresh search | 67.2 million answers of caches that must be exact, 0 wrong ([output](runs/m2/check-seed1.txt)) |
| A second simulation, written from the rules and not from the program | All counts match |
| The cache on Lucene with real products and queries and simulated changes | 80,000 answers, 0 different from a fresh search ([output](runs/m3/step7)) |
| Crashes forced at 14 points, and 3 real process kills | After every restart the index equals the database, and 27,216 cached answers equal fresh searches ([crashes](runs/m4/crash-6-seeds-after-attack.txt), [kills](runs/m4/kills-and-readers-after-attack.txt)) |
| The helper of the 40 savings runs on real products, against a full Lucene search | 167,200 checks, 0 different ([decision](runs/m6/savings-decision.txt)) |
| Bugs planted on purpose, one at a time | The current tests catch every one; where a bug was missed at first, a test was added and the bug planted again ([simulator](simulator/mutations.py), [search and cache](search/mutations.py), [pipeline](pipeline/mutations.py), [server](server/mutations.py), [measure](measure/mutations.py)) |
| An independent review tried to break the code, at the end of M3, M4, M5 and M6 | Every finding is listed with its fix in [CORRECTNESS.md](docs/CORRECTNESS.md) |
| Automated tests | They run on every push on Linux ([last run](runs/m6/ci-linux.txt)) |

## What I would do next

- **Refresh per batch.** 96% of the time of a change is opening a fresh index reader. Applying the waiting changes as one batch, with one refresh, would let the index keep up under heavy reading.
- **Misses in parallel.** Searches that miss run one at a time today. Letting them run together needs a protocol that keeps the race described in [DESIGN.md](docs/DESIGN.md) closed without the write lock.
- **Budgets in measured bytes.** The memory model counts fewer bytes than the JVM uses. The savings should be measured again with a budget in measured bytes.
- **A live embedding model.** Only the 5,000 ESCI queries have vectors. A model in the server would allow any query and change the cost of a miss.

## Repository layout

| Folder | Content |
|---|---|
| [`core/`](core) | Both caches in plain Java, without libraries: small entries only (the chosen design) and repair. Exact RRF |
| [`search/`](search) | Real search with Lucene: exact text and vector lists with filters, statistics epochs, and the measurements on real data |
| [`pipeline/`](pipeline) | PostgreSQL with an outbox, the relay to the index and the cache, and the crash tests |
| [`server/`](server) | The HTTP API and the Rank Lab page |
| [`simulator/`](simulator) | The simulated shop and its searches, every cache that is compared, and the decision programs |
| [`measure/`](measure) | The savings runs on the real index, and the speed, lock, memory and refresh measurements |
| [`docs/`](docs) | Results, design notes, rules and decisions, correctness, related work |
| [`runs/`](runs) | Saved results of the simulator, the measurements and the tests |

The Java packages and some documents use the working name `hybrid-cache`.

## Documents

| Document | Read it to find out |
|---|---|
| [RESULTS.md](docs/RESULTS.md) | every result in full: the designs that lost, the limits, the pipeline measurements, the demo |
| [DESIGN.md](docs/DESIGN.md) | why the code is built as it is, and what each choice costs |
| [CORRECTNESS.md](docs/CORRECTNESS.md) | why a cached answer always equals a fresh one, and what the reviews found |
| [DECISIONS.md](docs/DECISIONS.md) | every rule, fixed before its result, with the go or no-go outcomes (D1 to D20) |
| [RELATED_WORK.md](docs/RELATED_WORK.md) | what others did before, and what is different here |

## Prior work

The ideas are not new:

- Spare entries below the top k, and searching again only when a list runs short: Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). This is the repair design.
- Keeping only the answer and deleting it by comparing scores: Blanco et al., "Caching Search Engine Results over Incremental Indices" (SIGIR 2010), and Bai and Junqueira, "Online Result Cache Invalidation for Real-time Web Search" (SIGIR 2012). This is the small-entry design.
- Reciprocal Rank Fusion: Cormack, Clarke and Büttcher (SIGIR 2009). BM25: Robertson and Zaragoza, "The Probabilistic Relevance Framework: BM25 and Beyond" (2009).
- Writing each change and its event in one transaction, read by a relay: the transactional outbox pattern.

This project applies these ideas to results fused with RRF, with per-query filters and frozen BM25 statistics, and measures them against simpler caches on real products. The differences are in [RELATED_WORK.md](docs/RELATED_WORK.md).

## License

[MIT](LICENSE)

# hybrid-cache (temporary name)

A result cache for hybrid product search that repairs stored results when products change, instead of deleting them or waiting for them to expire. The project then measures whether repair is worth it.

The repair technique is not new. Keeping spare entries below the top k, and querying again only when the list runs short, comes from Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). This project applies that technique to cached results fused with Reciprocal Rank Fusion (RRF), with per-query filters and BM25 statistics drift, and evaluates it against simpler caches. See [docs/RELATED_WORK.md](docs/RELATED_WORK.md).

## Status
M1 (repair core and brute-force checker) and M2 (go or no-go simulator) are finished. The M2 result is a no-go, so this design is not built further as it stands. Sections for the demo and quick start will be filled in as they exist.

## Result of M2: NO_GO (simulated data)
Before any run, the rule was fixed: repair had to need at least 30% fewer searches than both the best expiry time (TTL) and deleting affected entries, in at least 4 of 8 traffic settings, at 10,000 and at 100,000 products.

| Products | Settings where repair won |
|---|---|
| 10,000 | 1 of 8 |
| 100,000 | 0 of 8 |

**Why it lost:** a result that can be repaired takes more memory. At 100,000 products it is about 4,840 bytes, against 3,440 for the cache that deletes affected entries. With the same memory, about 1,630 queries fit, against 2,300. The extra evictions cost more searches than repair saved.

Details: [the report](runs/m2/decision-report/decision.md) and [the reasons and their limits](docs/DECISIONS.md) (section "Result of D9").

## Build and test
Requires JDK 25.

```
./gradlew test
```

## Documents
- [docs/CORRECTNESS.md](docs/CORRECTNESS.md): the invariant and why each rule keeps it.
- [docs/DECISIONS.md](docs/DECISIONS.md): choices, alternatives and reasons, including the frozen M2 go or no-go rules.
- [docs/RELATED_WORK.md](docs/RELATED_WORK.md): prior work and honest differences.

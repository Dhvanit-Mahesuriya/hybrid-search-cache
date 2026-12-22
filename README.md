# hybrid-cache (temporary name)

A result cache for hybrid product search that repairs stored results when products change, instead of deleting them or waiting for them to expire. The project then measures whether repair is worth it.

The repair technique is not new. Keeping spare entries below the top k, and querying again only when the list runs short, comes from Yi et al., "Efficient Maintenance of Materialized Top-k Views" (ICDE 2003). This project applies that technique to cached results fused with Reciprocal Rank Fusion (RRF), with per-query filters and BM25 statistics drift, and evaluates it against simpler caches. See [docs/RELATED_WORK.md](docs/RELATED_WORK.md).

## Status
Milestone M1 (repair core and brute-force checker). No measured results yet. Sections for the demo, quick start and results will be filled in as they exist.

## Build and test
Requires JDK 25.

```
./gradlew test
```

## Documents
- [docs/CORRECTNESS.md](docs/CORRECTNESS.md): the invariant and why each rule keeps it.
- [docs/DECISIONS.md](docs/DECISIONS.md): choices, alternatives and reasons, including the frozen M2 go or no-go rules.
- [docs/RELATED_WORK.md](docs/RELATED_WORK.md): prior work and honest differences.

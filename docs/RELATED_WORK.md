# Related work

This project applies known top-k view maintenance to cached hybrid search results and measures whether it pays off. The cached results are fused with Reciprocal Rank Fusion (RRF), carry per-query filters, and use BM25 statistics that drift. It is not a new algorithm.

We did not find an existing system that repairs cached RRF results. Our search was limited, so this is not proof that none exists.

Status: the two top-k papers were read in full (Yi et al.) or in their main sections (Baikousi and Vassiliadis: Sections 1–3, 5.3–5.4, 6–7). The three caching papers have so far been checked only at the abstract and metadata level. They will be read in full before this document is finished.

## Top-k materialized view maintenance (the technique we use)

### Yi, Yu, Yang, Xia and Chen, "Efficient Maintenance of Materialized Top-k Views", ICDE 2003
Link: https://www.cse.ust.hk/~yike/topk/icde03.pdf

- **Problem.** A materialized top-k view is not self-maintainable. When a tuple leaves the top k, the base table must be queried again (a "refill query").
- **Idea.**
  - Keep a top-k' view, where k' moves between k and some k_max ≥ k. A tuple that enters raises k' (the lowest tuple is dropped above k_max). A tuple that leaves lowers k'.
  - Refill only when k' drops below k. The refill fetches the tuples ranked from k to k_max that lie below the (k−1)-th value.
  - They also mention an eager variant that refills earlier.
- **Analysis.**
  - k' between refills is modelled as a random walk.
  - When enters and leaves are equally likely, k_max = N^(1/2+ε) makes the amortized refill cost O(1) with high probability.
  - When entering is more likely, O(log N) spare tuples are enough.
- **Adaptive k_max (Section 7).** k_max is tuned at runtime so that the refill interval stays near the observed ratio of refill cost to update cost.
- **Setting.** One view over one table, one scoring column. The analysis keeps tuple identities fixed (value updates only); the authors say inserts and deletes generalize.
- **Credit.** Our spare entries `R` and refill rule are this technique: `L + R` is their k_max, and our `floor` plays the role of their v_k'. See docs/DECISIONS.md D3.
- **Difference.**
  - We keep `floor` after a delete instead of raising the threshold to the new lowest value (D7).
  - We maintain two lists per cached query and fuse them with RRF.
  - Each query has its own filter, and there are many cached queries at once.
  - BM25 scores depend on corpus statistics, so they are frozen per epoch.
  - We start with a fixed R. Their adaptive k_max is proposed as an M6 ablation (D10).

### Baikousi and Vassiliadis, "Maintenance of top-k materialized views", Distributed and Parallel Databases 27:95–137, 2010
Link: https://www.cs.uoi.gr/~pvassil/publications/2010_DAPD/DAPD_2010_SpringerOnline.pdf (DOI 10.1007/s10619-009-7057-4)

- **Two problems.**
  1. Choose the extended view size k_comp = k + Δk so that a view keeps at least k tuples over a period, even when deletions outnumber insertions (Section 3). They estimate the share of updates that affect the view from an empirical distribution of scores. Updates are treated as a delete plus an insert, as we do (D5).
  2. Maintain many top-k views under batches of updates (Section 5). "Nucleation" (one view's tuples contained in another's) organizes views into hierarchies. A batch that does not affect a lower view is skipped for its ancestors.
- **Setting.** Linear scoring over two attributes (generalized to monotone functions in Section 4). Experiments use synthetic tables of 200,000 to 400,000 tuples, with 100 or 1,000 views.
- **Relevance to us.**
  - Their Δk rule is an alternative way to choose R for churn-heavy workloads.
  - Their multi-view pruning is related to our matcher, which must find the affected cached queries among many. Our queries are not linear functions over two attributes, so nucleation does not apply directly.
- **Not covered:** rank fusion, text scoring with changing corpus statistics, vector similarity, per-query filters.

## Caching search results under index updates

### Blanco, Bortnikov, Junqueira, Lempel, Telloli and Zaragoza, "Caching Search Engine Results over Incremental Indices", SIGIR 2010, pp. 82–89
- Predicts which cached text queries an index update affects, and invalidates only those.
- Reports up to 30% fewer unnecessary query evaluations than a TTL scheme.
- It invalidates; it does not repair. It does not cover vector search or rank fusion.
- This is close to our "delete affected entries" baseline.

### Oh et al., "Aker: Density-Aware Approximate Caching for Vector Search", PVLDB 19(10): 2727–2740, 2026; arXiv 2609.03712
- Approximate cache for disk-based approximate nearest-neighbour search, with similarity thresholds per query.
- "Del-consistency": deletes are made visible at once, inserts later.
- Not covered: BM25, fusion, filters.

### Yang et al., "ARCADE: A Real-Time Data System for Hybrid and Continuous Query Processing across Diverse Data Modalities", arXiv 2509.19757; ICDE 2026
- Continuous hybrid queries. Reuses intermediate results through incremental materialized views, chosen with a knapsack-style rule. Built on RocksDB and MySQL.
- Whether it covers RRF, BM25 statistics or deletes is still to be confirmed by a full read.

## Summary of differences

| Work | Maintains | Fusion | Text stats drift | Vectors | Per-query filters |
|---|---|---|---|---|---|
| Yi et al. 2003 | One top-k view, by refill | No | No | No | No |
| Baikousi and Vassiliadis 2010 | Many top-k views, sized for deletions | No | No | No | No |
| Blanco et al. 2010 | Invalidates cached text results | No | Not handled by repair | No | No |
| Aker 2026 | Approximate vector cache | No | No | Yes | No |
| ARCADE 2026 | Materialized views for continuous hybrid queries | To confirm | To confirm | Yes | To confirm |
| This project | Repairs cached RRF results | RRF | Frozen per epoch | Yes (exact first) | Yes |

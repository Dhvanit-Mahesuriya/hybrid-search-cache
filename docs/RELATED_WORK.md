# Related work

This project applies known ideas for keeping cached top-k results exact to hybrid search results, and measures whether they pay off. The cached results are fused with Reciprocal Rank Fusion (RRF) and carry per-query filters; BM25 statistics are frozen per epoch (M3). It tested repair (top-k view maintenance, D9: no-go) and chose small entries only (D14), which keeps only the answer and deletes it by comparing scores. It is not a new algorithm.

We did not find an existing system that repairs cached RRF results. Our search was limited, so this is not proof that none exists.

Status: Yi et al., Blanco et al., Bai and Junqueira, and the two "Second Chance" papers were read in full. Baikousi and Vassiliadis was read in its main sections (1–3, 5.3–5.4, 6–7). Of Bortnikov et al. we could read only the abstract, because the full text is not freely available. Aker and ARCADE have so far been checked only at the abstract and metadata level. They will be read in full before this document is finished.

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
Link: https://www.dc.fi.udc.es/~roi/publications/sigir2010b.pdf (DOI 10.1145/1835449.1835466)

- **Problem.** The index of a search engine keeps changing, so cached results become stale.
- **Idea.** A "cache invalidation predictor" has two parts. One makes a short description (a "synopsis") of each new or changed document: a chosen share of its top TF-IDF terms. The other finds the cached queries that the synopsis matches, and invalidates them.
- **Score thresholding (Section 4.1.2).** The synopsis is scored for the cached query with the engine's own ranking function. The query is invalidated only if this score is higher than the score of its last cached result.
  - The authors call this imperfect. Term statistics drift, so an old cached score and a new score cannot be compared exactly.
- **Deletes.** A cached result that contains a deleted document is always invalidated.
- **Bounds.** A revision can be ignored if it differs from the old text by less than a threshold. An age limit (TTL) bounds how long a missed change stays visible.
- **Result.** Tested on the history of Wikipedia with 9,234 distinct queries from a Yahoo! log. At the same share of stale results, needless query evaluations were 25–30% lower than with TTL alone.
- **Not covered:** repairing a result, vector search, rank fusion, and a limit on cache size.
- **Relevance to us.** Close to our "delete affected entries" baseline. The small entries of D14 use the same idea: compare the changed product's score with a stored score.
- **Differences in D14.**
  - There are two lists per query. The threshold is the key (score, then ID) at place `L` = 100 of each list, not the score of the last shown result.
  - The old version of the product is checked too. A small entry does not store which products are among its first `L`.
  - Statistics are frozen within an epoch and the whole product is scored, so the comparison is exact.

### Bortnikov, Lempel and Vornovitsky, "Caching for Realtime Search", ECIR 2011, LNCS 6611, pp. 104–116
DOI 10.1007/978-3-642-20161-5_12

- **Only the abstract was read.** The full text is sold by the publisher, and we found no free copy. The points below come from the abstract and from the description by Bai and Junqueira (pp. 649–650).
- **Idea.** Follows up on Blanco et al., with two of the same authors: new rules for the cache invalidation predictor, tested in a more realistic setting. The cached queries are kept in an index of their terms. A changed document is run as a query against this index to find the cached results it may affect.
- **Result.** A cache that only evicts by last use (LRU) does not keep results fresh. With their predictors, 97% of the queries get a fresh result, with little effect on the hit rate.
- **Does it already do what small entries do?** As far as the abstract shows, yes in the main idea: a cache of final results from which index changes remove the affected ones. It is not exact (97% fresh). Which scores it stores and compares can be settled only with the full text.
- **Relevance to us.** An index over the cached queries would avoid checking every change against every entry.

### Bai and Junqueira, "Online Result Cache Invalidation for Real-time Web Search", SIGIR 2012, pp. 641–650
Link: https://static.aminer.org/pdf/20170130/pdfs/sigir/zds7up1wbmu3ym49wjkhrc6qlseohync.pdf (DOI 10.1145/2348283.2348369)

- **Problem.** With Blanco et al., every index change is compared with every cached query. The cost of a change grows with the size of the cache.
- **Idea.** Decide when a cached result is read, not when a document changes. Recently added and changed documents are kept in a small extra index. On a hit, the query is run against this small index. The cached result is dropped in two cases:
  - one of its documents was deleted after the result was stored;
  - a document in the small index that is not in the cached result scores higher than the last (k-th) cached document.
- **Shortcuts.** A result is returned without this check if it is younger than a chosen age (which can return a stale result), or if one of the query's terms has not been touched by any change since (which is safe, because a match must contain all terms).
- **Not exact.** Changes of order inside the top k are ignored, and old changes leave the small index. With 100,000 documents in it, 0.25% of the answers were stale.
- **Result.** Tested on documents and queries of Yahoo! News, with a cache of unlimited size. Compared with Blanco et al.: about 50% fewer stale results, 90% fewer needless invalidations, and 73% more events handled per second.
- **Does it already do what small entries do?** **Yes, in the main idea.** It keeps only the final result of a query, and drops it when a changed document scores higher than the last cached one.
- **Not covered:** two lists with fusion, vector search, a limit on cache size, and the old version of a changed document.
- **Relevance to us.** Checking at read time would also avoid comparing every change with every entry.

### "Second Chance": large and small cache entries
- Altingovde, Ozcan, Cambazoglu and Ulusoy, "Second Chance: A Hybrid Approach for Dynamic Result Caching in Search Engines", ECIR 2011, LNCS 6611, pp. 510–516. Link: http://www.cs.bilkent.edu.tr/~oulusoy/ecir11.pdf (DOI 10.1007/978-3-642-20161-5_51)
- Ozcan, Altingovde, Cambazoglu and Ulusoy, "Second Chance: A Hybrid Approach for Dynamic Result Caching and Prefetching in Search Engines", ACM Transactions on the Web 8(1), Article 3, 2013. Link: http://www.cs.bilkent.edu.tr/~oulusoy/acm_tweb2014.pdf (DOI 10.1145/2536777)

- **Idea.** The result cache has two parts. The "HTML" part stores complete result pages. The "docID" part stores only the document IDs, assumed to be 64 times smaller. A new result goes into both parts. When its page is evicted (LRU), its IDs can still be there, so the query gets a "second chance".
- **Cost of a hit.** A hit on a page is free. A hit on IDs saves the ranking work, but the documents are fetched and the snippets built again. The page then goes back into the large part.
- **Memory.** A fixed share of the cache belongs to each part. The best share depends on the cache size.
- **Findings.** With a suitable share, the mixed cache has a lower average query time than a cache of pages only. The smaller the cache, the larger the best share for IDs. For a small cache, IDs only can even be best.
- **What the 2013 article adds.** More cost settings, prefetching of further result pages, and a classifier that keeps queries expected only once out of the large part.
- **Changes to the index are not covered.** The 2013 article says so. It names combining such a cache with invalidation methods as future work (p. 3:20), and cites Blanco et al. among those methods.
- **Relevance to us.** The full and small entries of D14 follow this idea.
- **Differences in D14.**
  - An entry is either full or small, never both. No share is fixed: full entries are shrunk when memory is full, and small ones are evicted only when no full one is left.
  - A small entry holds the final top 10, so a hit costs no search. It stays small.
  - Both kinds follow product changes. Full entries are repaired. Small ones are deleted when a change may affect them.

### What D14 takes from where
D14 (docs/DECISIONS.md) combines known ideas:

| Part of D14 | Known from |
|---|---|
| Spare entries and refills in full entries | Yi et al. 2003 |
| Keeping only the final result, and deleting it when a changed product's score passes a stored score | Blanco et al. 2010; Bai and Junqueira 2012; in its main idea also Bortnikov et al. 2011 (abstract) |
| Large and small entries, with the small one outliving the large one | Altingovde et al. 2011; Ozcan et al. 2013 |
| Combining two entry sizes with invalidation | Suggested as future work by Ozcan et al. 2013 |

**Small entries are a known idea.** The three invalidation papers already cache final results and delete the ones that a change may affect. Our small entries adapt this to fused results:
- They store the key at place `L` of both lists, because RRF uses the first `L` matches of each list, not only the results shown.
- They check the old and the new version of a product.
- With statistics frozen within an epoch, this gives no stale result at all. The papers accept a small share of stale results.

We have not searched thoroughly for later work that combines two entry sizes with invalidation.

### Oh et al., "Aker: Density-Aware Approximate Caching for Vector Search", PVLDB 19(10): 2727–2740, 2026; arXiv 2609.03712
- Approximate cache for disk-based approximate nearest-neighbour search, with similarity thresholds per query.
- "Del-consistency": deletes are made visible at once, inserts later.
- Not covered: BM25, fusion, filters.

### Yang et al., "ARCADE: A Real-Time Data System for Hybrid and Continuous Query Processing across Diverse Data Modalities", arXiv 2509.19757; ICDE 2026
- Continuous hybrid queries. Reuses intermediate results through incremental materialized views, chosen with a knapsack-style rule. Built on RocksDB and MySQL.
- Whether it covers RRF, BM25 statistics or deletes is still to be confirmed by a full read.

## The methods the search is built on

These two are the sources of the methods that the search uses. They are cited for the methods only and were not reviewed as related work of the cache.

### Cormack, Clarke and Buettcher, "Reciprocal Rank Fusion outperforms Condorcet and individual Rank Learning Methods", SIGIR 2009
The source of RRF: each list adds 1/(k + rank) for a product, with k = 60. The search fuses its BM25 list and its vector list this way (`Rrf`), with exact fractions instead of floating point.

### Robertson and Zaragoza, "The Probabilistic Relevance Framework: BM25 and Beyond", Foundations and Trends in Information Retrieval, 2009
A description of BM25, the text score of the first list. The scores come from Lucene; this project freezes the statistics they depend on for an epoch (D16).

## Summary of differences

| Work | Maintains | Fusion | Text stats drift | Vectors | Per-query filters |
|---|---|---|---|---|---|
| Yi et al. 2003 | One top-k view, by refill | No | No | No | No |
| Baikousi and Vassiliadis 2010 | Many top-k views, sized for deletions | No | No | No | No |
| Blanco et al. 2010 | Invalidates cached text results | No | Named as a source of error | No | No |
| Bortnikov et al. 2011 (abstract only) | Invalidates cached text results | No | Not known | No | No |
| Bai and Junqueira 2012 | Invalidates cached text results when they are read | No | Needs regular updates of the statistics | No | No |
| Altingovde et al. 2011; Ozcan et al. 2013 | Large and small cached text results; no index changes | No | Not covered | No | No |
| Aker 2026 | Approximate vector cache | No | No | Yes | No |
| ARCADE 2026 | Materialized views for continuous hybrid queries | To confirm | To confirm | Yes | To confirm |
| This project | Small entries only (D14): keeps the RRF top 10 and deletes it by comparing scores; repair (D9) was tested and lost | RRF | Frozen per epoch | Yes (exact first) | Yes |

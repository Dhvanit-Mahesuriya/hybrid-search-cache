"""Plants one bug at a time in the module search and records which tests fail.

Usage (from the repository root): python search/mutations.py [part of a bug name] [test filter]
Works like simulator/mutations.py, which holds the shared code and explains the options.
The bugs of step 4 and some of step 5 are in the cache of module core. A few need the hand-written tests there:
  MUTATIONS_MODULE=core python search/mutations.py "step 4" "*SmallEntryCacheTest*"
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "simulator"))
from mutations import CORE, main  # noqa: E402

SCORE = "        return matches ? OptionalDouble.of((float) sum) : OptionalDouble.empty();"
TERM = """        return scorers.computeIfAbsent(term, t -> LuceneCatalog.BM25.scorer(1f, statistics.collection(),
                statistics.term(new BytesRef(t)))).score(count, storedLength);"""

MUTATIONS = [
    ("step 2: cache uses the exact length, not the rounded one", "LuceneScoring.java",
     [("                length = storedLength(product);", "                length = product.length();"),
      (TERM, """        var c = statistics.collection();
        long df = statistics.term(new BytesRef(term)).docFreq();
        float idf = (float) Math.log(1 + (c.docCount() - df + 0.5D) / (df + 0.5D));
        float average = (float) (c.sumTotalTermFreq() / (double) c.docCount());
        return idf - idf / (1f + count * (1f / (1.2f * (0.25f + 0.75f * storedLength / average))));""")]),
    ("step 2: search uses live statistics, not the frozen ones", "LuceneCatalog.java",
     [("IndexSearcher searcher = new FrozenSearcher(reader, statistics);\n        // MUST",
       "IndexSearcher searcher = new IndexSearcher(reader);\n        searcher.setSimilarity(BM25);\n        // MUST")]),
    ("step 2: search freezes only the word counts, not the number of products", "LuceneCatalog.java",
     [("        public CollectionStatistics collectionStatistics(String field) {\n            return statistics.collection();",
       "        public CollectionStatistics collectionStatistics(String field) throws IOException {\n"
       "            return super.collectionStatistics(field);")]),
    ("step 2: deleted products are counted in the statistics", "FrozenStatistics.java",
     [("if (live == null || live.get(doc)) {", "if (doc >= 0) {")]),
    ("step 2: search uses the live count for a word that is new or occurred once", "LuceneCatalog.java",
     [("            return statistics.term(term.bytes());",
       "            TermStatistics frozen = statistics.term(term.bytes());\n"
       "            return frozen.totalTermFreq() > 1 ? frozen : new TermStatistics(term.bytes(), docFreq, totalTermFreq);")]),
    ("step 2: a new word counts as 0 products", "FrozenStatistics.java",
     [("UNSEEN = new Count(1, 1)", "UNSEEN = new Count(0, 0)")]),
    ("step 2: cache keeps its word scorers after the epoch ends", "LuceneScoring.java",
     [("private final Map<String, SimScorer> scorers", "private static final Map<String, SimScorer> scorers")]),
    ("step 2: cache adds the words as float, not double", "LuceneScoring.java",
     [("        double sum = 0;", "        float sum = 0;"), ("OptionalDouble.of((float) sum)", "OptionalDouble.of(sum)")]),
    ("step 2: cache does not round the sum to float", "LuceneScoring.java",
     [("OptionalDouble.of((float) sum)", "OptionalDouble.of(sum)")]),
    ("step 2: cache counts a repeated word once", "LuceneScoring.java",
     [(".score(count, storedLength);", ".score(1, storedLength);")]),
    ("step 2: cache gives score 0 where no word matches", "LuceneScoring.java",
     [(SCORE, "        return OptionalDouble.of((float) sum);")]),
    ("step 2: cache splits words at spaces, without the analyzer", "ShopProduct.java",
     [("analysis.termCounts(text)",
       "java.util.Arrays.stream(text.toLowerCase(java.util.Locale.ROOT).split(\"\\\\s+\")).filter(w -> !w.isEmpty())"
       ".collect(java.util.stream.Collectors.toMap(w -> w, w -> 1, Integer::sum))")]),
    ("step 2: cache has its own vector formula", "LuceneScoring.java",
     [("OptionalDouble.of(VectorScore.of(query.vector(), product.vector()))", "OptionalDouble.of(own(query.vector(), product.vector()))"),
      ("    float termScore(", "    private static float own(float[] a, float[] b) {\n        double sum = 0;\n"
       "        for (int i = 0; i < a.length; i++) {\n            sum += (double) a[i] * b[i];\n        }\n"
       "        return (float) ((1 + sum) / 2);\n    }\n\n    float termScore(")]),
    ("step 2: index stores vectors with half precision", "LuceneCatalog.java",
     [("        buffer.asFloatBuffer().put(vector);",
       "        for (float x : vector) {\n            buffer.putFloat(Float.float16ToFloat(Float.floatToFloat16(x)));\n        }")]),
    ("step 2: vector search still sees deleted products", "LuceneCatalog.java",
     [("if (live != null && !live.get(doc)) {", "if (live != null && doc < 0) {")]),
    ("step 2: an update keeps the old version in the index", "LuceneCatalog.java",
     [("writer.updateDocument(key(product.id()), doc);", "writer.addDocument(doc);")]),
    ("step 2: BM25 b = 0.7 in search and cache", "LuceneCatalog.java",
     [("new BM25Similarity(1.2f, 0.75f)", "new BM25Similarity(1.2f, 0.7f)")]),
    ("step 3: text takes Lucene's own first 100 and sorts them by ID afterwards", "LuceneCatalog.java",
     [("new Sort(SortField.FIELD_SCORE, new SortField(ID, SortField.Type.LONG))",
       "new Sort(SortField.FIELD_SCORE, SortField.FIELD_DOC, new SortField(ID, SortField.Type.LONG))"),
      ("(Long) key[1]", "(Long) key[2]"),
      ("        return result;\n    }\n\n    /** Scores every", "        result.sort(ScoredId.RANK_ORDER);\n        return result;\n    }\n\n    /** Scores every")]),
    ("step 3: vector keeps any of the tied products, then sorts by ID", "LuceneCatalog.java",
     [("new PriorityQueue<>(ScoredId.RANK_ORDER.reversed())",
       "new PriorityQueue<>(java.util.Comparator.comparingDouble(ScoredId::score))")]),
    ("step 3: text gives ties to the higher ID", "LuceneCatalog.java",
     [("new SortField(ID, SortField.Type.LONG)", "new SortField(ID, SortField.Type.LONG, true)")]),
    ("step 3: with a filter, products without any query word match", "LuceneCatalog.java",
     [("add(textQuery(query), BooleanClause.Occur.MUST)", "add(textQuery(query), BooleanClause.Occur.SHOULD)")]),
    ("step 3: the filter adds to the text score", "LuceneCatalog.java",
     [(".add(filterQuery(query.filter()), BooleanClause.Occur.FILTER)", ".add(filterQuery(query.filter()), BooleanClause.Occur.MUST)"),
      ("filter.maxPriceCents()), BooleanClause.Occur.FILTER);", "filter.maxPriceCents()), BooleanClause.Occur.MUST);")]),
    ("step 3: the highest price is excluded", "LuceneCatalog.java",
     [("filter.maxPriceCents())", "filter.maxPriceCents() == Long.MAX_VALUE ? Long.MAX_VALUE : filter.maxPriceCents() - 1)")]),
    ("step 3: the lowest price is excluded", "LuceneCatalog.java",
     [("filter.minPriceCents(),", "filter.minPriceCents() == Long.MIN_VALUE ? Long.MIN_VALUE : filter.minPriceCents() + 1,")]),
    ("step 3: the category is ignored", "LuceneCatalog.java",
     [("if (filter.category() != Filter.ANY_CATEGORY) {", "if (filter.category() < Filter.ANY_CATEGORY) {")]),
    ("step 3: products without a brand pass every brand filter", "LuceneCatalog.java",
     [("LongField.newExactQuery(CATEGORY, filter.category())", "LongField.newSetQuery(CATEGORY, ShopProduct.NO_BRAND, filter.category())")]),
    ("step 3: vector filters after choosing the first 100", "LuceneCatalog.java",
     [("searcher.rewrite(filterQuery(query.filter()))", "searcher.rewrite(filterQuery(Filter.ANY))"),
      ("        Collections.sort(result, ScoredId.RANK_ORDER);\n",
       "        Collections.sort(result, ScoredId.RANK_ORDER);\n        var passing = new java.util.HashSet<Long>();\n"
       "        for (var hit : searcher.search(filterQuery(query.filter()), new TopFieldCollectorManager(BY_SCORE_THEN_ID, 100_000, null,"
       " Integer.MAX_VALUE)).scoreDocs) {\n            passing.add((Long) ((FieldDoc) hit).fields[1]);\n        }\n"
       "        result.removeIf(hit -> !passing.contains(hit.productId()));\n")]),
    ("step 3: vector search skips the last segment", "LuceneCatalog.java",
     [("for (LeafReaderContext leaf : searcher.getIndexReader().leaves()) {",
       "var leaves = searcher.getIndexReader().leaves();\n"
       "        for (LeafReaderContext leaf : leaves.subList(0, Math.max(Math.min(1, leaves.size()), leaves.size() - 1))) {")]),
    ("step 3: vector keeps one product too few", "LuceneCatalog.java",
     [("if (best.size() > limit) {", "if (best.size() >= limit && limit > 1) {")]),
    ("step 3: searches do not see the newest changes", "LuceneCatalog.java",
     [("        if (newer != null) {", "        if (newer != null && newer.maxDoc() % 2 == 0) {")]),
    ("step 4: checks only the new key, not the old key", CORE + "SmallEntry.java",
     [("return ranksAtOrAbove(oldKey, keyAtL) || ranksAtOrAbove(newKey, keyAtL);", "return ranksAtOrAbove(newKey, keyAtL);")]),
    ("step 4: checks only the old key, not the new key", CORE + "SmallEntry.java",
     [("return ranksAtOrAbove(oldKey, keyAtL) || ranksAtOrAbove(newKey, keyAtL);", "return ranksAtOrAbove(oldKey, keyAtL);")]),
    ("step 4: 'above' instead of 'at or above' the stored key", CORE + "SmallEntry.java",
     [("ScoredId.RANK_ORDER.compare(key, keyAtL) <= 0;", "ScoredId.RANK_ORDER.compare(key, keyAtL) < 0;")]),
    ("step 4: compares only the score, not the product ID on a tie", CORE + "SmallEntry.java",
     [("ScoredId.RANK_ORDER.compare(key, keyAtL) <= 0;", "key.score() > keyAtL.score();")]),
    ("step 4: a list with fewer than L matches is treated as not affected", CORE + "SmallEntry.java",
     [("return true; // fewer than L matches", "return false; // fewer than L matches")]),
    ("step 4: the stored key is the one at place L - 1", CORE + "SmallEntry.java",
     [("list.get(depthL - 1)", "list.get(depthL - 2)")]),
    ("step 4: the vector list is not checked", CORE + "SmallEntry.java",
     [("                || affects(vectorKeyAtL, key(ListKind.VECTOR, before, scoring), key(ListKind.VECTOR, after, scoring));",
       "                || false;")]),
    ("step 4: a change of only price or category is ignored", CORE + "SmallEntry.java",
     [("        return affects(textKeyAtL,", "        if (before != null && after != null && before.termCounts().equals(after.termCounts())\n"
       "                && java.util.Arrays.equals(before.vector(), after.vector())) {\n            return false;\n        }\n"
       "        return affects(textKeyAtL,")]),
    ("step 4: the cache searches only to depth K", CORE + "SmallEntryCache.java",
     [("backend.search(query, ListKind.TEXT, config.depthL())", "backend.search(query, ListKind.TEXT, config.topK())")]),
    ("step 4: a change applied before counts again", CORE + "SmallEntryCache.java",
     [("if (change.seq() <= lastAppliedSeq) {", "if (change.seq() < 0) {")]),
    ("step 4: a change counts as applied although scoring failed", CORE + "SmallEntryCache.java",
     [("        List<String> deleted = entries.deleteAffected(change, before, backend.epoch());\n        lastAppliedSeq = change.seq();\n",
       "        lastAppliedSeq = change.seq();\n        List<String> deleted = entries.deleteAffected(change, before, backend.epoch());\n")]),
    ("step 5: an old entry is used after a new epoch", CORE + "SmallEntries.java",
     [("if (entry == null || entry.epoch() != epoch) {", "if (entry == null) {")]),
    ("step 5: the epoch number is not stored in the entry", CORE + "SmallEntry.java",
     [("return new SmallEntry(epoch, query,", "return new SmallEntry(0, query,")]),
    ("step 5: search counts the statistics again every time", "LuceneCatalog.java",
     [("new FrozenSearcher(reader, statistics);\n        // MUST",
       "new FrozenSearcher(reader, FrozenStatistics.count(reader));\n        // MUST")]),
    ("step 5: search and cache count the statistics again during an epoch", "LuceneCatalog.java",
     [("        seq = changeSeq;\n", "        seq = changeSeq;\n        if (epoch > 0 && seq % 20 == 0) {\n"
       "            startEpoch();\n            epoch--;\n        }\n")]),
    ("step 5: a merge changes the statistics", "LuceneCatalog.java",
     [("        if (newer != null) {\n", "        if (newer != null) {\n"
       "            if (epoch > 0 && newer.leaves().size() == 1 && reader.leaves().size() > 1) {\n"
       "                statistics = FrozenStatistics.count(newer);\n"
       "                scoring = new LuceneScoring(statistics);\n            }\n")]),
    ("step 5: the epoch number does not increase", "LuceneCatalog.java", [("        epoch++;\n", "        epoch = 1;\n")]),
    ("step 5: the cache keeps scoring with the statistics of the first epoch", "LuceneCatalog.java",
     [("        scoring = new LuceneScoring(statistics);\n",
       "        if (scoring == null) {\n            scoring = new LuceneScoring(statistics);\n        }\n")]),
    ("step 5: an epoch starts one change too late", "LuceneCatalog.java",
     [("++changesInEpoch >= changesPerEpoch", "++changesInEpoch > changesPerEpoch")]),
    ("step 5: a new epoch does not count the newest changes", "LuceneCatalog.java",
     [("statistics = FrozenStatistics.count(currentReader());", "statistics = FrozenStatistics.count(reader);")]),
    ("step 5: a change scores the entries of older epochs", CORE + "SmallEntries.java",
     [("if (entry.epoch() == epoch && entry.affectedBy(before, after, scoring)) {", "if (entry.affectedBy(before, after, scoring)) {")]),
    ("decision B: both answers use the frozen statistics", "EpochDrift.java",
     [("DEPTH_L, fresh), vector)", "DEPTH_L, frozen), vector)")]),
    ("decision B: the frozen statistics follow the changes", "EpochDrift.java",
     [("FrozenStatistics fresh = FrozenStatistics.count(reader);",
       "FrozenStatistics fresh = FrozenStatistics.count(reader);\n                if (applied == 30) {\n"
       "                    frozen = fresh;\n                }")]),
    ("decision B: the first difference is overwritten by later ones", "EpochDrift.java",
     [("Math.min(firstDifference.get(q), checkpoint)", "checkpoint")]),
    ("decision B: exactly 5% counts as too many", "EpochDrift.java", [("c.differing() * 20L > ", "c.differing() * 20L >= ")]),
    ("decision B: a checkpoint is measured one change too early", "EpochDrift.java",
     [("applied < checkpoint;", "applied < checkpoint - 1;")]),
    ("decision B: new collections use every brand", "SmallChanges.java",
     [("newTexts == NewTexts.SAME || p.category() == brand", "p.category() >= 0 || p.category() == brand")]),
    ("step 6: the cache is not told about changes", "EsciReplay.java",
     [("                    cache.apply(change, before == null ? null : before.analyzed(analysis));\n", "")]),
    ("step 6: the cache gets the new version as the old one", "EsciReplay.java",
     [("before == null ? null : before.analyzed(analysis)", "before == null ? null : (after == null ? before : after).analyzed(analysis)")]),
    ("step 6: brands differ by upper and lower case", "EsciData.java", [("brand.strip().toLowerCase(Locale.ROOT)", "brand.strip()")]),
    ("step 6: a query filters on products without a brand", "EsciReplay.java",
     [("byBrand && brand != ShopProduct.NO_BRAND && brands", "byBrand && brands")]),
    ("step 6: a query gets the vector of a product", "EsciData.java", [("vector(texts.length + query)", "vector(query)")]),
    ("step 6: another score from search is not noticed", "EsciReplay.java",
     [("Double.compare(own, fromSearch) != 0", "Double.isNaN(own)")]),
    ("step 6: lists with exactly 100 matches count as short", "EsciReplay.java", [("text < DEPTH_L ? 1 : 0", "text <= DEPTH_L ? 1 : 0")]),
    ("decision B, ESCI: an epoch of exactly 1,000 changes is not enough", "EsciDrift.java", [("same < NEEDED", "same <= NEEDED")]),
    ("decision B, ESCI: danger for new collections is not reported", "EsciDrift.java", [("return all < NEEDED ?", "return all < 0 ?")]),
    ("decision B, ESCI: a new collection starts with the farthest product", "EsciChanges.java",
     [("comparing(similarity::get).reversed()", "comparing(similarity::get)")]),
    ("decision B, ESCI: a text change keeps the old text", "EsciChanges.java", [("rowAndPrice[0] = nextRow();", "nextRow();")]),
    ("decision B, ESCI: the change mix is always BALANCED", "EsciChanges.java", [("this.mix = mix;", "this.mix = Mix.BALANCED;")]),
    ("decision B, ESCI: every seed makes the same changes and prices", "EsciDrift.java",
     [("0, 0, 1, 1, seed)", "0, 0, 1, 1, 7)"), ("new SplittableRandom(seed + 2_000_000)", "new SplittableRandom(2_000_000)")]),
]

if __name__ == "__main__":
    main(MUTATIONS, "search/src/main/java/hybridcache/search/", "search")

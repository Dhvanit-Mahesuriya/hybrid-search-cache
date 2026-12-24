"""Plants one bug at a time in the module search and records which tests fail.

Usage (from the repository root): python search/mutations.py [part of a bug name] [test filter]
Works like simulator/mutations.py, which holds the shared code and explains the options.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "simulator"))
from mutations import main  # noqa: E402

SCORE = "        return matches ? OptionalDouble.of((float) sum) : OptionalDouble.empty();"
TERM = """        return scorers.computeIfAbsent(term, t -> LuceneCatalog.BM25.scorer(1f, statistics.collection(),
                statistics.term(new BytesRef(t)))).score(count, storedLength);"""

MUTATIONS = [
    ("cache uses the exact length, not the rounded one", "LuceneScoring.java",
     [("                length = storedLength(product);", "                length = product.length();"),
      (TERM, """        var c = statistics.collection();
        long df = statistics.term(new BytesRef(term)).docFreq();
        float idf = (float) Math.log(1 + (c.docCount() - df + 0.5D) / (df + 0.5D));
        float average = (float) (c.sumTotalTermFreq() / (double) c.docCount());
        return idf - idf / (1f + count * (1f / (1.2f * (0.25f + 0.75f * storedLength / average))));""")]),
    ("search uses live statistics, not the frozen ones", "LuceneCatalog.java",
     [("IndexSearcher searcher = new FrozenSearcher(currentReader(), statistics);",
       "IndexSearcher searcher = new IndexSearcher(currentReader());\n        searcher.setSimilarity(BM25);")]),
    ("search freezes only the word counts, not the number of products", "LuceneCatalog.java",
     [("        public CollectionStatistics collectionStatistics(String field) {\n            return statistics.collection();",
       "        public CollectionStatistics collectionStatistics(String field) throws IOException {\n"
       "            return super.collectionStatistics(field);")]),
    ("deleted products are counted in the statistics", "FrozenStatistics.java",
     [("if (live == null || live.get(doc)) {", "if (doc >= 0) {")]),
    ("search uses the live count for a word that is new or occurred once", "LuceneCatalog.java",
     [("            return statistics.term(term.bytes());",
       "            TermStatistics frozen = statistics.term(term.bytes());\n"
       "            return frozen.totalTermFreq() > 1 ? frozen : new TermStatistics(term.bytes(), docFreq, totalTermFreq);")]),
    ("a new word counts as 0 products", "FrozenStatistics.java",
     [("UNSEEN = new Count(1, 1)", "UNSEEN = new Count(0, 0)")]),
    ("cache keeps its word scorers after the epoch ends", "LuceneScoring.java",
     [("private final Map<String, SimScorer> scorers", "private static final Map<String, SimScorer> scorers")]),
    ("cache adds the words as float, not double", "LuceneScoring.java",
     [("        double sum = 0;", "        float sum = 0;"), ("OptionalDouble.of((float) sum)", "OptionalDouble.of(sum)")]),
    ("cache does not round the sum to float", "LuceneScoring.java",
     [("OptionalDouble.of((float) sum)", "OptionalDouble.of(sum)")]),
    ("cache counts a repeated word once", "LuceneScoring.java",
     [(".score(count, storedLength);", ".score(1, storedLength);")]),
    ("cache gives score 0 where no word matches", "LuceneScoring.java",
     [(SCORE, "        return OptionalDouble.of((float) sum);")]),
    ("cache splits words at spaces, without the analyzer", "ShopProduct.java",
     [("analysis.termCounts(text)",
       "java.util.Arrays.stream(text.toLowerCase(java.util.Locale.ROOT).split(\"\\\\s+\")).filter(w -> !w.isEmpty())"
       ".collect(java.util.stream.Collectors.toMap(w -> w, w -> 1, Integer::sum))")]),
    ("cache has its own vector formula", "LuceneScoring.java",
     [("OptionalDouble.of(VectorScore.of(query.vector(), product.vector()))", "OptionalDouble.of(own(query.vector(), product.vector()))"),
      ("    float termScore(", "    private static float own(float[] a, float[] b) {\n        double sum = 0;\n"
       "        for (int i = 0; i < a.length; i++) {\n            sum += (double) a[i] * b[i];\n        }\n"
       "        return (float) ((1 + sum) / 2);\n    }\n\n    float termScore(")]),
    ("index stores vectors with half precision", "LuceneCatalog.java",
     [("        buffer.asFloatBuffer().put(vector);",
       "        for (float x : vector) {\n            buffer.putFloat(Float.float16ToFloat(Float.floatToFloat16(x)));\n        }")]),
    ("vector search still sees deleted products", "LuceneCatalog.java",
     [("if (live != null && !live.get(doc)) {", "if (live != null && doc < 0) {")]),
    ("an update keeps the old version in the index", "LuceneCatalog.java",
     [("writer.updateDocument(key(product.id()), doc);", "writer.addDocument(doc);")]),
    ("BM25 b = 0.7 in search and cache", "LuceneCatalog.java",
     [("new BM25Similarity(1.2f, 0.75f)", "new BM25Similarity(1.2f, 0.7f)")]),
]

if __name__ == "__main__":
    main(MUTATIONS, "search/src/main/java/hybridcache/search/", "search")

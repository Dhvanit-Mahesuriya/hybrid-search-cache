package hybridcache.search;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;
import hybridcache.core.SearchBackend;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.LongField;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.CollectionStatistics;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.FieldDoc;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.Scorer;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TermStatistics;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TopFieldCollectorManager;
import org.apache.lucene.search.Weight;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;

/**
 * The live products in a Lucene index, with exact search for both lists.
 *
 * <p>Made with a constructor, it is for one thread: changes and searches must not overlap. Made with
 * {@link #openForPipeline}, searches may run at the same time, but never together with a change, a {@link #refresh} or
 * a new epoch (D17). The caller's read-write lock ensures this.
 */
public final class LuceneCatalog implements SearchBackend, AutoCloseable {
    static final BM25Similarity BM25 = new BM25Similarity(1.2f, 0.75f);

    private static final String KEY = "key";
    private static final String ID = "id";
    private static final String VECTOR = "vector";
    private static final String PRICE = "price";
    private static final String CATEGORY = "category";
    /** The text as written, kept only to show it (M5): searches use the analysed field. */
    private static final String STORED_TEXT = "storedText";
    /** Number of the change that wrote this version of the product. Lets a check compare the index with the database. */
    private static final String LAST_SEQ = "lastSeq";
    /** Keys of the commit data: the last change in the commit, and the length of every vector. */
    static final String COMMIT_SEQ = "seq";
    static final String COMMIT_DIMENSIONS = "dimensions";
    /** Ties are decided here, while Lucene chooses the best matches, and not by a later sort (D16). */
    private static final Sort BY_SCORE_THEN_ID = new Sort(SortField.FIELD_SCORE, new SortField(ID, SortField.Type.LONG));
    private static final FieldType TEXT = new FieldType();

    static {
        TEXT.setTokenized(true);
        TEXT.setIndexOptions(IndexOptions.DOCS_AND_FREQS);
        TEXT.freeze();
    }

    private final TextAnalysis analysis;
    final IndexWriter writer;
    private DirectoryReader reader;
    private final long changesPerEpoch;
    private FrozenStatistics statistics;
    private LuceneScoring scoring;
    private long epoch = 0;
    private long changesInEpoch = 0;
    private long seq = 0;
    /** Length of every vector in the index. 0: no product yet. */
    private int dimensions = 0;
    /** True: searches use the reader as it is, and only {@link #refresh} replaces it. */
    private final boolean explicitRefresh;

    /** A new statistics epoch starts only when {@link #startEpoch} is called. */
    public LuceneCatalog(Directory directory, TextAnalysis analysis) {
        this(directory, analysis, Long.MAX_VALUE);
    }

    /**
     * After the first call of {@link #startEpoch}, a new epoch also starts by itself after every {@code changesPerEpoch}
     * changes. The last of these changes already belongs to the products that the new epoch counts.
     */
    public LuceneCatalog(Directory directory, TextAnalysis analysis, long changesPerEpoch) {
        this(directory, analysis, changesPerEpoch, false);
    }

    private LuceneCatalog(Directory directory, TextAnalysis analysis, long changesPerEpoch, boolean explicitRefresh) {
        if (changesPerEpoch < 1) {
            throw new IllegalArgumentException("changesPerEpoch must be >= 1: " + changesPerEpoch);
        }
        this.analysis = analysis;
        this.changesPerEpoch = changesPerEpoch;
        this.explicitRefresh = explicitRefresh;
        try {
            // In the pipeline, only commit() writes a commit. Closing must not write one: its number could be too old.
            writer = new IndexWriter(directory, new IndexWriterConfig(analysis.analyzer()).setSimilarity(BM25)
                    .setCommitOnClose(!explicitRefresh));
            reader = DirectoryReader.open(writer);
            Map<String, String> data = new HashMap<>();
            Iterable<Map.Entry<String, String>> last = writer.getLiveCommitData();
            if (last != null) {
                last.forEach(entry -> data.put(entry.getKey(), entry.getValue()));
            }
            seq = Long.parseLong(data.getOrDefault(COMMIT_SEQ, "0"));
            dimensions = Integer.parseInt(data.getOrDefault(COMMIT_DIMENSIONS, "0"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * For the pipeline (D17): opens the index in the folder, with the products and the change number of its last commit.
     * An empty folder gives an empty catalogue with number 0. No epoch is started.
     */
    public static LuceneCatalog openForPipeline(Directory directory, TextAnalysis analysis, long changesPerEpoch) {
        return new LuceneCatalog(directory, analysis, changesPerEpoch, true);
    }

    /** True if the folder holds a commit of an index. */
    public static boolean hasCommit(Directory directory) {
        try {
            return DirectoryReader.indexExists(directory);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Writes everything applied so far to disk, together with its change number, in one atomic step of Lucene. After a
     * crash, the index opens at the last commit, so its products and its number always belong together.
     */
    public void commit() {
        try {
            writer.setLiveCommitData(Map.of(COMMIT_SEQ, Long.toString(seq), COMMIT_DIMENSIONS, Integer.toString(dimensions)).entrySet());
            writer.commit();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Replaces the whole index by these products, as of change {@code seq}. {@code lastSeqs} gives for each product the
     * number of the change that wrote it. Used when there is no commit to start from.
     */
    public void rebuild(List<ShopProduct> products, List<Long> lastSeqs, long seq) {
        if (products.size() != lastSeqs.size()) {
            throw new IllegalArgumentException("one number for each product");
        }
        try {
            writer.deleteAll();
            dimensions = 0;
            for (int i = 0; i < products.size(); i++) {
                ShopProduct p = products.get(i);
                if (lastSeqs.get(i) > seq) {
                    throw new IllegalArgumentException("product " + p.id() + " is newer than change " + seq);
                }
                checkDimensions(p);
                writer.addDocument(document(p, lastSeqs.get(i)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        this.seq = seq;
        changesInEpoch = 0;
        refresh();
    }

    /** Makes the changes applied so far visible to searches. */
    public void refresh() {
        try {
            currentReader();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every live product with the number of the change that wrote it, from the current reader. For checks. */
    public Map<Long, Long> lastSeqs() {
        Map<Long, Long> result = new HashMap<>();
        try {
            for (LeafReaderContext leaf : searchReader().leaves()) {
                NumericDocValues ids = leaf.reader().getNumericDocValues(ID);
                NumericDocValues seqs = leaf.reader().getNumericDocValues(LAST_SEQ);
                Bits live = leaf.reader().getLiveDocs();
                for (int doc = 0; doc < leaf.reader().maxDoc(); doc++) {
                    if (live == null || live.get(doc)) {
                        ids.advanceExact(doc);
                        seqs.advanceExact(doc);
                        result.put(ids.longValue(), seqs.longValue());
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result;
    }

    /**
     * The products with these IDs as the current reader has them, in the order of the IDs; an ID that is not there is left
     * out. For showing results (M5), so they come from the same index state as the lists.
     */
    public Map<Long, ShopProduct> products(Collection<Long> ids) {
        Map<Long, ShopProduct> out = new LinkedHashMap<>();
        try {
            DirectoryReader r = searchReader();
            IndexSearcher searcher = new IndexSearcher(r);
            StoredFields stored = r.storedFields();
            for (long id : ids) {
                TopDocs top = searcher.search(new TermQuery(key(id)), 1);
                if (top.scoreDocs.length == 0 || out.containsKey(id)) {
                    continue;
                }
                int doc = top.scoreDocs[0].doc;
                LeafReaderContext leaf = r.leaves().get(ReaderUtil.subIndex(doc, r.leaves()));
                BinaryDocValues vectors = leaf.reader().getBinaryDocValues(VECTOR);
                vectors.advanceExact(doc - leaf.docBase);
                Document d = stored.document(doc);
                if (d.get(STORED_TEXT) == null) {
                    throw new IllegalStateException("product " + id + " was indexed without its text; rebuild the index");
                }
                out.put(id, new ShopProduct(id, d.get(STORED_TEXT), floats(vectors.binaryValue()),
                        d.getField(PRICE).numericValue().longValue(), d.getField(CATEGORY).numericValue().intValue()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** Ends without a commit, as a crash would: everything after the last commit is lost. */
    public void closeWithoutCommit() {
        try {
            reader.close();
            writer.rollback(); // also closes the writer
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Inserts a product or replaces its old version. A change that was applied before has no effect. */
    public void upsert(long changeSeq, ShopProduct product) {
        if (!isNew(changeSeq)) {
            return;
        }
        checkDimensions(product);
        try {
            writer.updateDocument(key(product.id()), document(product, changeSeq));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        applied(changeSeq);
    }

    private void checkDimensions(ShopProduct product) {
        if (dimensions == 0) {
            dimensions = product.vector().length;
        } else if (product.vector().length != dimensions) {
            throw new IllegalArgumentException("product " + product.id() + " has a vector of length " + product.vector().length
                    + ", the others have " + dimensions);
        }
    }

    private static Document document(ShopProduct product, long lastSeq) {
        Document doc = new Document();
        doc.add(new StringField(KEY, Long.toString(product.id()), Field.Store.NO));
        doc.add(new NumericDocValuesField(ID, product.id()));
        doc.add(new NumericDocValuesField(LAST_SEQ, lastSeq));
        doc.add(new Field(TextAnalysis.FIELD, product.text(), TEXT));
        doc.add(new BinaryDocValuesField(VECTOR, bytes(product.vector())));
        doc.add(new StoredField(STORED_TEXT, product.text()));
        doc.add(new LongField(PRICE, product.priceCents(), Field.Store.YES));
        doc.add(new LongField(CATEGORY, product.category(), Field.Store.YES));
        return doc;
    }

    public void delete(long changeSeq, long productId) {
        if (!isNew(changeSeq)) {
            return;
        }
        try {
            writer.deleteDocuments(key(productId));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        applied(changeSeq);
    }

    private boolean isNew(long changeSeq) {
        if (changeSeq < 1) {
            throw new IllegalArgumentException("change numbers start at 1: " + changeSeq);
        }
        return changeSeq > seq;
    }

    private void applied(long changeSeq) {
        seq = changeSeq;
        if (epoch > 0 && ++changesInEpoch >= changesPerEpoch) {
            startEpoch();
        }
    }

    /**
     * Starts a statistics epoch: counts the live products once. Every search and every score uses these numbers until
     * the next epoch starts. The epoch number tells the cache that its older entries are no longer valid.
     */
    public FrozenStatistics startEpoch() {
        try {
            statistics = FrozenStatistics.count(currentReader()); // also makes the last changes visible
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        scoring = new LuceneScoring(statistics);
        epoch++;
        changesInEpoch = 0;
        return statistics;
    }

    /** 0 before the first epoch. */
    @Override
    public long epoch() {
        return epoch;
    }

    /** Scores one product as a search of the current epoch would. It follows the catalogue into each new epoch. */
    public Scoring scoring() {
        return (kind, query, product) -> scoring.score(kind, query, product);
    }

    /** The scoring of the current epoch only. */
    LuceneScoring currentScoring() {
        return scoring;
    }

    @Override
    public long seq() {
        return seq;
    }

    /** Length of the vectors in this catalogue, or 0 while it has none. */
    public int dimensions() {
        return dimensions;
    }

    /** Refuses input that has no exact answer, also if no product matches: the cache would keep such a query. */
    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be >= 1: " + limit);
        }
        requireUsable(query);
        if (statistics == null) {
            throw new IllegalStateException("no statistics epoch started");
        }
        try {
            return switch (kind) {
                case TEXT -> textSearch(searchReader(), query, limit, statistics);
                case VECTOR -> vectorSearch(searchReader(), query, limit);
            };
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void requireUsable(Query query) {
        float[] vector = query.vector();
        if (dimensions != 0 && vector.length != dimensions) {
            throw new IllegalArgumentException("query " + query.key() + " has a vector of length " + vector.length
                    + ", the products have " + dimensions);
        }
        double squares = 0;
        for (float x : vector) {
            squares += (double) x * x;
        }
        if (!(squares <= Float.MAX_VALUE)) { // written so that NaN fails too; every dot product then stays finite
            throw new IllegalArgumentException("the vector of query " + query.key() + " has the squared length " + squares);
        }
    }

    /** The text list of the products in the reader, scored with the given statistics. */
    static List<ScoredId> textSearch(IndexReader reader, Query query, int limit, FrozenStatistics statistics) throws IOException {
        LuceneScoring.requireExactSums(query, statistics);
        IndexSearcher searcher = new FrozenSearcher(reader, statistics);
        // MUST: at least one word has to match. The filter decides which products count, but adds nothing to the score.
        var matching = new BooleanQuery.Builder().add(textQuery(query), BooleanClause.Occur.MUST)
                .add(filterQuery(query.filter()), BooleanClause.Occur.FILTER).build();
        // Integer.MAX_VALUE: count every match, so Lucene never stops early.
        var best = searcher.search(matching,
                new TopFieldCollectorManager(BY_SCORE_THEN_ID, limit, null, Integer.MAX_VALUE));
        List<ScoredId> result = new ArrayList<>(best.scoreDocs.length);
        for (ScoreDoc hit : best.scoreDocs) {
            Object[] key = ((FieldDoc) hit).fields;
            result.add(new ScoredId((Long) key[1], (Float) key[0]));
        }
        return result;
    }

    /** Scores every live product that passes the filter: O(N * (dimensions + log limit)). */
    static List<ScoredId> vectorSearch(IndexReader reader, Query query, int limit) throws IOException {
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        IndexSearcher searcher = new IndexSearcher(reader); // uses no statistics
        Weight filter = searcher.createWeight(searcher.rewrite(filterQuery(query.filter())), ScoreMode.COMPLETE_NO_SCORES, 1);
        for (LeafReaderContext leaf : searcher.getIndexReader().leaves()) {
            Scorer passing = filter.scorer(leaf);
            if (passing == null) {
                continue;
            }
            BinaryDocValues vectors = leaf.reader().getBinaryDocValues(VECTOR);
            NumericDocValues ids = leaf.reader().getNumericDocValues(ID);
            Bits live = leaf.reader().getLiveDocs();
            DocIdSetIterator docs = passing.iterator();
            for (int doc = docs.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = docs.nextDoc()) {
                if (live != null && !live.get(doc)) {
                    continue;
                }
                ids.advanceExact(doc);
                vectors.advanceExact(doc);
                best.add(new ScoredId(ids.longValue(), VectorScore.of(query.vector(), floats(vectors.binaryValue()))));
                if (best.size() > limit) {
                    best.poll();
                }
            }
        }
        List<ScoredId> result = new ArrayList<>(best);
        Collections.sort(result, ScoredId.RANK_ORDER);
        return result;
    }

    static org.apache.lucene.search.Query textQuery(Query query) {
        BooleanQuery.Builder any = new BooleanQuery.Builder();
        for (String term : query.terms()) {
            any.add(new TermQuery(new Term(TextAnalysis.FIELD, term)), BooleanClause.Occur.SHOULD);
        }
        return any.build();
    }

    /** The same rule as {@link Filter#passes}, which the cache uses. Both lists use this one query. */
    private static org.apache.lucene.search.Query filterQuery(Filter filter) {
        if (filter.equals(Filter.ANY)) {
            return MatchAllDocsQuery.INSTANCE;
        }
        BooleanQuery.Builder all = new BooleanQuery.Builder();
        all.add(LongField.newRangeQuery(PRICE, filter.minPriceCents(), filter.maxPriceCents()), BooleanClause.Occur.FILTER);
        if (filter.category() != Filter.ANY_CATEGORY) {
            all.add(LongField.newExactQuery(CATEGORY, filter.category()), BooleanClause.Occur.FILTER);
        }
        return all.build();
    }

    /** In the pipeline, the reader as it is: searches never open or close a reader there (D17). */
    private DirectoryReader searchReader() throws IOException {
        return explicitRefresh ? reader : currentReader();
    }

    /** Sees every change applied so far. */
    DirectoryReader currentReader() throws IOException {
        DirectoryReader newer = DirectoryReader.openIfChanged(reader, writer);
        if (newer != null) {
            reader.close();
            reader = newer;
        }
        return reader;
    }

    /** Lucene's search, but with the statistics of the epoch in place of those of the index. */
    private static final class FrozenSearcher extends IndexSearcher {
        private final FrozenStatistics statistics;

        FrozenSearcher(IndexReader reader, FrozenStatistics statistics) {
            super(reader);
            this.statistics = statistics;
            setSimilarity(BM25);
        }

        @Override
        public TermStatistics termStatistics(Term term, int docFreq, long totalTermFreq) {
            return statistics.term(term.bytes());
        }

        @Override
        public CollectionStatistics collectionStatistics(String field) {
            return statistics.collection();
        }
    }

    @Override
    public void close() {
        try (writer) {
            reader.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Term key(long productId) {
        return new Term(KEY, Long.toString(productId));
    }

    private static BytesRef bytes(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        buffer.asFloatBuffer().put(vector);
        return new BytesRef(buffer.array());
    }

    private static float[] floats(BytesRef bytes) {
        float[] vector = new float[bytes.length / Float.BYTES];
        ByteBuffer.wrap(bytes.bytes, bytes.offset, bytes.length).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(vector);
        return vector;
    }
}

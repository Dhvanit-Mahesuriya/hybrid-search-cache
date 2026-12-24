package hybridcache.search;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.core.SearchBackend;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.CollectionStatistics;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.FieldDoc;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TermStatistics;
import org.apache.lucene.search.TopFieldCollectorManager;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.search.similarities.Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;

/**
 * The live products in a Lucene index, with exact search for both lists. For one thread: changes and searches must not
 * overlap (M4 changes that).
 */
public final class LuceneCatalog implements SearchBackend, AutoCloseable {
    static final Similarity BM25 = new BM25Similarity(1.2f, 0.75f);

    private static final String KEY = "key";
    private static final String ID = "id";
    private static final String VECTOR = "vector";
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
    private FrozenStatistics statistics;
    private long seq = 0;

    public LuceneCatalog(Directory directory, TextAnalysis analysis) {
        this.analysis = analysis;
        try {
            writer = new IndexWriter(directory, new IndexWriterConfig(analysis.analyzer()).setSimilarity(BM25));
            reader = DirectoryReader.open(writer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Inserts a product or replaces its old version. A change that was applied before has no effect. */
    public void upsert(long changeSeq, ShopProduct product) {
        if (changeSeq <= seq) {
            return;
        }
        Document doc = new Document();
        doc.add(new StringField(KEY, Long.toString(product.id()), Field.Store.NO));
        doc.add(new NumericDocValuesField(ID, product.id()));
        doc.add(new Field(TextAnalysis.FIELD, product.text(), TEXT));
        doc.add(new BinaryDocValuesField(VECTOR, bytes(product.vector())));
        try {
            writer.updateDocument(key(product.id()), doc);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        seq = changeSeq;
    }

    public void delete(long changeSeq, long productId) {
        if (changeSeq <= seq) {
            return;
        }
        try {
            writer.deleteDocuments(key(productId));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        seq = changeSeq;
    }

    /**
     * Starts a statistics epoch: counts the live products once. Every search uses these numbers until the next call.
     * Cached entries of an older epoch must not be used any more (step 5 of M3).
     */
    public FrozenStatistics startEpoch() {
        try {
            statistics = FrozenStatistics.count(currentReader());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return statistics;
    }

    @Override
    public long seq() {
        return seq;
    }

    @Override
    public List<ScoredId> search(Query query, ListKind kind, int limit) {
        if (statistics == null) {
            throw new IllegalStateException("no statistics epoch started");
        }
        if (!query.filter().equals(Filter.ANY)) {
            throw new UnsupportedOperationException("filters are added in step 3 of M3");
        }
        try {
            return switch (kind) {
                case TEXT -> textSearch(query, limit);
                case VECTOR -> vectorSearch(query, limit);
            };
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<ScoredId> textSearch(Query query, int limit) throws IOException {
        // Integer.MAX_VALUE: count every match, so Lucene never stops early.
        IndexSearcher searcher = new FrozenSearcher(currentReader(), statistics);
        var best = searcher.search(textQuery(query),
                new TopFieldCollectorManager(BY_SCORE_THEN_ID, limit, null, Integer.MAX_VALUE));
        List<ScoredId> result = new ArrayList<>(best.scoreDocs.length);
        for (ScoreDoc hit : best.scoreDocs) {
            Object[] key = ((FieldDoc) hit).fields;
            result.add(new ScoredId((Long) key[1], (Float) key[0]));
        }
        return result;
    }

    /** Scores every live product: O(N * (dimensions + log limit)). */
    private List<ScoredId> vectorSearch(Query query, int limit) throws IOException {
        PriorityQueue<ScoredId> best = new PriorityQueue<>(ScoredId.RANK_ORDER.reversed());
        for (LeafReaderContext leaf : currentReader().leaves()) {
            BinaryDocValues vectors = leaf.reader().getBinaryDocValues(VECTOR);
            if (vectors == null) {
                continue;
            }
            NumericDocValues ids = leaf.reader().getNumericDocValues(ID);
            Bits live = leaf.reader().getLiveDocs();
            for (int doc = vectors.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = vectors.nextDoc()) {
                if (live != null && !live.get(doc)) {
                    continue;
                }
                ids.advanceExact(doc);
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

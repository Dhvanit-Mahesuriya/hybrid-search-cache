package hybridcache.search;

import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.store.Directory;

/**
 * Decision B (D16): after how many product changes do frozen statistics give another top 10 than fresh ones? The cache
 * takes no part.
 */
final class EpochDrift {
    static final int TOP_K = 10;
    static final int DEPTH_L = 100;
    static final int RRF_CONSTANT = 60;
    /** First difference of a query whose answer never differs: later than every checkpoint. */
    static final int NEVER = Integer.MAX_VALUE;

    private EpochDrift() {
    }

    /** A product change. {@code after} is null for a deletion. */
    record ShopChange(long productId, ShopProduct after) {
    }

    /** How many queries had another answer after this many changes, and for how many of them other products were in it. */
    record Checkpoint(int changes, int differing, int differentProducts) {
    }

    /** @param firstDifference for each query, the first checkpoint at which its answer differs, or {@link #NEVER} */
    record Result(List<Checkpoint> checkpoints, List<Integer> firstDifference) {
        /** The last checkpoint up to which at most 5% of the queries differ at every checkpoint. 0 if there is none. */
        int longestGoodEpoch() {
            int good = 0;
            for (Checkpoint c : checkpoints) {
                if (c.differing() * 20L > firstDifference.size()) {
                    return good;
                }
                good = c.changes();
            }
            return good;
        }
    }

    /** With an even number of values: the lower one of the two in the middle, so the shorter epoch. */
    static int median(List<Integer> values) {
        return values.stream().sorted().toList().get((values.size() - 1) / 2);
    }

    /** @param checkpoints numbers of changes, increasing */
    static Result measure(Directory directory, TextAnalysis analysis, List<ShopProduct> products, List<Query> queries,
                          Supplier<ShopChange> changes, List<Integer> checkpoints) throws IOException {
        List<Checkpoint> result = new ArrayList<>();
        List<Integer> firstDifference = new ArrayList<>(Collections.nCopies(queries.size(), NEVER));
        try (LuceneCatalog catalog = new LuceneCatalog(directory, analysis)) {
            long seq = 0;
            for (ShopProduct p : products) {
                catalog.upsert(++seq, p);
            }
            FrozenStatistics frozen = catalog.startEpoch();
            int applied = 0;
            for (int checkpoint : checkpoints) {
                for (; applied < checkpoint; applied++) {
                    ShopChange change = changes.get();
                    if (change.after() == null) {
                        catalog.delete(++seq, change.productId());
                    } else {
                        catalog.upsert(++seq, change.after());
                    }
                }
                IndexReader reader = catalog.currentReader();
                FrozenStatistics fresh = FrozenStatistics.count(reader);
                FrozenStatistics old = frozen;
                // Several searches at a time, all on this one reader. Asking the catalogue for its current reader is not safe
                // here: Lucene may open a new one and close this one, although no product changed.
                List<Difference> differences = queries.parallelStream().map(q -> compare(reader, q, old, fresh)).toList();
                int differing = 0;
                int differentProducts = 0;
                for (int q = 0; q < queries.size(); q++) {
                    if (differences.get(q) != Difference.NONE) {
                        differing++;
                        firstDifference.set(q, Math.min(firstDifference.get(q), checkpoint));
                    }
                    if (differences.get(q) == Difference.PRODUCTS) {
                        differentProducts++;
                    }
                }
                result.add(new Checkpoint(checkpoint, differing, differentProducts));
            }
        }
        return new Result(result, firstDifference);
    }

    private enum Difference { NONE, ORDER, PRODUCTS }

    private static Difference compare(IndexReader reader, Query query, FrozenStatistics frozen, FrozenStatistics fresh) {
        try {
            // The vector list uses no statistics, so one search serves both answers.
            List<Long> vector = ids(LuceneCatalog.vectorSearch(reader, query, DEPTH_L));
            List<Long> withFrozen = top(LuceneCatalog.textSearch(reader, query, DEPTH_L, frozen), vector);
            List<Long> withFresh = top(LuceneCatalog.textSearch(reader, query, DEPTH_L, fresh), vector);
            if (withFrozen.equals(withFresh)) {
                return Difference.NONE;
            }
            return Set.copyOf(withFrozen).equals(Set.copyOf(withFresh)) ? Difference.ORDER : Difference.PRODUCTS;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Long> top(List<ScoredId> text, List<Long> vector) {
        return Rrf.fuse(ids(text), vector, DEPTH_L, TOP_K, RRF_CONSTANT);
    }

    private static List<Long> ids(List<ScoredId> list) {
        return list.stream().map(ScoredId::productId).toList();
    }
}

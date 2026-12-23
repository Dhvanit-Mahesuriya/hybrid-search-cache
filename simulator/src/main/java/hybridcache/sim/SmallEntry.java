package hybridcache.sim;

import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;

import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * A small entry of D14 (rule 2): the query, its final top K, and for each list the key at place L, or null if the
 * list has fewer than L matches. It is never edited, only kept or deleted. D14 shows why that is always right.
 *
 * <p>Keeping only the result, and deleting it when a changed document's score passes a stored score, is a known
 * idea (Blanco et al., SIGIR 2010; Bai and Junqueira, SIGIR 2012). See docs/RELATED_WORK.md.
 */
record SmallEntry(Query query, List<Long> topK, ScoredId textKeyAtL, ScoredId vectorKeyAtL) {

    /** Both lists must hold at least their first min(L, matches) entries. Further entries are ignored. */
    static SmallEntry of(Query query, List<Long> topK, List<ScoredId> text, List<ScoredId> vector, int depthL) {
        return new SmallEntry(query, topK, keyAtL(text, depthL), keyAtL(vector, depthL));
    }

    private static ScoredId keyAtL(List<ScoredId> list, int depthL) {
        return list.size() < depthL ? null : list.get(depthL - 1);
    }

    /**
     * Rule 5: can this change alter the first L matches of a list? {@code before} and {@code after} are the versions
     * of the changed product, or null where there is none (an insert or a delete).
     */
    boolean affectedBy(Product before, Product after, Scoring scoring) {
        return affects(textKeyAtL, key(ListKind.TEXT, before, scoring), key(ListKind.TEXT, after, scoring))
                || affects(vectorKeyAtL, key(ListKind.VECTOR, before, scoring), key(ListKind.VECTOR, after, scoring));
    }

    private static boolean affects(ScoredId keyAtL, ScoredId oldKey, ScoredId newKey) {
        if (Objects.equals(oldKey, newKey)) {
            return false; // the same key, or no match in either version
        }
        if (keyAtL == null) {
            return true; // fewer than L matches: every match is among the first L
        }
        // The small entry does not know which products are among the first L, so the old key must be checked too.
        return ranksAtOrAbove(oldKey, keyAtL) || ranksAtOrAbove(newKey, keyAtL);
    }

    private static boolean ranksAtOrAbove(ScoredId key, ScoredId keyAtL) {
        return key != null && ScoredId.RANK_ORDER.compare(key, keyAtL) <= 0;
    }

    /** The key of one version of a product in one list, or null if it is not live, filtered out, or no match. */
    private ScoredId key(ListKind kind, Product version, Scoring scoring) {
        if (version == null || !query.filter().passes(version)) {
            return null;
        }
        OptionalDouble score = scoring.score(kind, query, version);
        return score.isPresent() ? new ScoredId(version.id(), score.getAsDouble()) : null;
    }
}

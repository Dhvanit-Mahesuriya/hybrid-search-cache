package hybridcache.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * One cached list (text or vector) for one query, kept in RANK_ORDER.
 *
 * <p>Invariant: it contains every live product that passes the filter, matches, and ranks at or above
 * {@code floor}. When {@code exhausted} is true it contains every such product and there is no floor.
 *
 * <p>The spare-entry idea comes from Yi et al., ICDE 2003 (see docs/RELATED_WORK.md).
 * Operations are O(D) because entries sit in an array list; D is at most a few hundred.
 */
public final class RankedList {
    private final List<ScoredId> entries;
    private ScoredId floor; // null when exhausted
    private boolean exhausted;

    private RankedList(List<ScoredId> entries, ScoredId floor, boolean exhausted) {
        this.entries = entries;
        this.floor = floor;
        this.exhausted = exhausted;
    }

    /**
     * Builds a list from a search that asked for D + 1 results in RANK_ORDER.
     * The extra result only tells us whether more than D matches exist.
     */
    public static RankedList build(List<ScoredId> searchResult, int capacityD) {
        if (searchResult.size() <= capacityD) {
            return new RankedList(new ArrayList<>(searchResult), null, true);
        }
        List<ScoredId> kept = new ArrayList<>(searchResult.subList(0, capacityD));
        return new RankedList(kept, kept.getLast(), false);
    }

    /**
     * Adds a matching product if the list is exhausted or the product ranks at or above the floor.
     * If the list then holds more than D entries, the last one is dropped and becomes the new floor.
     * Returns true if the stored entries changed.
     */
    public boolean offer(ScoredId candidate, int capacityD) {
        if (!exhausted && ScoredId.RANK_ORDER.compare(candidate, floor) > 0) {
            return false;
        }
        int pos = Collections.binarySearch(entries, candidate, ScoredId.RANK_ORDER);
        if (pos >= 0) {
            throw new IllegalStateException("product already in list: " + candidate);
        }
        entries.add(-pos - 1, candidate);
        if (entries.size() > capacityD) {
            ScoredId dropped = entries.removeLast();
            exhausted = false;
            floor = entries.getLast();
            return !dropped.equals(candidate);
        }
        return true;
    }

    /** Removes the product if present. The floor does not move: everything above it is still present. */
    public boolean remove(long productId) {
        return entries.removeIf(e -> e.productId() == productId);
    }

    public Optional<ScoredId> find(long productId) {
        return entries.stream().filter(e -> e.productId() == productId).findFirst();
    }

    /** True when fewer than L entries remain and more matches may exist below the floor. */
    public boolean needsRefill(int depthL) {
        return !exhausted && entries.size() < depthL;
    }

    public List<ScoredId> entries() {
        return Collections.unmodifiableList(entries);
    }

    public List<Long> ids() {
        return entries.stream().map(ScoredId::productId).toList();
    }

    public int size() {
        return entries.size();
    }

    public boolean exhausted() {
        return exhausted;
    }

    public Optional<ScoredId> floor() {
        return Optional.ofNullable(floor);
    }
}

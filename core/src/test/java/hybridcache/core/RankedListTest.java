package hybridcache.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RankedListTest {

    static ScoredId s(long id, double score) {
        return new ScoredId(id, score);
    }

    @Test
    void buildWithAtMostDMatchesIsExhausted() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 4)), 3);
        assertTrue(list.exhausted());
        assertEquals(Optional.empty(), list.floor());
        assertEquals(2, list.size());
    }

    @Test
    void buildWithMoreThanDMatchesKeepsDAndSetsFloor() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 4), s(3, 3), s(4, 2)), 3);
        assertFalse(list.exhausted());
        assertEquals(Optional.of(s(3, 3)), list.floor());
        assertEquals(List.of(s(1, 5), s(2, 4), s(3, 3)), list.entries());
    }

    @Test
    void emptyBuildIsExhausted() {
        RankedList list = RankedList.build(List.of(), 3);
        assertTrue(list.exhausted());
        assertEquals(0, list.size());
    }

    @Test
    void offerAboveFloorIsAdded() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        list.remove(1);
        assertTrue(list.offer(s(9, 2), 3));
        assertEquals(List.of(s(2, 3), s(9, 2), s(3, 1)), list.entries());
    }

    @Test
    void offerBelowFloorIsIgnored() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        list.remove(1);
        assertFalse(list.offer(s(9, 0.5), 3));
        assertEquals(2, list.size());
    }

    @Test
    void tieWithFloorScoreUsesProductId() {
        // floor is (3, 1.0). Same score, lower ID ranks above it; higher ID ranks below.
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        list.remove(1);
        assertTrue(list.offer(s(0, 1), 3));
        assertFalse(list.offer(s(7, 1), 3));
    }

    @Test
    void reinsertAtFloorKeyIsAdded() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        list.remove(3);
        assertTrue(list.offer(s(3, 1), 3));
        assertEquals(3, list.size());
    }

    @Test
    void offerIntoExhaustedListIsAlwaysAdded() {
        RankedList list = RankedList.build(List.of(s(1, 5)), 3);
        assertTrue(list.offer(s(2, -100), 3));
        assertTrue(list.exhausted());
    }

    @Test
    void overflowDropsLastAndSetsFloor() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1)), 3);
        assertTrue(list.exhausted());
        assertTrue(list.offer(s(4, 4), 3));
        assertFalse(list.exhausted());
        assertEquals(List.of(s(1, 5), s(4, 4), s(2, 3)), list.entries());
        assertEquals(Optional.of(s(2, 3)), list.floor());
    }

    @Test
    void offerBelowLastOfFullExhaustedListLeavesEntriesButEndsExhaustion() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1)), 3);
        assertFalse(list.offer(s(4, 0), 3));
        assertEquals(List.of(s(1, 5), s(2, 3), s(3, 1)), list.entries());
        assertFalse(list.exhausted());
        assertEquals(Optional.of(s(3, 1)), list.floor());
    }

    @Test
    void removeKeepsFloor() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        assertTrue(list.remove(3));
        assertEquals(Optional.of(s(3, 1)), list.floor());
        assertFalse(list.remove(42));
    }

    @Test
    void needsRefillOnlyWhenShortAndNotExhausted() {
        RankedList full = RankedList.build(List.of(s(1, 5), s(2, 3), s(3, 1), s(4, 0)), 3);
        assertFalse(full.needsRefill(2));
        full.remove(1);
        full.remove(2);
        assertTrue(full.needsRefill(2));

        RankedList exhausted = RankedList.build(List.of(s(1, 5)), 3);
        assertFalse(exhausted.needsRefill(2));
    }

    @Test
    void findReturnsStoredEntry() {
        RankedList list = RankedList.build(List.of(s(1, 5), s(2, 3)), 3);
        assertEquals(Optional.of(s(2, 3)), list.find(2));
        assertEquals(Optional.empty(), list.find(9));
    }
}

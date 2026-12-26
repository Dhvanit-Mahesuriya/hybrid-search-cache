package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** D20, section 2: the TTL panel keeps an answer for TTL answers, and marks it stale when it differs from a fresh one. */
class TtlPanelTest {
    @Test
    void anAnswerIsKeptForTtlAnswersAndMarkedStaleWhenTheFreshOneDiffers() {
        TtlPanel p = new TtlPanel(3);
        TtlPanel.Shown first = p.answer("q", List.of(1L, 2L));
        assertEquals(List.of(1L, 2L), first.ids());
        assertFalse(first.fromTtlCache());
        assertFalse(first.stale());
        assertEquals(0, first.age());

        TtlPanel.Shown second = p.answer("q", List.of(2L, 1L)); // a change reordered the fresh answer
        assertTrue(second.fromTtlCache());
        assertTrue(second.stale());
        assertEquals(List.of(1L, 2L), second.ids());
        assertEquals(1, second.age());

        TtlPanel.Shown third = p.answer("q", List.of(1L, 2L)); // the same as kept again: not stale
        assertTrue(third.fromTtlCache());
        assertFalse(third.stale());
        assertEquals(2, third.age());

        TtlPanel.Shown fourth = p.answer("q", List.of(2L, 1L)); // made at 0, serves 0, 1 and 2: expired at 3
        assertFalse(fourth.fromTtlCache());
        assertFalse(fourth.stale());
        assertEquals(List.of(2L, 1L), fourth.ids());
        assertEquals(4, p.answers());
        assertEquals(1, p.staleAnswers());
    }

    @Test
    void theClockCountsEveryAnswerOfEveryQuery() {
        TtlPanel p = new TtlPanel(2);
        p.answer("a", List.of(1L));
        p.answer("b", List.of(2L)); // answer 1: "a" is now 1 answer old
        TtlPanel.Shown a = p.answer("a", List.of(9L)); // answer 2: made at 0, serves 0 and 1 only
        assertFalse(a.fromTtlCache());
        assertEquals(List.of(9L), a.ids());
    }

    @Test
    void theKeptAnswerIsACopy() {
        TtlPanel p = new TtlPanel(10);
        List<Long> fresh = new ArrayList<>(List.of(1L, 2L));
        p.answer("q", fresh);
        fresh.set(0, 7L);
        assertEquals(List.of(1L, 2L), p.answer("q", List.of(1L, 2L)).ids());
    }

    @Test
    void atMostMaxEntriesAreKeptAndTheOldestGoesFirst() {
        TtlPanel p = new TtlPanel(1_000_000);
        p.answer("first", List.of(1L));
        p.answer("second", List.of(2L));
        p.answer("first", List.of(1L)); // a hit does not make it younger
        for (int i = 0; i < TtlPanel.MAX_ENTRIES - 1; i++) {
            p.answer("q" + i, List.of(3L));
        }
        assertEquals(TtlPanel.MAX_ENTRIES, p.size());
        assertFalse(p.answer("first", List.of(1L)).fromTtlCache()); // the oldest was removed
        assertTrue(p.answer("q0", List.of(3L)).fromTtlCache());
        assertEquals(TtlPanel.MAX_ENTRIES, p.size());
    }

    @Test
    void theTtlOfD20() {
        assertEquals(10_000, new TtlPanel().ttl());
        assertThrows(IllegalArgumentException.class, () -> new TtlPanel(0));
    }
}

package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.search.ShopProduct;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * While products are deleted and added again, every explain must show a cached answer that equals its fresh search: both
 * are made under one read lock, so no change can come between them. In the small catalogue every product is in every
 * vector list (20 products, depth 100), so each change deletes every entry: all these answers are misses.
 */
class ExplainDuringChangesTest {
    @Test
    void theCachedAnswerAlwaysEqualsTheFreshSearchOfTheSameMoment() throws Exception {
        try (Running running = Running.start()) {
            List<ShopProduct> products = running.shop.firstLoad();
            AtomicBoolean stop = new AtomicBoolean();
            AtomicInteger changes = new AtomicInteger();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread writer = Thread.ofPlatform().start(() -> {
                try {
                    for (int i = 0; !stop.get(); i++) {
                        ShopProduct p = products.get(i % products.size());
                        running.pipeline.store().deleteExisting(p.id());
                        running.pipeline.store().insertNew(p);
                        changes.addAndGet(2);
                    }
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            int explained = 0;
            try {
                long end = System.nanoTime() + 20_000_000_000L;
                while (System.nanoTime() < end && explained < 3000) {
                    for (String q : running.shop.queryTexts()) {
                        Map<String, Object> e = JsonReader.object(running.http.get("/api/explain?q=" + q.replace(" ", "+")).body());
                        assertEquals(true, e.get("same"), q + ": " + e.get("cached") + " but fresh " + e.get("fresh"));
                        explained++;
                    }
                }
            } finally {
                stop.set(true);
                writer.join();
            }
            assertEquals(null, failure.get());
            assertTrue(changes.get() > 100, "only " + changes.get() + " changes");
            System.out.println("explain during changes: " + explained + " answers, all equal to a fresh search; "
                    + changes.get() + " changes; " + running.pipeline.cacheStats());
        }
    }
}

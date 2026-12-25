package hybridcache.search;

import hybridcache.search.EpochDrift.ShopChange;
import hybridcache.search.SmallChanges.Mix;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * Simulated changes of real products (D16). New texts, vectors and brands come from products that were set aside, in the
 * given order. The same random numbers give the same changes.
 */
final class EsciChanges implements Supplier<ShopChange> {
    private final EsciData data;
    private final SplittableRandom random;
    private final Mix mix;
    private final long[] ids;
    private final int[] asideRows;
    private final List<Long> liveIds = new ArrayList<>();
    private final Map<Long, long[]> live = new HashMap<>(); // ID to row and price
    private int nextAside = 0;
    private ShopProduct before;

    EsciChanges(EsciData data, EsciReplay.Start start, int[] asideRows, Mix mix, SplittableRandom random) {
        this.data = data;
        this.random = random;
        this.mix = mix;
        this.ids = start.ids();
        this.asideRows = asideRows;
        for (int row : start.rows()) {
            ShopProduct p = start.products().get(row);
            liveIds.add(p.id());
            live.put(p.id(), new long[] {row, p.priceCents()});
        }
    }

    /** SAME: in random order. */
    static int[] shuffled(int[] rows, SplittableRandom random) {
        int[] result = rows.clone();
        for (int i = result.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int row = result[i];
            result[i] = result[j];
            result[j] = row;
        }
        return result;
    }

    /** NEW COLLECTION: one product, chosen at random, and then the others by their distance to it, nearest first. */
    static int[] newCollection(EsciData data, int[] rows, SplittableRandom random) {
        float[] center = data.product(rows[random.nextInt(rows.length)], 0, 0).vector();
        Map<Integer, Float> similarity = new HashMap<>();
        for (int row : rows) {
            similarity.put(row, VectorScore.of(center, data.product(row, 0, 0).vector()));
        }
        return Arrays.stream(rows).boxed().sorted(Comparator.<Integer, Float>comparing(similarity::get).reversed()
                .thenComparing(Comparator.naturalOrder())).mapToInt(Integer::intValue).toArray();
    }

    /** All rows from {@code from} on, in the order of the file. */
    static int[] rowsFrom(EsciData data, int from) {
        return IntStream.range(from, data.products()).toArray();
    }

    ShopProduct live(long id) {
        long[] rowAndPrice = live.get(id);
        return data.product((int) rowAndPrice[0], id, rowAndPrice[1]);
    }

    /** The version that the last change replaced or deleted, or null for an insert. */
    ShopProduct before() {
        return before;
    }

    @Override
    public ShopChange get() {
        int w = random.nextInt(100);
        if (w < mix.insert || liveIds.isEmpty()) {
            int row = nextRow();
            liveIds.add(ids[row]);
            live.put(ids[row], new long[] {row, EsciReplay.price(random)});
            before = null;
            return new ShopChange(ids[row], live(ids[row]));
        }
        int place = random.nextInt(liveIds.size());
        long id = liveIds.get(place);
        before = live(id);
        if (w < mix.insert + mix.delete) {
            liveIds.set(place, liveIds.getLast());
            liveIds.removeLast();
            live.remove(id);
            return new ShopChange(id, null);
        }
        long[] rowAndPrice = live.get(id);
        if (w < mix.insert + mix.delete + mix.price) {
            rowAndPrice[1] = EsciReplay.clip(rowAndPrice[1] * Math.exp(0.15 * random.nextGaussian()));
        } else {
            rowAndPrice[0] = nextRow();
        }
        return new ShopChange(id, live(id));
    }

    private int nextRow() {
        if (nextAside == asideRows.length) {
            throw new IllegalStateException("all " + nextAside + " products set aside are used");
        }
        return asideRows[nextAside++];
    }
}

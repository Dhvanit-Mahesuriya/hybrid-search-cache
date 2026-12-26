package hybridcache.search;

import hybridcache.core.Query;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The real products, queries and changes of the M6 savings runs (D19), made by the code of the M3 replay (D16) without
 * changing it. This class is in the package of that code, in the module {@code measure}, because the code is
 * package-private.
 *
 * <p>The catalogue is always the one of the D16 replay (seed {@link #CATALOGUE_SEED}): the same product IDs, prices and
 * query filters in every run. Only the changes depend on the run's seed.
 */
public final class EsciTraffic {
    /** The seed of the D16 replay: product IDs, simulated prices and the filters of the queries. */
    public static final long CATALOGUE_SEED = 402;
    /** Products set aside for inserts and text changes are the rows from here on (D16). */
    public static final int ASIDE_FROM = 100_000;

    /** One product change. {@code before} is null for an insert, {@code after} is null for a delete. */
    public record Write(long productId, ShopProduct before, ShopProduct after) {
    }

    private final EsciReplay.Start start;
    private final EsciChanges changes;

    private EsciTraffic(EsciReplay.Start start, EsciChanges changes) {
        this.start = start;
        this.changes = changes;
    }

    /**
     * @param products the first this many rows of the file (D16: 10,000 or 100,000)
     * @param mix BALANCED or PRICE_HEAVY; the rest of 100 is text changes (D9)
     * @param changeSeed the random numbers of the changes
     */
    public static EsciTraffic open(EsciData data, int products, String mix, long changeSeed) {
        if (products > ASIDE_FROM) {
            throw new IllegalArgumentException("at most " + ASIDE_FROM + " products; the rest are set aside");
        }
        EsciReplay.Start start = EsciReplay.start(data, new EsciReplay.Settings(products, ASIDE_FROM, 0, 0, 0, 0, CATALOGUE_SEED));
        EsciChanges changes = new EsciChanges(data, start, EsciChanges.rowsFrom(data, ASIDE_FROM), SmallChanges.Mix.valueOf(mix),
                new SplittableRandom(changeSeed));
        return new EsciTraffic(start, changes);
    }

    public List<ShopProduct> startingProducts() {
        return start.products();
    }

    /** The 5,000 queries, each with its filter (D16). Their order is that of the file. */
    public List<Query> queries() {
        return start.queries();
    }

    public Write nextChange() {
        EpochDrift.ShopChange next = changes.get();
        return new Write(next.productId(), changes.before(), next.after());
    }
}

package hybridcache.search;

import hybridcache.search.EpochDrift.ShopChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.function.Supplier;

/** Simulated changes of the small catalogue, by the rules of decision B (D16). The same seed gives the same changes. */
final class SmallChanges implements Supplier<ShopChange> {
    /** Shares of D9 in percent. The rest are text changes. */
    enum Mix {
        BALANCED(25, 25, 40), PRICE_HEAVY(10, 10, 75);

        final int insert;
        final int delete;
        final int price;

        Mix(int insert, int delete, int price) {
            this.insert = insert;
            this.delete = delete;
            this.price = price;
        }
    }

    enum NewTexts { SAME, NEW_COLLECTION }

    private static final long FIRST_NEW_ID = 1_001;

    // Not java.util.Random: its first numbers are nearly the same for neighbouring seeds, so for the brand too.
    private final SplittableRandom random;
    private final TextAnalysis analysis;
    private final Mix mix;
    private final List<String> words;
    private final List<ShopProduct> copied;
    private final List<ShopProduct> live;
    private long nextId = FIRST_NEW_ID;

    SmallChanges(TextAnalysis analysis, List<ShopProduct> catalogue, Mix mix, NewTexts newTexts, long seed) {
        this.random = new SplittableRandom(seed);
        this.analysis = analysis;
        this.mix = mix;
        TreeSet<String> distinct = new TreeSet<>();
        catalogue.forEach(p -> distinct.addAll(analysis.termCounts(p.text()).keySet()));
        this.words = List.copyOf(distinct);
        int brand = 1 + random.nextInt(catalogue.stream().mapToInt(ShopProduct::category).max().orElseThrow());
        this.copied = catalogue.stream().filter(p -> newTexts == NewTexts.SAME || p.category() == brand).toList();
        this.live = new ArrayList<>(catalogue);
    }

    @Override
    public ShopChange get() {
        int w = random.nextInt(100);
        if (w < mix.insert || live.isEmpty()) {
            ShopProduct model = copied.get(random.nextInt(copied.size()));
            ShopProduct p = new ShopProduct(nextId++, withOtherWord(model.text()), model.vector(), otherPrice(model), model.category());
            live.add(p);
            return new ShopChange(p.id(), p);
        }
        int place = random.nextInt(live.size());
        ShopProduct old = live.get(place);
        if (w < mix.insert + mix.delete) {
            live.remove(place);
            return new ShopChange(old.id(), null);
        }
        boolean price = w < mix.insert + mix.delete + mix.price;
        ShopProduct p = new ShopProduct(old.id(), price ? old.text() : withOtherWord(old.text()), old.vector(),
                price ? otherPrice(old) : old.priceCents(), old.category());
        live.set(place, p);
        return new ShopChange(p.id(), p);
    }

    /** One word of the text, chosen at random, becomes a random word of the catalogue. */
    private String withOtherWord(String text) {
        String[] parts = text.split(" ");
        int[] realWords = java.util.stream.IntStream.range(0, parts.length)
                .filter(i -> !analysis.termCounts(parts[i]).isEmpty()).toArray(); // "&" is no word
        parts[realWords[random.nextInt(realWords.length)]] = words.get(random.nextInt(words.size()));
        return String.join(" ", Arrays.asList(parts));
    }

    /** D9: times exp(N(0, 0.15^2)), rounded to cents, between 1 and 10,000 in the main currency unit. */
    private long otherPrice(ShopProduct p) {
        return Math.clamp(Math.round(p.priceCents() * Math.exp(0.15 * random.nextGaussian())), 100, 1_000_000);
    }
}

package hybridcache.search;

import hybridcache.core.Query;
import hybridcache.search.EpochDrift.Checkpoint;
import hybridcache.search.EpochDrift.Result;
import hybridcache.search.SmallChanges.Mix;
import hybridcache.search.SmallChanges.NewTexts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * Decision B (D16) on real products and queries. Each of the 40 runs is saved in its own file, so a stopped measurement
 * goes on where it was. The outcome is computed by the rules that were written before the first run.
 */
final class EsciDrift {
    static final List<Integer> CHECKPOINTS = List.of(1, 2, 5, 10, 20, 50, 100, 200, 500, 1_000, 2_000, 5_000, 10_000);
    static final int QUERIES = 1_000;
    static final int NEEDED = 1_000;
    private static final int ASIDE_FROM = 100_000;
    private static final List<Integer> SIZES = List.of(10_000, 100_000);
    private static final List<Long> SEEDS = List.of(311L, 312L, 313L, 314L, 315L);

    private EsciDrift() {
    }

    record Cell(int products, Mix mix, NewTexts newTexts) {
    }

    enum Outcome { NO_DANGER, DANGER_ONLY_FOR_NEW_COLLECTIONS, DANGER }

    /** @param defaultLength the epoch length that the rules give, or 0 if they give none */
    record Decision(Outcome outcome, int defaultLength) {
    }

    /** @param medians for each of the 8 cells, the median over the seeds of the longest good epoch */
    static Decision decide(Map<Cell, Integer> medians) {
        if (!medians.keySet().equals(Set.copyOf(cells()))) {
            throw new IllegalArgumentException("a cell is missing: " + medians.keySet());
        }
        int same = Collections.min(valuesOf(medians, NewTexts.SAME));
        int all = Math.min(same, Collections.min(valuesOf(medians, NewTexts.NEW_COLLECTION)));
        if (same < NEEDED) {
            return new Decision(Outcome.DANGER, 0);
        }
        return all < NEEDED ? new Decision(Outcome.DANGER_ONLY_FOR_NEW_COLLECTIONS, same) : new Decision(Outcome.NO_DANGER, all);
    }

    private static Collection<Integer> valuesOf(Map<Cell, Integer> medians, NewTexts newTexts) {
        return medians.entrySet().stream().filter(e -> e.getKey().newTexts() == newTexts).map(Map.Entry::getValue).toList();
    }

    static Result run(EsciData data, Cell cell, long seed, int asideFrom, int queryCount, List<Integer> checkpoints, Directory index)
            throws IOException {
        EsciReplay.Start start = EsciReplay.start(data, new EsciReplay.Settings(cell.products(), asideFrom, 0, 0, 1, 1, seed));
        SplittableRandom random = new SplittableRandom(seed + 2_000_000);
        int[] chosen = EsciChanges.shuffled(IntStream.range(0, start.queries().size()).toArray(), random.split());
        List<Query> queries = IntStream.of(chosen).limit(queryCount).mapToObj(start.queries()::get).toList();
        int[] aside = EsciChanges.rowsFrom(data, asideFrom);
        SplittableRandom order = random.split();
        int[] rows = inOrder(cell.newTexts(), data, aside, order);
        return EpochDrift.measure(index, new TextAnalysis(), start.products(), queries,
                new EsciChanges(data, start, rows, cell.mix(), random.split()), checkpoints);
    }

    static int[] inOrder(NewTexts newTexts, EsciData data, int[] aside, SplittableRandom random) {
        return switch (newTexts) {
            case SAME -> EsciChanges.shuffled(aside, random);
            case NEW_COLLECTION -> EsciChanges.newCollection(data, aside, random);
        };
    }

    static List<Cell> cells() {
        List<Cell> cells = new ArrayList<>();
        for (int products : SIZES) {
            for (Mix mix : Mix.values()) {
                for (NewTexts newTexts : NewTexts.values()) {
                    cells.add(new Cell(products, mix, newTexts));
                }
            }
        }
        return cells;
    }

    static String toText(Result r) {
        return r.checkpoints().stream().map(c -> c.changes() + "," + c.differing() + "," + c.differentProducts())
                .collect(Collectors.joining("\n")) + "\nfirst difference of each query: "
                + r.firstDifference().stream().map(SmallCatalogueDrift::changes).collect(Collectors.joining(" ")) + "\n";
    }

    static Result fromText(List<String> lines) {
        List<Checkpoint> checkpoints = new ArrayList<>();
        for (String line : lines) {
            if (line.startsWith("first difference")) {
                return new Result(checkpoints, Stream.of(line.substring(line.indexOf(':') + 2).split(" "))
                        .map(f -> f.equals("never") ? EpochDrift.NEVER : Integer.valueOf(f)).toList());
            }
            if (Character.isDigit(line.charAt(0))) {
                int[] f = Stream.of(line.split(",")).mapToInt(Integer::parseInt).toArray();
                checkpoints.add(new Checkpoint(f[0], f[1], f[2]));
            }
        }
        throw new IllegalArgumentException("the file is not complete");
    }

    /** Reads a saved run, but only a complete one of this version: a summary must not mix programs. */
    static Result saved(List<String> lines, String version, int queries, List<Integer> checkpoints) {
        if (!lines.getFirst().endsWith(" Version " + version)) {
            throw new IllegalStateException("version " + version + " cannot use a run of another version: " + lines.getFirst());
        }
        Result r = fromText(lines);
        if (r.firstDifference().size() != queries || !r.checkpoints().stream().map(Checkpoint::changes).toList().equals(checkpoints)) {
            throw new IllegalStateException("the run has other queries or checkpoints");
        }
        return r;
    }

    static String summary(Map<Cell, List<Result>> results) {
        StringBuilder out = new StringBuilder();
        Map<Cell, Integer> medians = new LinkedHashMap<>();
        results.forEach((cell, runs) -> {
            List<Integer> good = runs.stream().map(Result::longestGoodEpoch).toList();
            medians.put(cell, EpochDrift.median(good));
            List<Integer> first = runs.stream().flatMap(r -> r.firstDifference().stream()).toList();
            out.append("\n== %,d products, %s, %s\n".formatted(cell.products(), cell.mix(), cell.newTexts()))
                    .append("longest good epoch: median ").append(medians.get(cell)).append(", worst ").append(Collections.min(good))
                    .append(", per seed ").append(good)
                    .append("\nfirst difference of a query, at or before: earliest ").append(SmallCatalogueDrift.changes(Collections.min(first)))
                    .append(", median ").append(SmallCatalogueDrift.changes(EpochDrift.median(first))).append(", never ")
                    .append(first.stream().filter(f -> f == EpochDrift.NEVER).count()).append(" of ").append(first.size())
                    .append("\nchanges, share of queries that differ, share with other products:\n");
            for (int i = 0; i < runs.getFirst().checkpoints().size(); i++) {
                int at = i;
                int differing = runs.stream().mapToInt(r -> r.checkpoints().get(at).differing()).sum();
                int products = runs.stream().mapToInt(r -> r.checkpoints().get(at).differentProducts()).sum();
                out.append("%,8d %7.2f%% %7.2f%%\n".formatted(runs.getFirst().checkpoints().get(i).changes(),
                        100.0 * differing / first.size(), 100.0 * products / first.size()));
            }
        });
        Decision d = decide(medians);
        return out.append("\nOutcome by the rules of D16: ").append(d.outcome()).append(", default epoch length ")
                .append(d.defaultLength() == 0 ? "none" : d.defaultLength() + " changes").append('\n').toString();
    }

    /** Usage: EsciDrift DATA OUT [SEEDS]. Without SEEDS: all five, and then the summary. */
    public static void main(String[] args) throws IOException {
        String version = SmallCatalogueDrift.version();
        if (version.endsWith("-dirty")) {
            throw new IllegalStateException("commit first: " + version);
        }
        Path dataDir = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Files.createDirectories(out);
        List<Long> seeds = args.length > 2 ? Stream.of(args[2].split(",")).map(Long::valueOf).toList() : SEEDS;
        EsciData data = EsciData.load(dataDir, new TextAnalysis());
        Map<Cell, List<Result>> results = new LinkedHashMap<>();
        for (Cell cell : cells()) {
            for (long seed : seeds) {
                String name = "n" + cell.products() + "-" + cell.mix() + "-" + cell.newTexts() + "-s" + seed;
                Path file = out.resolve(name + ".txt");
                if (!Files.exists(file)) {
                    long time = System.nanoTime();
                    Path index = Files.createTempDirectory(dataDir, "index-drift-");
                    Result r;
                    try (Directory directory = FSDirectory.open(index)) {
                        r = run(data, cell, seed, ASIDE_FROM, QUERIES, CHECKPOINTS, directory);
                    }
                    try (Stream<Path> files = Files.list(index)) {
                        for (Path f : files.toList()) {
                            Files.delete(f);
                        }
                    }
                    Files.delete(index);
                    Path unfinished = out.resolve(name + ".tmp");
                    Files.writeString(unfinished, "Real ESCI products and queries, simulated prices, filters and changes. Version " + version
                            + "\nchanges,queries that differ,queries with other products\n" + toText(r));
                    Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE);
                    System.out.printf("%s: longest good epoch %d, %.0f s%n", name, r.longestGoodEpoch(), (System.nanoTime() - time) / 1e9);
                }
                results.computeIfAbsent(cell, c -> new ArrayList<>()).add(saved(Files.readAllLines(file), version, QUERIES, CHECKPOINTS));
            }
        }
        if (seeds.equals(SEEDS)) {
            String summary = "Decision B (D16) on ESCI: real products and queries, simulated prices, filters and changes. Version " + version
                    + ".\n1,000 queries for each of the seeds 311 to 315. The search index was on disk.\n" + summary(results);
            Files.writeString(out.resolve("summary.txt"), summary);
            System.out.print(summary);
        }
    }
}

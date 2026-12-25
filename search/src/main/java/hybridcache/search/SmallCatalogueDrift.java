package hybridcache.search;

import hybridcache.core.Query;
import hybridcache.search.EpochDrift.Checkpoint;
import hybridcache.search.EpochDrift.Result;
import hybridcache.search.SmallChanges.Mix;
import hybridcache.search.SmallChanges.NewTexts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;
import java.util.stream.IntStream;
import org.apache.lucene.store.ByteBuffersDirectory;

/**
 * Decision B (D16) on the small catalogue. It tests the method and decides nothing.
 * Usage, from the repository root: ./gradlew :search:smallCatalogueDrift (writes to runs/m3/drift-small)
 */
final class SmallCatalogueDrift {
    private static final int CHANGES = 240;
    private static final int[] SHOWN = {1, 5, 10, 20, 50, 100, 240};

    private SmallCatalogueDrift() {
    }

    public static void main(String[] args) throws IOException {
        String version = version();
        if (version.endsWith("-dirty")) {
            throw new IllegalStateException("commit first: " + version);
        }
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        TextAnalysis analysis = new TextAnalysis();
        List<ShopProduct> catalogue = SmallCatalogue.load();
        List<Query> queries = SmallCatalogue.queries(analysis);
        List<Integer> checkpoints = IntStream.rangeClosed(1, CHANGES).boxed().toList();
        StringBuilder drift = new StringBuilder("mix,newTexts,seed,changes,queriesThatDiffer,queriesWithOtherProducts\n");
        StringBuilder first = new StringBuilder("mix,newTexts,seed,query,firstDifference\n");
        StringBuilder summary = new StringBuilder("""
                Decision B (D16) on the small catalogue: %d invented products, %d queries, %d simulated changes, seeds 301 to 310.
                It tests the method and decides nothing. Version %s.
                An answer differs if the top 10 with frozen statistics is not the top 10 with fresh statistics.
                """.formatted(catalogue.size(), queries.size(), CHANGES, version));
        for (Mix mix : Mix.values()) {
            for (NewTexts newTexts : NewTexts.values()) {
                List<Result> results = new ArrayList<>();
                for (long seed = 301; seed <= 310; seed++) {
                    Result r = EpochDrift.measure(new ByteBuffersDirectory(), analysis, catalogue, queries,
                            new SmallChanges(analysis, catalogue, mix, newTexts, seed), checkpoints);
                    results.add(r);
                    String run = mix + "," + newTexts + "," + seed + ",";
                    for (Checkpoint c : r.checkpoints()) {
                        drift.append(run).append(c.changes()).append(',').append(c.differing()).append(',')
                                .append(c.differentProducts()).append('\n');
                    }
                    for (int q = 0; q < queries.size(); q++) {
                        first.append(run).append(q + 1).append(',').append(changes(r.firstDifference().get(q))).append('\n');
                    }
                }
                summarize(summary, mix + ", " + newTexts, results, queries.size());
            }
        }
        Files.writeString(out.resolve("drift.csv"), drift, StandardCharsets.UTF_8);
        Files.writeString(out.resolve("first-difference.csv"), first, StandardCharsets.UTF_8);
        Files.writeString(out.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
        System.out.print(summary);
    }

    private static void summarize(StringBuilder out, String name, List<Result> results, int queries) {
        List<Integer> good = results.stream().map(Result::longestGoodEpoch).toList();
        out.append("\n== ").append(name).append('\n');
        out.append("longest good epoch: median ").append(EpochDrift.median(good)).append(", worst ")
                .append(good.stream().min(Integer::compare).orElseThrow()).append(", per seed ").append(good).append('\n');
        List<Integer> all = results.stream().flatMap(r -> r.firstDifference().stream()).toList();
        out.append("first difference of a query: earliest ").append(changes(all.stream().min(Integer::compare).orElseThrow()))
                .append(", median ").append(changes(EpochDrift.median(all))).append(", never ")
                .append(all.stream().filter(f -> f == EpochDrift.NEVER).count()).append(" of ").append(all.size()).append('\n');
        out.append("changes           ");
        for (int n : SHOWN) {
            out.append("%7d".formatted(n));
        }
        line(out, "differ            ", results, queries, Checkpoint::differing);
        line(out, "other products    ", results, queries, Checkpoint::differentProducts);
        out.append('\n');
    }

    /** Share of the queries of all seeds. */
    private static void line(StringBuilder out, String name, List<Result> results, int queries, ToIntFunction<Checkpoint> count) {
        out.append('\n').append(name);
        for (int n : SHOWN) {
            int sum = results.stream().mapToInt(r -> count.applyAsInt(r.checkpoints().get(n - 1))).sum();
            out.append("%6.1f%%".formatted(100.0 * sum / (queries * results.size())));
        }
    }

    static String changes(int firstDifference) {
        return firstDifference == EpochDrift.NEVER ? "never" : Integer.toString(firstDifference);
    }

    static String version() throws IOException {
        return version(Path.of("."));
    }

    static String version(Path folder) throws IOException {
        Process git = new ProcessBuilder("git", "describe", "--always", "--dirty").directory(folder.toFile()).redirectErrorStream(true)
                .start();
        String answer = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (git.onExit().join().exitValue() != 0) {
            throw new IllegalStateException("no version: " + answer);
        }
        return answer;
    }
}

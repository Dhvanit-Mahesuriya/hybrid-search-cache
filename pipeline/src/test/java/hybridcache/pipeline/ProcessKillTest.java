package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Query;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real crashes (D17): a second JVM writes, applies and searches, and is killed at a random moment with
 * {@code destroyForcibly}, which is TerminateProcess on Windows and SIGKILL elsewhere. Then the pipeline starts again in
 * this JVM, on the same database and index folder, and must recover to correct results.
 */
class ProcessKillTest {
    private static final int KILLS = 3;
    @TempDir
    Path folder;

    @Test
    void aKilledProcessRecoversToCorrectResults() throws Exception {
        SplittableRandom random = new SplittableRandom(11);
        List<Query> queries = Queries.random(30, random);
        Path indexFolder = folder.resolve("index");
        List<String> report = new ArrayList<>();
        try (TestDatabase db = TestDatabase.start()) {
            Products.emptySchema(db.dataSource());
            for (int kill = 1; kill <= KILLS; kill++) {
                long before = new ProductStore(db.dataSource(), Products.DIMENSIONS, CrashPoints.NONE).lastSeq();
                Process child = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-Xmx256m",
                        "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", System.getProperty("java.class.path"),
                        KillTarget.class.getName(), db.jdbcUrl(), indexFolder.toString(), Integer.toString(kill))
                        .redirectErrorStream(true).start();
                BufferedReader out = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
                CompletableFuture<String> ready = CompletableFuture.supplyAsync(() -> waitFor(out, "READY"));
                assertEquals("READY", ready.get(60, TimeUnit.SECONDS));
                long wait = 1_000 + random.nextInt(2_000);
                Thread.sleep(wait);
                child.destroyForcibly();
                assertTrue(child.waitFor(30, TimeUnit.SECONDS));
                CompletableFuture.runAsync(() -> waitFor(out, "never")); // drain what is left

                try (Directory index = FSDirectory.open(indexFolder);
                     Pipeline pipeline = Pipeline.start(db.dataSource(), index, Products.DIMENSIONS, PipelineTest.SMALL)) {
                    Pipeline.Stats stats = pipeline.stats();
                    assertEquals(stats.databaseSeq(), stats.appliedSeq());
                    assertTrue(stats.databaseSeq() > before + 5, "the child made changes: " + (stats.databaseSeq() - before));
                    assertEquals(List.of(), Pipeline.differences(pipeline.store().snapshot(), pipeline.indexContents()));
                    for (int round = 0; round < 2; round++) {
                        for (Query q : queries) {
                            assertTrue(pipeline.compare(q).same(), q.key());
                        }
                    }
                    String line = "kill %d after %d ms: %d changes by the child, %d applied again after the restart, exit code %d"
                            .formatted(kill, wait, stats.databaseSeq() - before, stats.applied(), child.exitValue());
                    report.add(line);
                    System.out.println(line);
                }
            }
        }
        assertEquals(KILLS, report.size());
    }

    private static String waitFor(BufferedReader out, String wanted) {
        try {
            for (String line = out.readLine(); line != null; line = out.readLine()) {
                if (line.equals(wanted)) {
                    return line;
                }
                if (!wanted.equals("never")) {
                    System.out.println("child: " + line);
                }
            }
            return "ended";
        } catch (IOException e) {
            return "ended";
        }
    }
}

package hybridcache.pipeline;

import hybridcache.core.Query;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The program that {@link ProcessKillTest} starts in a second JVM and kills. It changes products and searches without end:
 * the relay thread applies the changes while this thread writes and reads.
 */
public final class KillTarget {
    private KillTarget() {
    }

    /** Arguments: JDBC URL, index folder, seed. */
    public static void main(String[] args) throws IOException {
        PGSimpleDataSource database = new PGSimpleDataSource();
        database.setUrl(args[0]);
        SplittableRandom random = new SplittableRandom(Long.parseLong(args[2]));
        List<Query> queries = Queries.random(20, random);
        try (Directory index = FSDirectory.open(Path.of(args[1]))) {
            Pipeline pipeline = Pipeline.start(database, index, Products.DIMENSIONS, PipelineTest.SMALL);
            pipeline.startRelay(1);
            System.out.println("READY");
            System.out.flush();
            while (true) {
                long id = random.nextInt(200);
                if (random.nextInt(5) == 0) {
                    pipeline.store().delete(id);
                } else {
                    pipeline.store().upsert(Products.random(id, random));
                }
                pipeline.search(queries.get(random.nextInt(queries.size())));
                if (pipeline.relayFailure() != null) {
                    throw new IllegalStateException(pipeline.relayFailure());
                }
            }
        }
    }
}

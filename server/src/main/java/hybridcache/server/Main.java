package hybridcache.server;

import hybridcache.pipeline.CrashPoints;
import hybridcache.pipeline.Pipeline;
import hybridcache.pipeline.ProductStore;
import hybridcache.search.ShopProduct;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * Starts the Rank Lab: PostgreSQL (embedded, its files kept in the state folder), the pipeline, and the HTTP server on
 * 127.0.0.1.
 *
 * <pre>
 * java ... hybridcache.server.Main --data ../data --state ../rank-lab-state [--port 8080]
 * java ... hybridcache.server.Main --small --state ../rank-lab-small            (the hand-written catalogue)
 * </pre>
 *
 * <p>At the first start the database is empty: the products are written by the first load (D18), and the index is built
 * from a snapshot. Later starts open both as they are, with a new statistics epoch and an empty cache (D17).
 */
public final class Main {
    private Main() {
    }

    /** PostgreSQL with its data in {@code state/database}, kept between starts; {@code binaries}: where it is unpacked. */
    static EmbeddedPostgres startDatabase(Path state, java.io.File binaries) throws IOException {
        Files.createDirectories(state);
        if (state.getFileSystem().supportedFileAttributeViews().contains("posix")) { // before anything in it is used (D20)
            Files.setPosixFilePermissions(state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        EmbeddedPostgres.Builder builder = EmbeddedPostgres.builder();
        String password = DatabasePassword.forStart(state); // stops here if the password file is lost (D20)
        if (!password.isEmpty()) {
            builder.setConnectConfig("password", password);
        }
        return builder
                .setOverrideWorkingDirectory(binaries)
                .setDataDirectory(state.resolve("database"))
                .setCleanDataDirectory(false) // so pg_hba.conf is written only once, when the folder is made (D20)
                // embedded-postgres starts the server for tests, with fsync off. This database is kept, so it must sync.
                .setServerConfig("fsync", "on")
                .setServerConfig("synchronous_commit", "on")
                .setServerConfig("listen_addresses", "127.0.0.1")
                .start();
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = options(args);
        Path state = Path.of(options.getOrDefault("state", "rank-lab-state")).toAbsolutePath().normalize();
        int port = Integer.parseInt(options.getOrDefault("port", "8080"));
        long started = System.nanoTime();
        Shop shop;
        if (options.containsKey("small")) {
            shop = Shop.small();
        } else {
            Path data = Path.of(options.getOrDefault("data", "../data")).toAbsolutePath().normalize();
            if (!Files.exists(data.resolve("vectors.f32"))) {
                System.err.println("No real data in " + data + ". Make it with search/prepare_esci.py (see README), or start with --small.");
                System.exit(2);
            }
            shop = Shop.esci(data);
        }
        Files.createDirectories(state);
        EmbeddedPostgres postgres = startDatabase(state, state.resolve("postgres").toFile());
        DataSource database = DatabasePassword.secure(postgres, state); // D20: before anything is written
        Directory index = FSDirectory.open(state.resolve("index"));
        ProductStore.createTables(database);
        boolean firstLoad;
        long loadMillis = 0;
        try (ProductStore store = new ProductStore(database, shop.dimensions(), CrashPoints.NONE)) {
            firstLoad = store.lastSeq() == 0 && store.isEmpty();
            if (firstLoad) {
                if (Files.exists(state.resolve("index")) && hasFiles(state.resolve("index"))) {
                    // An index without its database cannot be trusted: it may come from another one.
                    throw new IllegalStateException("the database is empty but " + state.resolve("index")
                            + " holds an index; remove that folder and start again");
                }
                long t = System.nanoTime();
                List<ShopProduct> products = shop.firstLoad();
                store.loadInitial(products);
                loadMillis = (System.nanoTime() - t) / 1_000_000;
            }
        }
        long t = System.nanoTime();
        Pipeline pipeline = Pipeline.start(database, index, shop.dimensions(), Pipeline.Settings.defaults());
        long pipelineMillis = (System.nanoTime() - t) / 1_000_000;
        pipeline.startRelay(10);
        ApiServer server = ApiServer.start(pipeline, shop, port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            pipeline.close();
            try {
                postgres.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }));
        System.gc();
        Runtime rt = Runtime.getRuntime();
        System.out.printf(Locale.ROOT, "%s start: %d products in the index, %d queries, change %d%n",
                firstLoad ? "First" : "Later", pipeline.indexContents().size(), shop.queryCount(), pipeline.stats().appliedSeq());
        System.out.printf(Locale.ROOT, "first load %.1f s, pipeline start (with the rebuild at a first start) %.1f s, total %.1f s%n",
                loadMillis / 1000.0, pipelineMillis / 1000.0, (System.nanoTime() - started) / 1e9);
        System.out.printf(Locale.ROOT, "on disk: database %.1f MB, index %.1f MB, in %s%n",
                size(state.resolve("database")) / 1e6, size(state.resolve("index")) / 1e6, state);
        System.out.printf(Locale.ROOT, "heap in use after a GC: %.0f MB of at most %.0f MB%n",
                (rt.totalMemory() - rt.freeMemory()) / 1e6, rt.maxMemory() / 1e6);
        System.out.println("Rank Lab: http://127.0.0.1:" + server.port() + "/");
    }

    private static boolean hasFiles(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.findAny().isPresent();
        }
    }

    private static long size(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--small" -> out.put("small", "");
                case "--data", "--state", "--port" -> {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(args[i] + " needs a value");
                    }
                    out.put(args[i].substring(2), args[++i]);
                }
                default -> throw new IllegalArgumentException("unknown option " + args[i] + "; use --data, --small, --state, --port");
            }
        }
        return out;
    }
}

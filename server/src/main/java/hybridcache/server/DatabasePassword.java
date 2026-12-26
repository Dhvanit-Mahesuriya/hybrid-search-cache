package hybridcache.server;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * A password for the Rank Lab's database (D20, section 1). embedded-postgres sets up {@code trust}: any local program
 * could connect and change products without the outbox. This class gives the user {@code postgres} a random password,
 * kept in the state folder, and makes every rule of {@code pg_hba.conf} ask for it.
 *
 * <p>embedded-postgres writes {@code pg_hba.conf} only when it creates the data folder, so the change is made once (or
 * once more for a database made by M5). Every start checks that a connection without the password is refused.
 */
final class DatabasePassword {
    static final String FILE = "database-password";
    private static final String USER = "postgres";

    private DatabasePassword() {
    }

    /** The rules of a pg_hba.conf: its lines without comments and empty lines, trimmed. */
    static Stream<String> rules(String hba) {
        return hba.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#"));
    }

    /**
     * The password to give embedded-postgres for its own connections (its check that the server is ready connects too),
     * or "" for a new database or one made by M5. Stops before the start if the database asks for a password and the
     * file is missing or empty: embedded-postgres would only wait 10 s and give up.
     */
    static String forStart(Path state) {
        try {
            Path hbaFile = state.resolve("database").resolve("pg_hba.conf");
            Path passwordFile = state.resolve(FILE);
            String password = Files.exists(passwordFile) ? Files.readString(passwordFile).strip() : "";
            if (Files.exists(hbaFile) && !isOpen(Files.readString(hbaFile)) && password.isEmpty()) {
                throw new IllegalStateException("the database asks for a password, but " + passwordFile
                        + " is missing or empty. It cannot be made again without the old one: restore the file, or remove "
                        + state + " and start again (the products are loaded again)");
            }
            return password;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static boolean isOpen(String hba) {
        return rules(hba).anyMatch(line -> line.endsWith(" trust") || line.endsWith("\ttrust"));
    }

    /**
     * Makes sure the database asks for the password, and returns a data source that gives it. Call it right after the
     * server starts, before any product is written.
     */
    static DataSource secure(EmbeddedPostgres postgres, Path state) {
        try {
            Path hbaFile = state.resolve("database").resolve("pg_hba.conf");
            Path passwordFile = state.resolve(FILE);
            String hba = Files.readString(hbaFile);
            boolean open = isOpen(hba);
            String password = Files.exists(passwordFile) ? Files.readString(passwordFile).strip() : "";
            if (open) {
                if (password.isEmpty()) { // a new database, or one made by M5
                    byte[] random = new byte[32];
                    new SecureRandom().nextBytes(random);
                    password = HexFormat.of().formatHex(random);
                    Files.writeString(passwordFile, password);
                }
                // A file written before a crash is used again: the role may already have that password.
                if (!password.matches("[0-9a-f]{64}")) {
                    throw new IllegalStateException(passwordFile + " does not hold a password made by the Rank Lab");
                }
                try (Connection c = postgres.getPostgresDatabase().getConnection(); Statement s = c.createStatement()) {
                    s.execute("SET password_encryption = 'scram-sha-256'");
                    s.execute("ALTER ROLE " + USER + " PASSWORD '" + password + "'"); // 64 hex characters: no quoting needed
                    Files.writeString(hbaFile, closed(hba));
                    s.execute("SELECT pg_reload_conf()");
                }
            } else if (password.isEmpty()) {
                throw new IllegalStateException("the database asks for a password, but " + passwordFile
                        + " is missing or empty. It cannot be made again without the old one: restore the file, or remove "
                        + state + " and start again (the products are loaded again)");
            }
            DataSource withPassword = dataSource(postgres.getPort(), password);
            withPassword.getConnection().close();
            requireRefusedWithoutPassword(postgres.getPort());
            return withPassword;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (SQLException e) {
            throw new IllegalStateException("could not set or use the database password", e);
        }
    }

    /** Every {@code trust} rule asks for the password instead. Comments and other rules stay as they are. */
    static String closed(String hba) {
        List<String> out = hba.lines().map(line -> {
            String rule = line.strip();
            if (rule.isEmpty() || rule.startsWith("#")) {
                return line;
            }
            return line.replaceAll("\\btrust\\s*$", "scram-sha-256");
        }).collect(Collectors.toList());
        return String.join(System.lineSeparator(), out) + System.lineSeparator();
    }

    static DataSource dataSource(int port, String password) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {"127.0.0.1"});
        ds.setPortNumbers(new int[] {port});
        ds.setUser(USER);
        ds.setDatabaseName(USER);
        ds.setPassword(password);
        return ds;
    }

    /** The reload is applied by PostgreSQL a moment later, so this waits up to 10 s for the refusal. */
    private static void requireRefusedWithoutPassword(int port) {
        PGSimpleDataSource open = new PGSimpleDataSource();
        open.setServerNames(new String[] {"127.0.0.1"});
        open.setPortNumbers(new int[] {port});
        open.setUser(USER);
        open.setDatabaseName(USER);
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (true) {
            try {
                open.getConnection().close();
            } catch (SQLException refused) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the database still accepts a connection without a password");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while checking the database password", e);
            }
        }
    }
}

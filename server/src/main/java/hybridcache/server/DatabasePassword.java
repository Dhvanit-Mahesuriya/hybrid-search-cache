package hybridcache.server;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.sql.ResultSet;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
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
            if (Files.exists(passwordFile)) {
                requireOwnedByThisUser(passwordFile, processOwner(state));
            }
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
            UserPrincipal owner = processOwner(state);
            if (Files.exists(passwordFile)) {
                requireOwnedByThisUser(passwordFile, owner); // before its content is used
            }
            String hba = Files.readString(hbaFile);
            boolean open = isOpen(hba);
            String password = Files.exists(passwordFile) ? Files.readString(passwordFile).strip() : "";
            if (open) {
                if (password.isEmpty()) { // a new database, or one made by M5
                    byte[] random = new byte[32];
                    new SecureRandom().nextBytes(random);
                    password = HexFormat.of().formatHex(random);
                    writeOwnerOnly(passwordFile, password, owner);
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
                    requireRefusedWithoutPassword(postgres.getPort());
                }
            } else if (password.isEmpty()) {
                throw new IllegalStateException("the database asks for a password, but " + passwordFile
                        + " is missing or empty. It cannot be made again without the old one: restore the file, or remove "
                        + state + " and start again (the products are loaded again)");
            }
            requireOwnerOnly(passwordFile, owner);
            DataSource withPassword = dataSource(postgres.getPort(), password);
            endOtherSessions(withPassword); // a session opened while the database was open (security review of M7)
            requireNoOtherLoginRole(withPassword); // at every start, so a role made in the open window is found later too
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

    /**
     * True only for a refusal of the login itself: a wrong or missing password (28P01, 28000, and 08004, which pgjdbc
     * gives when the server asks for a password and none is set). A server that is down or slow is not a refusal.
     */
    static boolean isLoginRefused(SQLException e) {
        String state = e.getSQLState();
        return "28P01".equals(state) || "28000".equals(state) || "08004".equals(state);
    }

    private static boolean isPosix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    /**
     * The user this program runs as, as the file system names it: the owner of a file it has just made. (When it runs
     * elevated on Windows, this is the Administrators group, as for every file it makes.)
     */
    static UserPrincipal processOwner(Path dir) throws IOException {
        Path probe = Files.createTempFile(dir, "owner-", ".tmp");
        try {
            return Files.getOwner(probe);
        } finally {
            Files.delete(probe);
        }
    }

    /** Stops the start if another user owns the file: it could have been put there to set a password they know. */
    static void requireOwnedByThisUser(Path file, UserPrincipal owner) throws IOException {
        UserPrincipal actual = Files.getOwner(file);
        if (!actual.equals(owner)) {
            throw new IllegalStateException(file + " belongs to " + actual.getName() + ", not to " + owner.getName()
                    + " who runs the Rank Lab");
        }
    }

    private static AclEntry ownerEntry(UserPrincipal owner) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
    }

    /** Makes the file with owner-only rights from the start (POSIX rw-------, or a Windows ACL with only the owner). */
    static void writeOwnerOnly(Path file, String text, UserPrincipal owner) throws IOException {
        Files.deleteIfExists(file);
        if (isPosix()) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            List<AclEntry> only = List.of(ownerEntry(owner));
            Files.createFile(file, new FileAttribute<List<AclEntry>>() {
                @Override
                public String name() {
                    return "acl:acl";
                }

                @Override
                public List<AclEntry> value() {
                    return only;
                }
            });
        }
        Files.writeString(file, text);
    }

    private static void endOtherSessions(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("SET search_path = pg_catalog, pg_temp");
            s.execute("SELECT pg_catalog.pg_terminate_backend(pid) FROM pg_catalog.pg_stat_activity"
                    + " WHERE pid <> pg_catalog.pg_backend_pid() AND backend_type = 'client backend'");
        }
    }

    /**
     * Any role other than postgres stops the start if it was made after initdb (OID 16384 and up) or if it can log in
     * or has a raised right. Built-in roles are known by their OID, not by their name, which a superuser could change.
     */
    private static void requireNoOtherLoginRole(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("SET search_path = pg_catalog, pg_temp"); // so no stored setting can replace pg_roles
            try (ResultSet r = s.executeQuery("SELECT rolname FROM pg_catalog.pg_roles WHERE rolname <> '" + USER
                    + "' AND (oid >= 16384 OR rolcanlogin OR rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication"
                    + " OR rolbypassrls)")) {
                List<String> others = new ArrayList<>();
                while (r.next()) {
                    others.add(r.getString(1));
                }
                if (!others.isEmpty()) {
                    throw new IllegalStateException("the database has roles the Rank Lab did not make: " + others);
                }
            }
        }
    }

    /**
     * Makes the file readable by its owner only, in place (a file copied back by hand may have wider rights), then
     * stops the start if others than the owner may still read it.
     */
    static void requireOwnerOnly(Path file, UserPrincipal owner) throws IOException {
        if (isPosix()) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            Set<java.nio.file.attribute.PosixFilePermission> perms = Files.getPosixFilePermissions(file);
            if (!PosixFilePermissions.toString(perms).equals("rw-------")) {
                throw new IllegalStateException(file + " may be read by others (" + PosixFilePermissions.toString(perms) + ")");
            }
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl == null) {
            return; // no ACL on this file system: nothing to check
        }
        acl.setAcl(List.of(ownerEntry(owner)));
        for (AclEntry e : acl.getAcl()) {
            if (e.type() == AclEntryType.ALLOW && !e.principal().equals(owner)) {
                throw new IllegalStateException(file + " may be read by " + e.principal().getName());
            }
        }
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
            SQLException last = null;
            try {
                open.getConnection().close();
            } catch (SQLException e) {
                if (isLoginRefused(e)) {
                    return;
                }
                last = e; // not a refusal of the login (for example, the server is down): try again, then fail
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(last == null ? "the database still accepts a connection without a password"
                        : "could not check that the database refuses a connection without a password", last);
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

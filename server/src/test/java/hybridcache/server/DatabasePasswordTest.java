package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

/** D20, section 1: the Rank Lab's database gets a password, and refuses connections without it. */
class DatabasePasswordTest {
    private static final File BINARIES = new File(System.getProperty("server.postgres.dir", "build/postgres"), "password");

    private static EmbeddedPostgres start(Path state) throws Exception {
        return Main.startDatabase(state, BINARIES);
    }

    private static DataSource withoutPassword(EmbeddedPostgres pg) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerNames(new String[] {"127.0.0.1"});
        ds.setPortNumbers(new int[] {pg.getPort()});
        ds.setUser("postgres");
        ds.setDatabaseName("postgres");
        return ds;
    }

    private static long count(DataSource ds, String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            r.next();
            return r.getLong(1);
        }
    }

    @Test
    void aNewDatabaseGetsAPasswordAndRefusesConnectionsWithoutIt(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state)) {
            DataSource ds = DatabasePassword.secure(pg, state);
            String password = Files.readString(state.resolve(DatabasePassword.FILE));
            assertTrue(password.matches("[0-9a-f]{64}"), password);
            assertEquals(1, count(ds, "SELECT 1"));
            assertThrows(SQLException.class, () -> withoutPassword(pg).getConnection().close());
            String hba = Files.readString(state.resolve("database").resolve("pg_hba.conf"));
            assertTrue(hba.contains("scram-sha-256"), hba);
            assertTrue(DatabasePassword.rules(hba).noneMatch(line -> line.endsWith("trust")), hba);
        }
    }

    @Test
    void aSecondStartReadsTheSamePassword(@TempDir Path state) throws Exception {
        String first;
        try (EmbeddedPostgres pg = start(state)) {
            DatabasePassword.secure(pg, state);
            first = Files.readString(state.resolve(DatabasePassword.FILE));
        }
        try (EmbeddedPostgres pg = start(state)) {
            DataSource ds = DatabasePassword.secure(pg, state);
            assertEquals(first, Files.readString(state.resolve(DatabasePassword.FILE)));
            assertEquals(1, count(ds, "SELECT 1"));
            assertThrows(SQLException.class, () -> withoutPassword(pg).getConnection().close());
        }
    }

    @Test
    void aDatabaseOfM5GetsThePasswordAndKeepsItsRows(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state); Connection c = pg.getPostgresDatabase().getConnection();
             Statement s = c.createStatement()) { // as M5 left it: trust, no password file
            s.execute("CREATE TABLE kept (id int)");
            s.execute("INSERT INTO kept VALUES (1), (2), (3)");
        }
        assertTrue(Files.notExists(state.resolve(DatabasePassword.FILE)));
        try (EmbeddedPostgres pg = start(state)) {
            DataSource ds = DatabasePassword.secure(pg, state);
            assertEquals(3, count(ds, "SELECT count(*) FROM kept"));
            assertThrows(SQLException.class, () -> withoutPassword(pg).getConnection().close());
        }
    }

    @Test
    void aMissingOrEmptyPasswordFileStopsTheStart(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state)) {
            DatabasePassword.secure(pg, state);
        }
        for (String content : new String[] {null, "", "  \n"}) {
            if (content == null) {
                Files.delete(state.resolve(DatabasePassword.FILE));
            } else {
                Files.writeString(state.resolve(DatabasePassword.FILE), content);
            }
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> start(state).close()); // before the start
            assertTrue(e.getMessage().contains(DatabasePassword.FILE), e.getMessage());
        }
    }

    @Test
    void thePasswordFileCanBeReadOnlyByItsOwner(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state)) {
            DatabasePassword.secure(pg, state);
        }
        Path file = state.resolve(DatabasePassword.FILE);
        assertOwnerOnly(file);
        String kept = Files.readString(file);
        Files.delete(file); // copied back by hand, with the folder's rights
        Files.writeString(file, kept);
        try (EmbeddedPostgres pg = start(state)) {
            DatabasePassword.secure(pg, state);
        }
        assertOwnerOnly(file);
        assertEquals(kept, Files.readString(file));
    }

    private static void assertOwnerOnly(Path file) throws Exception {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        UserPrincipal owner = Files.getOwner(file);
        for (AclEntry e : acl.getAcl()) {
            assertEquals(owner, e.principal(), e.toString());
        }
    }

    @Test
    void aRoleMadeWhileTheDatabaseWasOpenStopsEveryLaterStart(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state); Connection c = pg.getPostgresDatabase().getConnection();
             Statement s = c.createStatement()) { // open, as M5 left it
            s.execute("CREATE ROLE intruder LOGIN PASSWORD 'known'");
            s.execute("CREATE ROLE quiet NOLOGIN SUPERUSER"); // could be given LOGIN later
        }
        for (int i = 0; i < 2; i++) {
            try (EmbeddedPostgres pg = start(state)) {
                IllegalStateException e = assertThrows(IllegalStateException.class, () -> DatabasePassword.secure(pg, state));
                assertTrue(e.getMessage().contains("intruder") && e.getMessage().contains("quiet"), e.getMessage());
            }
        }
    }

    @Test
    void aBuiltInRoleThatCanLogInStopsTheStart(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state); Connection c = pg.getPostgresDatabase().getConnection();
             Statement s = c.createStatement()) {
            s.execute("UPDATE pg_authid SET rolcanlogin = true WHERE rolname = 'pg_monitor'");
        }
        try (EmbeddedPostgres pg = start(state)) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> DatabasePassword.secure(pg, state));
            assertTrue(e.getMessage().contains("pg_monitor"), e.getMessage());
        }
    }

    @Test
    void onlyARefusedLoginCountsAsRefused() {
        assertTrue(DatabasePassword.isLoginRefused(new SQLException("x", "28P01")));
        assertTrue(DatabasePassword.isLoginRefused(new SQLException("x", "08004")));
        assertFalse(DatabasePassword.isLoginRefused(new SQLException("connection refused", "08001")));
        assertFalse(DatabasePassword.isLoginRefused(new SQLException("x")));
    }

    @Test
    void aTrustRuleThatIsNotChangedStopsTheStart(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state)) {
            DatabasePassword.secure(pg, state); // closed, so the next start takes the path of a later start
        }
        Path hba = state.resolve("database").resolve("pg_hba.conf");
        // First matching rule wins. A trust rule with a comment after it is not rewritten, so it stays open.
        Files.writeString(hba, "host all all 127.0.0.1/32 trust # kept open\n" + Files.readString(hba));
        try (EmbeddedPostgres pg = start(state)) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> DatabasePassword.secure(pg, state));
            assertTrue(e.getMessage().contains("without a password"), e.getMessage());
        }
    }

    @Test
    void aPasswordFileWrittenBeforeACrashIsUsedAgain(@TempDir Path state) throws Exception {
        try (EmbeddedPostgres pg = start(state)) { // the file was written, then the start stopped before pg_hba changed
            pg.getPostgresDatabase().getConnection().close();
        }
        Files.writeString(state.resolve(DatabasePassword.FILE), "ab".repeat(32));
        try (EmbeddedPostgres pg = start(state)) {
            DataSource ds = DatabasePassword.secure(pg, state);
            assertEquals("ab".repeat(32), Files.readString(state.resolve(DatabasePassword.FILE)));
            assertEquals(1, count(ds, "SELECT 1"));
        }
    }
}

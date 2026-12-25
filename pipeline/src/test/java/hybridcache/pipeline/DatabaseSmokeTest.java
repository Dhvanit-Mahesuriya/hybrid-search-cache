package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class DatabaseSmokeTest {
    @Test
    void theServerStartsAndAnswers() throws SQLException {
        try (TestDatabase db = TestDatabase.start(); Connection c = db.dataSource().getConnection();
             ResultSet r = c.createStatement().executeQuery("SELECT current_setting('server_version_num')::int, 6 * 7")) {
            r.next();
            System.out.println("PostgreSQL " + r.getInt(1) + " at " + db.jdbcUrl());
            assertTrue(r.getInt(1) >= 180_000, "PostgreSQL 18");
            assertEquals(42, r.getInt(2));
        }
    }
}

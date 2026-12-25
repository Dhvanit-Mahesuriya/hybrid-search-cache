package hybridcache.pipeline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import hybridcache.search.ShopProduct;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.SplittableRandom;
import javax.sql.DataSource;

/** Small helpers for the tests: random products with 4-dimensional vectors, and an empty schema. */
final class Products {
    static final int DIMENSIONS = 4;
    private static final String[] WORDS = {"red", "blue", "green", "shoe", "boot", "mug", "lamp", "desk", "cup", "sock", "hat", "bag"};

    private Products() {
    }

    static ShopProduct random(long id, SplittableRandom random) {
        StringBuilder text = new StringBuilder();
        for (int i = 1 + random.nextInt(5); i > 0; i--) {
            text.append(WORDS[random.nextInt(WORDS.length)]).append(' ');
        }
        float[] v = new float[DIMENSIONS];
        double squares = 0;
        for (int d = 0; d < DIMENSIONS; d++) {
            v[d] = (float) random.nextGaussian();
            squares += v[d] * v[d];
        }
        for (int d = 0; d < DIMENSIONS; d++) {
            v[d] = (float) (v[d] / Math.sqrt(squares));
        }
        return new ShopProduct(id, text.toString().strip(), v, 100 + random.nextInt(10_000), random.nextInt(4));
    }

    static void assertSame(ShopProduct expected, ShopProduct actual) {
        if (expected == null || actual == null) {
            assertEquals(expected, actual);
            return;
        }
        assertEquals(expected.id(), actual.id());
        assertEquals(expected.text(), actual.text());
        assertArrayEquals(expected.vector(), actual.vector());
        assertEquals(expected.priceCents(), actual.priceCents());
        assertEquals(expected.category(), actual.category());
    }

    static void emptySchema(DataSource database) {
        try (Connection c = database.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA public CASCADE");
            s.execute("CREATE SCHEMA public");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        ProductStore.createTables(database);
    }
}

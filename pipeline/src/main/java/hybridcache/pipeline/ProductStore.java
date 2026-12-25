package hybridcache.pipeline;

import hybridcache.search.ShopProduct;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import javax.sql.DataSource;

/**
 * The only way to change a product (D17). Each change and its outbox row are written in one transaction. A change written
 * with SQL past this class has no outbox row, so the index and the cache would never see it.
 *
 * <p>The change numbers come from a counter row, not from a PostgreSQL sequence. A sequence gives out numbers before the
 * commit, so number 8 can commit before number 7, and a reader that has seen 8 skips 7 (brief, trap 4). The counter row
 * stays locked until the commit, so the next writer gets its number only after the previous change has committed. The
 * numbers become visible in order and without gaps, and a rolled-back change also rolls back its number.
 *
 * <p>Connections are kept and used again: on Windows, PostgreSQL starts a process for each new one, about 80 ms.
 */
public final class ProductStore implements AutoCloseable {
    private static final String COLUMNS = "text, vector, price_cents, category";

    private final DataSource database;
    private final int dimensions;
    private final CrashPoints crash;
    private final ArrayBlockingQueue<Connection> idle = new ArrayBlockingQueue<>(8);

    /** @param dimensions the length of every product vector */
    public ProductStore(DataSource database, int dimensions, CrashPoints crash) {
        if (dimensions < 1) {
            throw new IllegalArgumentException("dimensions must be >= 1: " + dimensions);
        }
        this.database = database;
        this.dimensions = dimensions;
        this.crash = crash;
    }

    /** Creates the tables if they are missing. */
    public static void createTables(DataSource database) {
        try (Connection c = database.getConnection(); Statement s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE IF NOT EXISTS products (id bigint PRIMARY KEY, text text NOT NULL, vector bytea NOT NULL,
                        price_cents bigint NOT NULL, category int NOT NULL, last_seq bigint NOT NULL)""");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS outbox (seq bigint PRIMARY KEY, product_id bigint NOT NULL,
                        old_text text, old_vector bytea, old_price_cents bigint, old_category int,
                        new_text text, new_vector bytea, new_price_cents bigint, new_category int,
                        committed_at timestamptz NOT NULL DEFAULT clock_timestamp())""");
            s.execute("CREATE TABLE IF NOT EXISTS outbox_counter (one int PRIMARY KEY CHECK (one = 1), last_seq bigint NOT NULL)");
            s.execute("INSERT INTO outbox_counter VALUES (1, 0) ON CONFLICT DO NOTHING");
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public int dimensions() {
        return dimensions;
    }

    /** Inserts the product or replaces its old version. Returns the number of the change. */
    public long upsert(ShopProduct product) {
        checkLength(product);
        return change(product.id(), before -> product);
    }

    /** Deletes the product. A product that does not exist still gets a change number; applying it does nothing. */
    public long delete(long productId) {
        return change(productId, before -> null);
    }

    /** True if the store has no product. */
    public boolean isEmpty() {
        Connection c = borrow();
        boolean reusable = false;
        try (ResultSet r = c.createStatement().executeQuery("SELECT NOT EXISTS (SELECT 1 FROM products)")) {
            r.next();
            boolean empty = r.getBoolean(1);
            reusable = true;
            return empty;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    /**
     * The first load (D18): writes these products with change number 0 and without outbox rows, in one transaction. This
     * is the one exception to the rule that every change has an outbox row (D17), and it is allowed only into an empty
     * store at change 0. The index is then built from a snapshot, as after any start without an index.
     */
    public void loadInitial(List<ShopProduct> products) {
        products.forEach(this::checkLength);
        Connection c = borrow();
        boolean reusable = false;
        try {
            c.setAutoCommit(false);
            try {
                // Locking the counter row makes every change wait until the load is committed or rolled back.
                try (ResultSet r = c.createStatement().executeQuery("SELECT last_seq FROM outbox_counter FOR UPDATE")) {
                    r.next();
                    if (r.getLong(1) != 0) {
                        throw new Refused("the first load needs a store at change 0, not at change " + r.getLong(1));
                    }
                }
                try (ResultSet r = c.createStatement().executeQuery("SELECT count(*) FROM products")) {
                    r.next();
                    if (r.getLong(1) != 0) {
                        throw new Refused("the first load needs an empty store; it has " + r.getLong(1) + " products");
                    }
                }
                try (PreparedStatement s = c.prepareStatement("INSERT INTO products (id, " + COLUMNS + ", last_seq) VALUES (?, ?, ?, ?, ?, 0)")) {
                    int n = 0;
                    for (ShopProduct p : products) {
                        s.setLong(1, p.id());
                        setVersion(s, 2, p);
                        s.addBatch();
                        if (++n % 1000 == 0) {
                            s.executeBatch();
                        }
                    }
                    s.executeBatch();
                }
                c.commit();
            } catch (SQLException | RuntimeException | Error e) {
                rollback(c, e);
                throw e;
            }
            c.setAutoCommit(true);
            reusable = true;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    /**
     * Adds a product that is not in the store yet. The check and the write are one transaction, made after the counter row
     * is locked, so two callers cannot both add it.
     */
    public long insertNew(ShopProduct product) {
        checkLength(product);
        return change(product.id(), before -> {
            if (before != null) {
                throw new Refused("product " + product.id() + " is already in the store");
            }
            return product;
        });
    }

    /** Gives an existing product a new price, in one transaction: a product deleted meanwhile is not brought back. */
    public long reprice(long productId, long priceCents) {
        return change(productId, before -> {
            if (before == null) {
                throw new Refused("no product with ID " + productId);
            }
            return new ShopProduct(before.id(), before.text(), before.vector(), priceCents, before.category());
        });
    }

    /** Deletes a product that exists, in one transaction. */
    public long deleteExisting(long productId) {
        return change(productId, before -> {
            if (before == null) {
                throw new Refused("no product with ID " + productId);
            }
            return null;
        });
    }

    private void checkLength(ShopProduct product) {
        if (product.vector().length != dimensions) {
            throw new IllegalArgumentException("product " + product.id() + " has a vector of length " + product.vector().length
                    + ", the store has " + dimensions);
        }
    }

    /** What a change makes of the current version (null: the product is deleted). It may refuse the change. */
    @FunctionalInterface
    private interface Step {
        ShopProduct after(ShopProduct before);
    }

    private long change(long productId, Step step) {
        Connection c = borrow();
        boolean reusable = false;
        try {
            c.setAutoCommit(false);
            long seq;
            try {
                crash.reached("store: before the counter");
                seq = nextSeq(c);
                ShopProduct before = product(c, productId); // exact: every writer waits for the counter row
                ShopProduct after = step.after(before);
                crash.reached("store: before the product row");
                if (after == null) {
                    try (PreparedStatement s = c.prepareStatement("DELETE FROM products WHERE id = ?")) {
                        s.setLong(1, productId);
                        s.executeUpdate();
                    }
                } else {
                    try (PreparedStatement s = c.prepareStatement("INSERT INTO products (id, " + COLUMNS + ", last_seq) VALUES (?, ?, ?, ?, ?, ?)"
                            + " ON CONFLICT (id) DO UPDATE SET text = EXCLUDED.text, vector = EXCLUDED.vector,"
                            + " price_cents = EXCLUDED.price_cents, category = EXCLUDED.category, last_seq = EXCLUDED.last_seq")) {
                        s.setLong(1, productId);
                        setVersion(s, 2, after);
                        s.setLong(6, seq);
                        s.executeUpdate();
                    }
                }
                crash.reached("store: before the outbox row");
                try (PreparedStatement s = c.prepareStatement("INSERT INTO outbox (seq, product_id, old_text, old_vector, old_price_cents,"
                        + " old_category, new_text, new_vector, new_price_cents, new_category) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    s.setLong(1, seq);
                    s.setLong(2, productId);
                    setVersion(s, 3, before);
                    setVersion(s, 7, after);
                    s.executeUpdate();
                }
                crash.reached("store: before the commit");
                c.commit();
            } catch (SQLException | RuntimeException | Error e) {
                rollback(c, e);
                throw e;
            }
            c.setAutoCommit(true);
            reusable = true;
            crash.reached("store: after the commit");
            return seq;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    private Connection borrow() {
        Connection c = idle.poll();
        if (c != null) {
            return c;
        }
        try {
            return database.getConnection();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    /** A connection after an error is closed, not used again: its state is not known. */
    private void giveBack(Connection c, boolean reusable) {
        if (reusable && idle.offer(c)) {
            return;
        }
        try {
            c.close();
        } catch (SQLException e) {
            // nothing to do: the connection is gone either way
        }
    }

    /** Closes the kept connections. */
    @Override
    public void close() {
        for (Connection c = idle.poll(); c != null; c = idle.poll()) {
            giveBack(c, false);
        }
    }

    private static long nextSeq(Connection c) throws SQLException {
        try (ResultSet r = c.createStatement().executeQuery("UPDATE outbox_counter SET last_seq = last_seq + 1 RETURNING last_seq")) {
            r.next();
            return r.getLong(1);
        }
    }

    private static void rollback(Connection c, Throwable cause) {
        try {
            c.rollback();
        } catch (SQLException e) {
            cause.addSuppressed(e);
        }
    }

    /** The current version of a product, or null. */
    public ShopProduct product(long productId) {
        Connection c = borrow();
        boolean reusable = false;
        try {
            ShopProduct p = product(c, productId);
            reusable = true;
            return p;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    private static ShopProduct product(Connection c, long productId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("SELECT " + COLUMNS + " FROM products WHERE id = ?")) {
            s.setLong(1, productId);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? version(productId, r, 1) : null;
            }
        }
    }

    /** Up to {@code limit} outbox rows after {@code seq}, in order. */
    public List<OutboxRow> after(long seq, int limit) {
        Connection c = borrow();
        boolean reusable = false;
        try (PreparedStatement s = c.prepareStatement("SELECT seq, product_id, old_text, old_vector, old_price_cents, old_category,"
                     + " new_text, new_vector, new_price_cents, new_category,"
                     + " (extract(epoch FROM committed_at) * 1000000)::bigint FROM outbox WHERE seq > ? ORDER BY seq LIMIT ?")) {
            s.setLong(1, seq);
            s.setInt(2, limit);
            List<OutboxRow> rows = new ArrayList<>();
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    long id = r.getLong(2);
                    rows.add(new OutboxRow(r.getLong(1), id, version(id, r, 3), version(id, r, 7), r.getLong(11)));
                }
            }
            reusable = true;
            return rows;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    /** The number of the last committed change, 0 if there is none. */
    public long lastSeq() {
        Connection c = borrow();
        boolean reusable = false;
        try (ResultSet r = c.createStatement().executeQuery("SELECT last_seq FROM outbox_counter")) {
            r.next();
            long seq = r.getLong(1);
            reusable = true;
            return seq;
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    /** All products and the number of the last change, read at one moment. */
    public record Snapshot(long seq, List<ShopProduct> products, List<Long> lastSeqs) {
    }

    /** One REPEATABLE READ transaction, so that the products and the number belong to the same moment. */
    public Snapshot snapshot() {
        Connection c = borrow();
        boolean reusable = false;
        try {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                long seq;
                try (ResultSet r = c.createStatement().executeQuery("SELECT last_seq FROM outbox_counter")) {
                    r.next();
                    seq = r.getLong(1);
                }
                crash.reached("store: snapshot between the number and the products");
                List<ShopProduct> products = new ArrayList<>();
                List<Long> lastSeqs = new ArrayList<>();
                try (ResultSet r = c.createStatement().executeQuery("SELECT id, " + COLUMNS + ", last_seq FROM products ORDER BY id")) {
                    while (r.next()) {
                        products.add(version(r.getLong(1), r, 2));
                        lastSeqs.add(r.getLong(6));
                    }
                }
                c.commit();
                c.setAutoCommit(true);
                c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                reusable = true;
                return new Snapshot(seq, products, lastSeqs);
            } catch (SQLException | RuntimeException | Error e) {
                rollback(c, e);
                throw e;
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        } finally {
            giveBack(c, reusable);
        }
    }

    private static void setVersion(PreparedStatement s, int first, ShopProduct p) throws SQLException {
        if (p == null) {
            s.setNull(first, java.sql.Types.VARCHAR);
            s.setNull(first + 1, java.sql.Types.BINARY);
            s.setNull(first + 2, java.sql.Types.BIGINT);
            s.setNull(first + 3, java.sql.Types.INTEGER);
            return;
        }
        s.setString(first, p.text());
        s.setBytes(first + 1, bytes(p.vector()));
        s.setLong(first + 2, p.priceCents());
        s.setInt(first + 3, p.category());
    }

    private static ShopProduct version(long id, ResultSet r, int first) throws SQLException {
        String text = r.getString(first);
        if (text == null) {
            return null;
        }
        return new ShopProduct(id, text, floats(r.getBytes(first + 1)), r.getLong(first + 2), r.getInt(first + 3));
    }

    static byte[] bytes(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        buffer.asFloatBuffer().put(vector);
        return buffer.array();
    }

    static float[] floats(byte[] bytes) {
        float[] vector = new float[bytes.length / Float.BYTES];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(vector);
        return vector;
    }

    /** A change that does not fit the current version, such as a new price for a deleted product. Nothing is written. */
    public static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /** A database error, unchecked. */
    public static final class StoreException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StoreException(SQLException cause) {
            super(cause);
        }
    }
}

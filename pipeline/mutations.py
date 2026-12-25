"""Plants one bug at a time in the module pipeline (M4) and records which tests fail.

Usage (from the repository root): MUTATIONS_MODULE=pipeline python pipeline/mutations.py [part of a bug name] [test filter]
Works like simulator/mutations.py, which holds the shared code and explains the options.
Each bug is one that the plan of M4 names, or a close relative of it.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "simulator"))
from mutations import main  # noqa: E402

CATALOG = "../../../../../../search/src/main/java/hybridcache/search/LuceneCatalog.java"  # from the pipeline sources

SEARCH = """    public List<Long> search(Query query) {
        checkLength(query);
        lock.readLock().lock();
        try {
            synchronized (cacheLock) {
                return cache.get(query);
            }
        } finally {
            lock.readLock().unlock();
        }
    }"""

MUTATIONS = [
    ("M4: a database sequence numbers the changes, not the counter row", "ProductStore.java",
     [('            s.execute("INSERT INTO outbox_counter VALUES (1, 0) ON CONFLICT DO NOTHING");',
       '            s.execute("INSERT INTO outbox_counter VALUES (1, 0) ON CONFLICT DO NOTHING");\n'
       '            s.execute("CREATE SEQUENCE IF NOT EXISTS outbox_numbers");'),
      ('executeQuery("UPDATE outbox_counter SET last_seq = last_seq + 1 RETURNING last_seq")',
       'executeQuery("SELECT nextval(\'outbox_numbers\')")'),
      ('        try (ResultSet r = c.createStatement().executeQuery("SELECT last_seq FROM outbox_counter")) {\n            r.next();\n            long seq',
       '        try (ResultSet r = c.createStatement().executeQuery("SELECT coalesce(max(seq), 0) FROM outbox")) {\n            r.next();\n            long seq')]),
    ("M4: the old version is read before the counter row is locked", "ProductStore.java",
     [("                seq = nextSeq(c);\n                ShopProduct before = product(c, productId);",
       "                ShopProduct before = product(c, productId);\n                seq = nextSeq(c);")]),
    ("M4: the new version is stored as the old one", "ProductStore.java",
     [("setVersion(s, 3, before);", "setVersion(s, 3, after);")]),
    ("M4: the snapshot for a rebuild is not one transaction", "ProductStore.java",
     [("c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);", "c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);")]),
    ("M4: the index commit stores the number before the last change", CATALOG,
     [("COMMIT_SEQ, Long.toString(seq),", "COMMIT_SEQ, Long.toString(seq - 1),")]),
    ("M4: the relay skips a gap", "Pipeline.java",
     [("                if (row.seq() != last + 1) {", "                if (row.seq() < last + 1) {")]),
    ("M4: a change delivered twice is applied again", "Pipeline.java",
     [("                if (row.seq() <= last) {", "                if (row.seq() < last) {")]),
    ("M4: the reader is refreshed outside the write lock", "Pipeline.java",
     [("        catalog.refresh(); // after every change; once per batch would be faster (D17, note for M6)\n", ""),
      ("                lock.writeLock().unlock();\n            }\n            count++;",
       "                lock.writeLock().unlock();\n            }\n            catalog.refresh();\n            count++;")]),
    ("M4: a miss stores its answer without the read lock", "Pipeline.java",
     [(SEARCH, """    public List<Long> search(Query query) {
        checkLength(query);
        synchronized (cacheLock) {
            return cache.get(query);
        }
    }""")]),
    ("M4: no new epoch after a restart", "Pipeline.java",
     [("            catalog.startEpoch();\n", "")]),
    ("M4: the relay stops after a scoring failure", "Pipeline.java",
     [("                scoringFailures++; // the cache has emptied itself; the index has the change, so go on",
       "                scoringFailures++;\n                throw e;")]),
    # After the attack at the end of M4:
    ("M4 attack: an Error from scoring stops the relay", "Pipeline.java",
     [("            } catch (RuntimeException | Error e) { // the cache treats both alike\n                if (e instanceof CrashPoints.SimulatedCrash) {\n                    throw e;\n                }\n",
       "            } catch (RuntimeException e) {\n")]),
    ("M4 attack: the relay stops on a database error", "Pipeline.java",
     [("} catch (ProductStore.StoreException e) {", "} catch (IllegalCallerException e) {")]),
    ("M4 attack: the start does not check the vector length", "Pipeline.java",
     [("            if (catalog.dimensions() != 0 && catalog.dimensions() != dimensions) {", "            if (false) {")]),
    ("M4 attack: a query of another length is not refused", "Pipeline.java",
     [("        if (query.vector().length != dimensions) {", "        if (false) {")]),
    ("M4 attack: an index ahead of the database is accepted", "Pipeline.java",
     [("            if (catalog.seq() > store.lastSeq()) {", "            if (false) {")]),
    ("M4: a scoring failure is not counted", "Pipeline.java",
     [("                scoringFailures++; // the cache has emptied itself; the index has the change, so go on", "")]),
    ("M4: the cache is not told about a change", "Pipeline.java",
     [("                    cache.apply(change, before);", "                    java.util.Objects.hash(change, before);")]),
    # Replaced after the first run: "the index is committed before the batch is applied" kept the commit after the batch
    # too, so it only added a commit and was not a bug.
    ("M4: a restart serves searches before applying the outbox", "Pipeline.java",
     [("            while (applyAvailable() > 0) { // the changes after the last commit; no search is served yet\n            }\n", "")]),
]

if __name__ == "__main__":
    main(MUTATIONS, "pipeline/src/main/java/hybridcache/pipeline/", "pipeline")

"""Plants one bug at a time in the HTTP API and the Rank Lab (M5) and records which tests fail.

Usage (from the repository root): MUTATIONS_MODULE=server python server/mutations.py [part of a bug name] [test filter]
Works like simulator/mutations.py, which holds the shared code and explains the options.
Each bug is one that the plan of M5 names, or a close relative of it. Bugs in pipeline or search files are checked with
the server's tests, because they are there for M5.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "simulator"))
from mutations import main  # noqa: E402

PIPELINE = "../../../../../../pipeline/src/main/java/hybridcache/pipeline/Pipeline.java"  # from the server sources
STORE = "../../../../../../pipeline/src/main/java/hybridcache/pipeline/ProductStore.java"

MUTATIONS = [
    # The two checks the student asked for, and close relatives of them.
    ("M5: the Host header is not checked", "ApiServer.java",
     [("        checkHost(exchange);\n", "")]),
    ("M5: a Host that only starts with this server is accepted", "ApiServer.java",
     [('if (!(("127.0.0.1:" + port).equals(host) || ("localhost:" + port).equals(host))) {',
       'if (!(host != null && (host.startsWith("127.0.0.1:" + port) || host.startsWith("localhost:" + port)))) {')]),
    ("M5: the Origin of a change is not checked", "ApiServer.java",
     [("                checkOrigin(exchange);\n", "")]),
    ("M5: a change without an Origin is accepted", "ApiServer.java",
     [('        if (!(("http://127.0.0.1:" + port).equals(origin) || ("http://localhost:" + port).equals(origin))) {',
       '        if (origin != null && !(("http://127.0.0.1:" + port).equals(origin) || ("http://localhost:" + port).equals(origin))) {')]),
    ("M5: the server listens on every address", "ApiServer.java",
     [("new InetSocketAddress(InetAddress.getLoopbackAddress(), port)", "new InetSocketAddress(port)")]),
    # Filters and refusals.
    ("M5: the brand filter is ignored", "ApiServer.java",
     [("            category = number;\n", "")]),
    ("M5: maxPrice is read from minPrice", "ApiServer.java",
     [('long max = cents("maxPrice", r.parameter("maxPrice")', 'long max = cents("maxPrice", r.parameter("minPrice")')]),
    ("M5: a price band with min above max is accepted", "ApiServer.java",
     [("        if (min > max) {", "        if (false) {")]),
    ("M5: a price with three decimals is accepted", "ApiServer.java",
     [('Pattern.compile("\\\\d{1,9}(\\\\.\\\\d{1,2})?")', 'Pattern.compile("\\\\d{1,9}(\\\\.\\\\d{1,3})?")')]),
    ("M5: an unknown brand gives an error 500", "ApiServer.java",
     [('throw new ApiException(400, "unknown brand: " + brand);', 'throw new IllegalArgumentException("unknown brand: " + brand);')]),
    # What the answers say.
    ("M5: a hit is shown as a miss", PIPELINE,
     [("return new Answer(ids, cache.stats().hits() > hits, Map.of());", "return new Answer(ids, cache.stats().hits() < hits, Map.of());")]),
    ("M5: the lists of explain come from another moment than the cached answer", PIPELINE,
     [("""        lock.readLock().lock();
        try {
            Answer a = cached(query);
            List<ScoredId> text""", """        Answer a;
        lock.readLock().lock();
        try {
            a = cached(query);
        } finally {
            lock.readLock().unlock();
        }
        lock.readLock().lock();
        try {
            List<ScoredId> text""")]),
    ("M5: a fused product shows its vector rank as its text rank", "ApiServer.java",
     [("            Integer t = textRanks.get(id);", "            Integer t = vectorRanks.get(id);")]),
    ("M5: the arithmetic shows the rank one too high", "ApiServer.java",
     [('terms.add("1/(" + s.rrfConstant() + "+" + rank + ")");', 'terms.add("1/(" + s.rrfConstant() + "+" + (rank + 1) + ")");')]),
    ("M5: the lag is computed the wrong way round", "ApiServer.java",
     [('out.put("lag", s.lag());', 'out.put("lag", s.appliedSeq() - s.databaseSeq());')]),
    # Changes.
    ("M5: a delete of a missing product is accepted", "ApiServer.java",
     [("pipeline.store().deleteExisting(id)", "pipeline.store().delete(id)")]),
    ("M5: the first load is allowed into a store that has products", STORE,
     [("""                    if (r.getLong(1) != 0) {
                        throw new Refused("the first load needs an empty store""", """                    if (false) {
                        throw new Refused("the first load needs an empty store""")]),
    # JSON and the page.
    ("M5: a quote in a title is not escaped", "Json.java",
     [("""                case '"' -> out.append("\\\\\\"");""", """                case '"' -> out.append("\\"");""")]),
    ("M5: < is not escaped", "Json.java",
     [("if (c < 0x20 || c == '<' || c == '>'", "if (c < 0x20 || c == '>'")]),
    # The fix of the attack at the end of M5 (part 7).
    ("M5 attack: requests run on a fixed pool of 4 threads again", "ApiServer.java",
     [('Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("http-", 1).factory())',
       'Executors.newFixedThreadPool(4, Thread.ofPlatform().name("http-", 1).daemon().factory())')]),
    ("M5 attack: a request has no time limit", "ApiServer.java",
     [('        System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(MAX_REQUEST_SECONDS));\n', '')]),
    ("M5: the page is served without its content policy", "ApiServer.java",
     [("""            headers.set("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");\n""", "")]),
    # M7, D20: the database password
    ("M7: pg_hba.conf is not changed", "DatabasePassword.java",
     [("                    Files.writeString(hbaFile, closed(hba));\n", "")]),
    ("M7: a password written before a crash is replaced", "DatabasePassword.java",
     [("                if (password.isEmpty()) { // a new database, or one made by M5", "                if (true) { // a new database, or one made by M5")]),
    ("M7: no check that a connection without the password is refused", "DatabasePassword.java",
     [("            requireRefusedWithoutPassword(postgres.getPort());\n            return withPassword;", "            return withPassword;")]),
    ("M7 security review: any error counts as a refused login", "DatabasePassword.java",
     [('        return "28P01".equals(state) || "28000".equals(state) || "08004".equals(state);', '        return true;')]),
    ("M7 security review: no check of other roles", "DatabasePassword.java",
     [("            requireNoOtherLoginRole(withPassword); // at every start, so a role made in the open window is found later too\n", "")]),
    # M7, D20 section 2: the TTL panel
    ("M7: the TTL panel never marks an answer stale", "TtlPanel.java",
     [("        boolean stale = !e.ids().equals(fresh);", "        boolean stale = false;")]),
    ("M7: the TTL panel answers with the fresh list", "TtlPanel.java",
     [("        return new Shown(e.ids(), t - e.keptAt(), hit, stale);", "        return new Shown(List.copyOf(fresh), t - e.keptAt(), hit, stale);")]),
]

if __name__ == "__main__":
    main(MUTATIONS, "server/src/main/java/hybridcache/server/", "server")

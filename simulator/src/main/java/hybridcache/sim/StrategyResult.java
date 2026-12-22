package hybridcache.sim;

/**
 * What one strategy did during the measured window of one run.
 * CPU times exclude backend search work: the shared backend has already computed each result
 * (see Simulation), so these times are the cache's own work: lookups, matching, repair, fusion, LRU.
 */
record StrategyResult(
        String strategy,
        long budgetBytes,
        boolean budgetIndependent,
        long[] searchesByCause,
        long reads,
        long staleReads,
        long hits,
        long listSearches,
        long changes,
        long readNanosTotal,
        long readP50,
        long readP95,
        long readP99,
        long changeNanosTotal,
        long changeP50,
        long changeP95,
        long changeP99,
        long endEntries,
        long endBytes) {

    double staleRate() {
        return reads == 0 ? 0 : (double) staleReads / reads;
    }

    double listSearchesPer1000() {
        return reads == 0 ? 0 : 1000.0 * listSearches / reads;
    }

    double hitRatio() {
        return reads == 0 ? 0 : (double) hits / reads;
    }

    double bytesPerEntry() {
        return endEntries == 0 ? 0 : (double) endBytes / endEntries;
    }

    long searches(SearchCause cause) {
        return searchesByCause[cause.ordinal()];
    }

    String toJson() {
        StringBuilder causes = new StringBuilder();
        for (SearchCause c : SearchCause.values()) {
            causes.append(",\"searches_").append(c.jsonName()).append("\":").append(searches(c));
        }
        return String.format(java.util.Locale.ROOT,
                "{\"strategy\":\"%s\",\"budgetIndependent\":%b,\"budgetBytes\":%d,\"reads\":%d,\"staleReads\":%d,\"staleRate\":%.6f,"
                        + "\"hits\":%d,\"hitRatio\":%.6f,\"listSearches\":%d,\"listSearchesPer1000\":%.3f,"
                        + "\"changes\":%d,\"readNanosMean\":%.1f,\"readP50\":%d,\"readP95\":%d,\"readP99\":%d,"
                        + "\"changeNanosMean\":%.1f,\"changeP50\":%d,\"changeP95\":%d,\"changeP99\":%d,"
                        + "\"endEntries\":%d,\"endBytes\":%d,\"bytesPerEntry\":%.1f%s}",
                strategy, budgetIndependent, budgetBytes, reads, staleReads, staleRate(), hits, hitRatio(), listSearches,
                listSearchesPer1000(), changes, mean(readNanosTotal, reads), readP50, readP95, readP99,
                mean(changeNanosTotal, changes), changeP50, changeP95, changeP99, endEntries, endBytes, bytesPerEntry(), causes);
    }

    private static double mean(long total, long n) {
        return n == 0 ? 0 : (double) total / n;
    }
}

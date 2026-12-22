package hybridcache.core;

/**
 * Counters for the cost model.
 *
 * @param listSearches backend searches of one list: a miss costs 2, a refill costs 1
 * @param refills      single-list refills, a subset of listSearches
 */
public record CacheStats(long hits, long misses, long listSearches, long refills) {
}

package hybridcache.sim;

/** Why a strategy sent a list-search (reporting only; review of Stage A, item 4a). */
enum SearchCause {
    /** No cache: every read searches. */
    NO_CACHE,
    /** The query was never stored before. */
    FIRST,
    /** The query was stored, then evicted by the LRU budget (D14: by rule 3 or 4). */
    EVICTED,
    /** TTL: the stored result was too old. */
    EXPIRED,
    /** Clear-all: a change removed every entry. */
    CLEARED,
    /** Delete-affected: a change invalidated this list. D14: a change deleted the small entry (rule 5). */
    INVALIDATED,
    /** Repair: a list fell below L and was refilled. */
    REFILL;

    String jsonName() {
        return switch (this) {
            case NO_CACHE -> "noCache";
            case FIRST -> "first";
            case EVICTED -> "evicted";
            case EXPIRED -> "expired";
            case CLEARED -> "cleared";
            case INVALIDATED -> "invalidated";
            case REFILL -> "refill";
        };
    }
}

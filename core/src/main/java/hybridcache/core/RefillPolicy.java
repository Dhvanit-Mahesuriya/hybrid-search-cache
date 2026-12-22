package hybridcache.core;

/** When a list that fell below L is searched again. */
public enum RefillPolicy {
    /** On the next read of the entry. An entry that is never read again never pays for a refill. */
    LAZY,
    /** As soon as a change leaves the list below L. Kept for the ablation. */
    EAGER
}

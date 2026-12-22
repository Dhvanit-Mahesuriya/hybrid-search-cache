package hybridcache.core;

/**
 * An exact RRF value as a fraction. Equal RRF sums must compare equal, so that ties fall to product ID.
 * Doubles cannot promise that: 1/140 + 1/63 and 1/90 + 1/84 are both 29/1260 but differ as doubles.
 * Arithmetic uses Math.*Exact so an overflow throws instead of silently wrapping.
 */
public record RrfScore(long numerator, long denominator) implements Comparable<RrfScore> {
    public static final RrfScore ZERO = new RrfScore(0, 1);

    /** This value plus 1 / (rrfK + rank), with rank counted from 1. */
    public RrfScore plusRank(int rank, int rrfK) {
        long m = (long) rrfK + rank;
        return new RrfScore(
                Math.addExact(Math.multiplyExact(numerator, m), denominator),
                Math.multiplyExact(denominator, m));
    }

    @Override
    public int compareTo(RrfScore o) {
        return Long.compare(
                Math.multiplyExact(numerator, o.denominator),
                Math.multiplyExact(o.numerator, denominator));
    }
}

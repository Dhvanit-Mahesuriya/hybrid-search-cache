package hybridcache.sim;

/** The helper's kept lists differ from a full search. Then every number of the run would be wrong (D19): stop all runs. */
final class HelperDifference extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    HelperDifference(String message) {
        super(message);
    }
}

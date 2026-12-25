package hybridcache.pipeline;

/**
 * Named places in the pipeline where a test can stop the program, as a crash would (D17). Outside tests nothing happens.
 * A test can also block at a place, to hold a transaction open.
 */
@FunctionalInterface
public interface CrashPoints {
    CrashPoints NONE = point -> { };

    void reached(String point);

    /** Thrown by tests in place of a real crash. An Error, so that no ordinary catch block swallows it. */
    final class SimulatedCrash extends Error {
        private static final long serialVersionUID = 1L;

        public SimulatedCrash(String point) {
            super("simulated crash at: " + point);
        }
    }
}

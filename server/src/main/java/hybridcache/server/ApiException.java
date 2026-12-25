package hybridcache.server;

/** A refused request: the status and a message that says what was wrong. The server answers it and goes on. */
final class ApiException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int status;

    ApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }
}

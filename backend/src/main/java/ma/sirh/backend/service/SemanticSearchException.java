package ma.sirh.backend.service;

public class SemanticSearchException extends RuntimeException {
    private final int status;
    public SemanticSearchException(int status, String message) {
        super(message);
        this.status = status;
    }
    public int status() { return status; }
}

package ma.sirh.backend.config;

/** Failure of an external enrichment provider, safe to show to the Conseiller. */
public class EnrichmentException extends RuntimeException {
    public EnrichmentException(String message) {
        super(message);
    }
}

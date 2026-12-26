package ma.sirh.backend.config;

/** Controlled error when calling the external LinkedIn enrichment provider or V2 ingestor. */
public class EnrichmentException extends RuntimeException {
    public EnrichmentException(String message) {
        super(message);
    }
}

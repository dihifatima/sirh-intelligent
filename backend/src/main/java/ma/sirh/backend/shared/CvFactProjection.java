package ma.sirh.backend.shared;

/** Versions accepted by ingestion, SQL retrieval and evidence verification. */
public final class CvFactProjection {
    public static final String SUPPORTED_SCHEMA_VERSION = "cv_v2.1";
    public static final String SUPPORTED_NORMALIZATION_VERSION = "1";
    public static final String SUPPORTED_RULES_VERSION = "1";
    public static final String PROJECTION_VERSION = "1";

    private CvFactProjection() {}
}

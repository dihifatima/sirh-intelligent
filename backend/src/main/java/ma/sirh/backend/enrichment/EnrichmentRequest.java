package ma.sirh.backend.enrichment;

/** Recruiter request to search LinkedIn profiles through the Apify provider. */
public record EnrichmentRequest(String query, String location, String currentJobTitle, Integer maxProfiles) {}

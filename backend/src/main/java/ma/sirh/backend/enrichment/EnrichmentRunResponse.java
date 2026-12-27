package ma.sirh.backend.enrichment;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Status of one provider enrichment run. */
public record EnrichmentRunResponse(
        long id,
        String status,
        String provider,
        String query,
        String location,
        int requestedProfiles,
        Integer foundProfiles,
        Integer importedProfiles,
        Integer duplicateProfiles,
        Integer skippedProfiles,
        BigDecimal costUsd,
        String apifyRunId,
        String error,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        Integer missingIdentityProfiles,
        Integer missingEmailProfiles,
        Integer invalidProfiles,
        Integer failedProfiles,
        Integer notProcessedProfiles) {
    public EnrichmentRunResponse(long id, String status, String provider, String query, String location,
            int requestedProfiles, Integer foundProfiles, Integer importedProfiles, Integer duplicateProfiles,
            Integer skippedProfiles, BigDecimal costUsd, String apifyRunId, String error,
            OffsetDateTime startedAt, OffsetDateTime finishedAt) {
        this(id, status, provider, query, location, requestedProfiles, foundProfiles, importedProfiles,
                duplicateProfiles, skippedProfiles, costUsd, apifyRunId, error, startedAt, finishedAt,
                null, null, null, null, null);
    }
}

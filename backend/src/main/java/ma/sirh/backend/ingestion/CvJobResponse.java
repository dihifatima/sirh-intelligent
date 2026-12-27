package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

public record CvJobResponse(UUID jobId, String status, JsonNode result, String error,
        Long candidateId, String errorCode, boolean alreadyImported) {}

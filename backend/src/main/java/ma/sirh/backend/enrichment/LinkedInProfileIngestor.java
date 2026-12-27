package ma.sirh.backend.enrichment;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import ma.sirh.backend.candidate.CandidateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Maps, deduplicates and imports one LinkedIn profile into the shared ingestion pipeline. */
@Component
class LinkedInProfileIngestor {
    enum Outcome { IMPORTED, DUPLICATE, SKIPPED, MISSING_EMAIL }

    private final AiLinkedInIngestClient ai;
    private final EnrichmentWriter writer;
    private final CandidateRepository candidates;
    private final boolean requireEmail;
    private final int retentionMonths;

    LinkedInProfileIngestor(
            AiLinkedInIngestClient ai,
            EnrichmentWriter writer,
            CandidateRepository candidates,
            @Value("${enrichment.require-email:true}") boolean requireEmail,
            @Value("${enrichment.retention-months:12}") int retentionMonths) {
        this.ai = ai;
        this.writer = writer;
        this.candidates = candidates;
        this.requireEmail = requireEmail;
        this.retentionMonths = Math.max(1, retentionMonths);
    }

    Outcome ingest(JsonNode profile) {
        if (profile == null || !profile.isObject()) return Outcome.SKIPPED;
        String url = linkedinUrl(profile);
        String urn = text(profile, "id");
        if (urn.isBlank()) urn = url;
        if (urn.isBlank()) return Outcome.SKIPPED;

        String sourceKey = "apify:" + urn;
        String hash = sha256(sourceKey);
        if (candidates.findByProviderProfileId(urn).isPresent()
                || candidates.findByPdfSha256(hash).isPresent()) {
            return Outcome.DUPLICATE;
        }

        String email = extractEmail(profile);
        if (requireEmail && email.isBlank()) {
            return Outcome.MISSING_EMAIL;
        }

        JsonNode v2Document = ai.ingest(profile);
        EnrichmentWriter.Provenance provenance = new EnrichmentWriter.Provenance(
                UUID.nameUUIDFromBytes(sourceKey.getBytes(StandardCharsets.UTF_8)),
                hash, url.isBlank() ? null : url, urn,
                email.isBlank() ? "MISSING" : "DISCOVERED", retentionMonths);
        writer.ingest(provenance, v2Document);
        return Outcome.IMPORTED;
    }

    static String linkedinUrl(JsonNode profile) {
        for (String field : List.of("linkedinUrl", "profileUrl", "url")) {
            String value = text(profile, field);
            if (value.matches("(?i)https?://([a-z]{2,3}\\.)?(www\\.)?linkedin\\.com/.+")) {
                return value;
            }
        }
        String handle = text(profile, "publicIdentifier");
        if (handle.matches("[A-Za-z0-9\\-_%]{3,100}")) {
            return "https://www.linkedin.com/in/" + handle;
        }
        return "";
    }

    static String extractEmail(JsonNode profile) {
        String email = firstEmail(profile.path("emails"));
        if (email.isBlank()) email = text(profile, "email");
        if (email.isBlank()) email = text(profile, "contactEmail");
        return email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") ? email : "";
    }

    private static String firstEmail(JsonNode emails) {
        if (emails.isArray()) {
            for (JsonNode entry : emails) {
                String value = entry.isObject() ? text(entry, "email")
                        : entry.isTextual() ? entry.asText("").strip() : "";
                if (!value.isBlank()) return value;
            }
            return "";
        }
        if (emails.isObject()) return text(emails, "email");
        return emails.isTextual() ? emails.asText("").strip() : "";
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.path(field);
        return value == null || value.isNull() || !value.isValueNode() ? "" : value.asText("").strip();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 indisponible", error);
        }
    }
}

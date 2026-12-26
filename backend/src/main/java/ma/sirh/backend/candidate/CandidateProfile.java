package ma.sirh.backend.candidate;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public record CandidateProfile(
        Long id,
        String name,
        String email,
        String phone,
        String city,
        String source,
        String sourceUrl,
        String contactStatus,
        List<IdentityProof> identitySources,
        List<Skill> skills,
        List<Event> events,
        JsonNode analysis) {

    public enum FieldName { FULL_NAME, EMAIL, PHONE, CITY }

    public enum EventType { EDUCATION, INTERNSHIP, EXPERIENCE, PROJECT, CERTIFICATION }

    public record IdentityProof(FieldName fieldName, String evidence, int sourcePage, int sourceBlock) {}

    public record Skill(String name, String evidence, int sourcePage, int sourceBlock) {}

    public record Event(
            EventType type,
            String title,
            String organization,
            String startDate,
            String endDate,
            String description,
            String evidence,
            int sourcePage,
            int sourceBlock) {}
}

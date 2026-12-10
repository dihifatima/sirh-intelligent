package ma.sirh.backend.dto;

import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import ma.sirh.backend.entity.CandidateEvent;
import ma.sirh.backend.entity.CandidateIdentitySource;

public record CandidateProfile(Long id, String name, String email, String phone, String city,
        String source, String sourceUrl, String contactStatus,
        List<IdentityProof> identitySources, List<Skill> skills, List<Event> events, JsonNode analysis) {
    public record IdentityProof(CandidateIdentitySource.FieldName fieldName, String evidence, int sourcePage, int sourceBlock) {}
    public record Skill(String name, String evidence, int sourcePage, int sourceBlock) {}
    public record Event(CandidateEvent.Type type, String title, String organization, String startDate, String endDate,
            String description, String evidence, int sourcePage, int sourceBlock) {}
}

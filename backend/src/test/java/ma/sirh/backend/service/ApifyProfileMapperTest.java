package ma.sirh.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Mapper checks against a synthetic provider payload; no real personal data. */
class ApifyProfileMapperTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ApifyProfileMapper profileMapper = new ApifyProfileMapper(mapper, 12);

    private JsonNode syntheticProfile(String email) throws Exception {
        return mapper.readTree("""
                {
                  "id": "urn:li:fsd_profile:TEST123",
                  "linkedinUrl": "https://www.linkedin.com/in/sara-test",
                  "firstName": "Sara",
                  "lastName": "Test",
                  "headline": "Developpeuse Java Senior",
                  "emails": [%s],
                  "about": "Developpeuse backend avec 6 ans d'experience.",
                  "location": {
                    "linkedinText": "Casablanca, Morocco",
                    "parsed": { "city": "Casablanca", "country": "Morocco" }
                  },
                  "experience": [
                    {
                      "position": "Developpeuse Java Senior",
                      "companyName": "Acme",
                      "startDate": { "month": "Jan", "year": 2021, "text": "Jan 2021" },
                      "endDate": { "text": "Present" },
                      "description": "Conception d'API REST avec Spring Boot.",
                      "skills": ["Java", "Spring Boot"]
                    }
                  ],
                  "education": [
                    {
                      "schoolName": "EMSI",
                      "degree": "Diplome d'ingenieur",
                      "fieldOfStudy": "Informatique",
                      "period": "2015 - 2018"
                    }
                  ],
                  "skills": [ { "name": "Java" }, { "name": "PostgreSQL" } ],
                  "languages": [ { "name": "Francais", "proficiency": "Courant" } ]
                }
                """.formatted(email == null ? "" : "\"" + email + "\""));
    }

    @Test
    void mapsProviderProfileIntoSearchableDocument() throws Exception {
        var mapped = profileMapper.map(syntheticProfile(null));

        assertEquals("Sara Test", mapped.document().path("profile").path("name").asText());
        assertEquals("Casablanca", mapped.document().path("profile").path("location").asText());
        assertEquals("urn:li:fsd_profile:TEST123", mapped.providerProfileId());
        assertEquals("https://www.linkedin.com/in/sara-test", mapped.sourceUrl());
        assertEquals("MISSING", mapped.contactStatus());
        assertEquals(64, mapped.pdfSha256().length());
        assertTrue(mapped.passageTexts().size() >= 2);
        assertEquals("qwen/qwen3-embedding-8b", mapped.document().path("embedding_model").asText());
        assertEquals(4096, mapped.document().path("embedding_dimensions").asInt());
    }

    @Test
    void everyPassageReferencesAnExistingBlock() throws Exception {
        var mapped = profileMapper.map(syntheticProfile(null));
        Set<Integer> blockIds = new HashSet<>();
        mapped.document().path("blocks").forEach(block -> blockIds.add(block.path("id").asInt()));

        for (JsonNode passage : mapped.document().path("passages")) {
            String section = passage.path("section").asText();
            assertTrue(List.of("experience", "project", "skills").contains(section));
            assertTrue(passage.path("page_refs").size() > 0);
            passage.path("page_refs").forEach(ref ->
                    assertTrue(blockIds.contains(ref.path("block_id").asInt())));
        }
    }

    @Test
    void providerEmailIsFlaggedAsDiscovered() throws Exception {
        var mapped = profileMapper.map(syntheticProfile("sara@example.test"));
        assertEquals("DISCOVERED", mapped.contactStatus());
        assertEquals("sara@example.test", mapped.document().path("profile").path("email").asText());
        assertTrue(mapped.hasEmail());
    }

    @Test
    void acceptsTheProviderEmailArrayShape() throws Exception {
        // Real harvestapi/linkedin-profile-search shape (email search mode):
        // "emails" is an array of objects, each carrying an email plus metadata.
        JsonNode profile = mapper.readTree("""
                {
                  "id": "ACoAAAYpbSEBoZDx8Wo_yMI89NpglAwkJlTjDhA",
                  "linkedinUrl": "https://www.linkedin.com/in/example-test",
                  "firstName": "Mohamed",
                  "lastName": "Test",
                  "emails": [
                    {
                      "email": "mohamed.test@example.ma",
                      "catchAllDomain": true,
                      "validEmailServer": true,
                      "free": false,
                      "status": "risky",
                      "qualityScore": 60
                    }
                  ],
                  "experience": [ { "position": "Developpeur", "companyName": "Acme" } ],
                  "skills": [ { "name": "Java" } ]
                }
                """);

        var mapped = profileMapper.map(profile);

        assertTrue(mapped.hasEmail());
        assertEquals("DISCOVERED", mapped.contactStatus());
        assertEquals("mohamed.test@example.ma", mapped.document().path("profile").path("email").asText());
    }

    @Test
    void acceptsTheProviderEmailObject() throws Exception {
        JsonNode profile = mapper.readTree("""
                {
                  "id": "ACoAAAYpbSEBoZDx8Wo_yMI89NpglAwkJlTjDhB",
                  "linkedinUrl": "https://www.linkedin.com/in/example-test-2",
                  "firstName": "Mohamed",
                  "lastName": "Test",
                  "emails": {
                    "email": "mohamed.test2@example.ma",
                    "catchAllDomain": false,
                    "validEmailServer": true,
                    "free": false,
                    "status": "valid",
                    "qualityScore": 80
                  },
                  "experience": [ { "position": "Developpeur", "companyName": "Acme" } ],
                  "skills": [ { "name": "Java" } ]
                }
                """);

        var mapped = profileMapper.map(profile);

        assertTrue(mapped.hasEmail());
        assertEquals("mohamed.test2@example.ma", mapped.document().path("profile").path("email").asText());
    }

    @Test
    void ignoresEmptyProviderEmailEntries() throws Exception {
        JsonNode profile = mapper.readTree("""
                {
                  "id": "ACoAAAYpbSEBoZDx8Wo_yMI89NpglAwkJlTjDhC",
                  "linkedinUrl": "https://www.linkedin.com/in/example-test-3",
                  "firstName": "Mohamed",
                  "lastName": "Test",
                  "emails": [ { "email": "", "status": "unknown" } ],
                  "experience": [ { "position": "Developpeur", "companyName": "Acme" } ],
                  "skills": [ { "name": "Java" } ]
                }
                """);

        var mapped = profileMapper.map(profile);

        assertEquals(false, mapped.hasEmail());
        assertEquals("MISSING", mapped.contactStatus());
    }

    @Test
    void acceptsASingleEmailField() throws Exception {
        JsonNode profile = mapper.readTree("""
                {
                  "id": "urn:li:fsd_profile:TEST456",
                  "linkedinUrl": "https://www.linkedin.com/in/sara-test-2",
                  "firstName": "Sara",
                  "lastName": "Test",
                  "email": "sara.string@example.test",
                  "experience": [ { "position": "Developpeuse", "companyName": "Acme" } ],
                  "skills": [ { "name": "Java" } ]
                }
                """);

        var mapped = profileMapper.map(profile);

        assertEquals("DISCOVERED", mapped.contactStatus());
        assertTrue(mapped.hasEmail());
        assertEquals("sara.string@example.test", mapped.document().path("profile").path("email").asText());
    }

    @Test
    void leavesPhoneAndEmailEmptyWhenTheProviderGivesNone() throws Exception {
        var mapped = profileMapper.map(syntheticProfile(null));

        assertTrue(mapped.document().path("profile").path("phone").isNull());
        assertTrue(mapped.document().path("profile").path("email").isNull());
        assertEquals("MISSING", mapped.contactStatus());
    }

    @Test
    void readsAPhoneOnlyWhenTheProviderReturnsOne() throws Exception {
        JsonNode profile = mapper.readTree("""
                {
                  "id": "urn:li:fsd_profile:TEST789",
                  "firstName": "Sara",
                  "lastName": "Test",
                  "phones": ["+212600000000"],
                  "experience": [ { "position": "Developpeuse", "companyName": "Acme" } ]
                }
                """);

        var mapped = profileMapper.map(profile);

        assertEquals("+212600000000", mapped.document().path("profile").path("phone").asText());
        assertEquals("MISSING", mapped.contactStatus());
    }

    @Test
    void identifiersAreStableAcrossImports() throws Exception {
        var first = profileMapper.map(syntheticProfile(null));
        var second = profileMapper.map(syntheticProfile(null));
        assertEquals(first.jobId(), second.jobId());
        assertEquals(first.pdfSha256(), second.pdfSha256());
    }

    @Test
    void rejectsProfilesWithoutExperienceOrSkills() throws Exception {
        JsonNode empty = mapper.readTree("""
                { "id": "urn:li:fsd_profile:EMPTY", "firstName": "Vide", "lastName": "Profil" }
                """);
        assertThrows(IllegalArgumentException.class, () -> profileMapper.map(empty));
    }

    @Test
    void rejectsMismatchedEmbeddingCount() throws Exception {
        var mapped = profileMapper.map(syntheticProfile(null));
        int passageCount = mapped.document().path("passages").size();
        assertTrue(passageCount >= 2);
        assertNotNull(mapped.passageTexts());
        assertThrows(IllegalArgumentException.class,
                () -> mapped.attachEmbeddings(List.of(List.of(0.1))));
    }
}

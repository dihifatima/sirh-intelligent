package ma.sirh.backend.search.v2.planning;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;

/**
 * Typed, versioned STEP 05 V2 search plan returned by FastAPI POST /prepare-search-v2.
 *
 * <p>Source span offsets use 0-based Unicode code-point indices into {@code original_query}
 * ({@code start} inclusive, {@code end} exclusive), matching Python {@code str} slicing.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record SearchPlanV2(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("planner_model") String plannerModel,
        @JsonProperty("prompt_version") String promptVersion,
        @JsonProperty("normalization_rules_version") String normalizationRulesVersion,
        @JsonProperty("query_language") String queryLanguage,
        @JsonProperty("original_query") String originalQuery,
        @JsonProperty("status") String status,
        @JsonProperty("clarification") Clarification clarification,
        @JsonProperty("required_groups") List<CriterionGroup> requiredGroups,
        @JsonProperty("preference_groups") List<CriterionGroup> preferenceGroups,
        @JsonProperty("atoms") List<Atom> atoms,
        @JsonProperty("shared_activity_constraints") List<SharedActivityConstraint> sharedActivityConstraints,
        @JsonProperty("semantic_hints") List<SemanticHint> semanticHints) {

    public static final String EXPECTED_SCHEMA_VERSION = "search_plan.v2";
    public static final int MAX_ATOMS = 32;
    public static final int MAX_REQUIRED_GROUPS = 16;
    public static final int MAX_PREFERENCE_GROUPS = 16;
    public static final int MAX_BRANCHES_PER_GROUP = 8;

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SourceSpan(
            @JsonProperty("text") String text,
            @JsonProperty("start") Integer start,
            @JsonProperty("end") Integer end) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ClarificationOption(
            @JsonProperty("label") String label,
            @JsonProperty("value") String value) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Clarification(
            @JsonProperty("reason_code") String reasonCode,
            @JsonProperty("question") String question,
            @JsonProperty("options") List<String> options,
            @JsonProperty("structured_options") List<ClarificationOption> structuredOptions) {
        public Clarification(String reasonCode, String question, List<String> options) {
            this(reasonCode, question, options, List.of());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Branch(@JsonProperty("all_of") List<String> allOf) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record CriterionGroup(
            @JsonProperty("id") String id,
            @JsonProperty("any_of") List<Branch> anyOf) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SharedActivityConstraint(
            @JsonProperty("id") String id,
            @JsonProperty("atom_ids") List<String> atomIds,
            @JsonProperty("allowed_activity_kinds") List<String> allowedActivityKinds,
            @JsonProperty("source_spans") List<SourceSpan> sourceSpans) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticHint(
            @JsonProperty("id") String id,
            @JsonProperty("text") String text,
            @JsonProperty("atom_ids") List<String> atomIds,
            @JsonProperty("group_id") String groupId,
            @JsonProperty("branch_index") Integer branchIndex) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Atom(
            @JsonProperty("id") String id,
            @JsonProperty("kind") String kind,
            @JsonProperty("polarity") String polarity,
            @JsonProperty("source_spans") List<SourceSpan> sourceSpans,
            @JsonProperty("evidence_policy") String evidencePolicy,
            @JsonProperty("retrieval_mode") String retrievalMode,
            @JsonProperty("v9_target") String v9Target,
            @JsonProperty("condition") AtomCondition condition) {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY,
            property = "type", visible = true)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ResidenceCondition.class, name = "residence"),
            @JsonSubTypes.Type(value = RoleCondition.class, name = "role"),
            @JsonSubTypes.Type(value = SkillCondition.class, name = "skill"),
            @JsonSubTypes.Type(value = ExperienceDurationCondition.class, name = "experience_duration"),
            @JsonSubTypes.Type(value = LanguageCondition.class, name = "language"),
            @JsonSubTypes.Type(value = EducationCondition.class, name = "education"),
            @JsonSubTypes.Type(value = CertificationCondition.class, name = "certification"),
            @JsonSubTypes.Type(value = SemanticCapabilityCondition.class, name = "semantic_capability")
    })
    public sealed interface AtomCondition permits
            ResidenceCondition, RoleCondition, SkillCondition, ExperienceDurationCondition,
            LanguageCondition, EducationCondition, CertificationCondition, SemanticCapabilityCondition {
        String type();
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ResidenceCondition(
            @JsonProperty("type") String type,
            @JsonProperty("city_key") String cityKey,
            @JsonProperty("city_display") String cityDisplay,
            @JsonProperty("country_key") String countryKey,
            @JsonProperty("country_display") String countryDisplay) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record RoleCondition(
            @JsonProperty("type") String type,
            @JsonProperty("normalized_text") String normalizedText,
            @JsonProperty("role_family") String roleFamily,
            @JsonProperty("match_mode") String matchMode,
            @JsonProperty("allowed_role_signals") List<String> allowedRoleSignals,
            @JsonProperty("seniority_text") String seniorityText,
            @JsonProperty("requires_activity_evidence") Boolean requiresActivityEvidence) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SkillCondition(
            @JsonProperty("type") String type,
            @JsonProperty("canonical_key") String canonicalKey,
            @JsonProperty("display_name") String displayName,
            @JsonProperty("known_alias") Boolean knownAlias,
            @JsonProperty("allow_declared") Boolean allowDeclared,
            @JsonProperty("allowed_contexts") List<String> allowedContexts,
            @JsonProperty("version_constraint") String versionConstraint,
            @JsonProperty("seniority_text") String seniorityText,
            @JsonProperty("requires_verification") Boolean requiresVerification) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ExperienceDurationCondition(
            @JsonProperty("type") String type,
            @JsonProperty("subject_skill_key") String subjectSkillKey,
            @JsonProperty("subject_display") String subjectDisplay,
            @JsonProperty("subject_known_alias") Boolean subjectKnownAlias,
            @JsonProperty("comparison") String comparison,
            @JsonProperty("months") Integer months,
            @JsonProperty("allowed_relationships") List<String> allowedRelationships,
            @JsonProperty("allowed_project_categories") List<String> allowedProjectCategories,
            @JsonProperty("exclude_ambiguous_unknown") Boolean excludeAmbiguousUnknown,
            @JsonProperty("activity_window_note") String activityWindowNote) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record LanguageCondition(
            @JsonProperty("type") String type,
            @JsonProperty("language_code") String languageCode,
            @JsonProperty("display_name") String displayName,
            @JsonProperty("known_code") Boolean knownCode,
            @JsonProperty("cefr_level") String cefrLevel,
            @JsonProperty("cefr_comparison") String cefrComparison,
            @JsonProperty("ordered_allowed_cefr") List<String> orderedAllowedCefr,
            @JsonProperty("descriptive_level") String descriptiveLevel) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record EducationCondition(
            @JsonProperty("type") String type,
            @JsonProperty("qualification_label") String qualificationLabel,
            @JsonProperty("field_text") String fieldText,
            @JsonProperty("no_automatic_equivalence") Boolean noAutomaticEquivalence) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record CertificationCondition(
            @JsonProperty("type") String type,
            @JsonProperty("certification_label") String certificationLabel,
            @JsonProperty("requires_explicit_credential") Boolean requiresExplicitCredential) implements AtomCondition {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticCapabilityCondition(
            @JsonProperty("type") String type,
            @JsonProperty("capability_text") String capabilityText,
            @JsonProperty("seniority_text") String seniorityText) implements AtomCondition {}

    /** Validate every structural, version, reference, operator, and Unicode span invariant. */
    public void validate(String expectedQuery) {
        new SearchPlanValidator(this).validate(expectedQuery);
    }
}

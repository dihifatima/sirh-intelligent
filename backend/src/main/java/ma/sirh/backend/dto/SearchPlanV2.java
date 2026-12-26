package ma.sirh.backend.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static final java.util.regex.Pattern ATOM_ID_PATTERN = java.util.regex.Pattern.compile("^r[1-9]\\d*$");
    private static final java.util.regex.Pattern REQ_GROUP_ID_PATTERN = java.util.regex.Pattern.compile("^g[1-9]\\d*$");
    private static final java.util.regex.Pattern PREF_GROUP_ID_PATTERN = java.util.regex.Pattern.compile("^p[1-9]\\d*$");
    private static final java.util.regex.Pattern SA_ID_PATTERN = java.util.regex.Pattern.compile("^sa[1-9]\\d*$");
    private static final java.util.regex.Pattern HINT_ID_PATTERN = java.util.regex.Pattern.compile("^h[1-9]\\d*$");

    private static final Set<String> VALID_LANGUAGES = Set.of("fr", "en");
    private static final Set<String> VALID_STATUSES = Set.of("ready", "needs_clarification");
    private static final Set<String> VALID_POLARITIES = Set.of("positive", "exclude");
    private static final Set<String> VALID_COMPARATORS = Set.of("gte", "gt", "lte", "lt");
    private static final Set<String> VALID_LANG_COMPARATORS = Set.of("gte", "eq");
    private static final Set<String> VALID_CEFR = Set.of("A1", "A2", "B1", "B2", "C1", "C2");
    private static final Set<String> VALID_RELATIONSHIPS = Set.of(
            "employment", "internship", "apprenticeship", "freelance");
    private static final Set<String> VALID_PROJECT_CATEGORIES = Set.of(
            "academic", "personal", "open_source", "professional", "unknown");
    private static final Set<String> VALID_V9_TARGETS = Set.of(
            "cv_residences", "cv_roles", "cv_skill_occurrences", "cv_activities",
            "cv_languages", "cv_education", "cv_certifications", "cv_passages");
    private static final Set<String> VALID_EVIDENCE_POLICIES = Set.of(
            "approved_residence", "declared_skill", "practical_activity",
            "professional_employment", "specific_activity_scope", "explicit_language",
            "declared_title_exact", "credential", "semantic_passage");
    private static final Set<String> VALID_RETRIEVAL_MODES = Set.of(
            "structured_only", "structured_with_verification",
            "hybrid_structured_and_semantic", "semantic_and_verification");
    private static final Set<String> VALID_REASON_CODES = Set.of(
            "ambiguous_experience_scope", "ambiguous_location_origin_vs_residence",
            "job_location_not_residence", "unsupported_origin_criterion",
            "preferences_only", "conflicting_constraints", "no_valid_recruitment_criteria",
            "unsupported_criteria", "unsupported_fractional_duration",
            "ambiguous_duration_pooling", "ambiguous_negation",
            "complexity_limit_exceeded", "ambiguous_query");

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
        if (!EXPECTED_SCHEMA_VERSION.equals(schemaVersion)) {
            throw new IllegalArgumentException("Unsupported search plan schema_version");
        }
        if (isBlank(plannerModel) || isBlank(promptVersion) || isBlank(normalizationRulesVersion)) {
            throw new IllegalArgumentException("Search plan metadata fields are required");
        }
        if (queryLanguage == null || !VALID_LANGUAGES.contains(queryLanguage)) {
            throw new IllegalArgumentException("Unsupported query_language");
        }
        if (originalQuery == null || originalQuery.isBlank() || originalQuery.length() > 1500) {
            throw new IllegalArgumentException("Invalid original_query");
        }
        if (expectedQuery != null && !expectedQuery.equals(originalQuery)) {
            throw new IllegalArgumentException("Search plan original_query does not match submitted query");
        }
        if (status == null || !VALID_STATUSES.contains(status)) {
            throw new IllegalArgumentException("Unsupported search plan status");
        }
        if (requiredGroups == null || preferenceGroups == null || atoms == null
                || sharedActivityConstraints == null || semanticHints == null) {
            throw new IllegalArgumentException("Search plan lists must not be null");
        }

        if ("needs_clarification".equals(status)) {
            if (clarification == null || isBlank(clarification.question())
                    || clarification.reasonCode() == null
                    || !VALID_REASON_CODES.contains(clarification.reasonCode())) {
                throw new IllegalArgumentException("Invalid clarification payload");
            }
            if (!requiredGroups.isEmpty() || !preferenceGroups.isEmpty() || !atoms.isEmpty()
                    || !sharedActivityConstraints.isEmpty() || !semanticHints.isEmpty()) {
                throw new IllegalArgumentException(
                        "needs_clarification plan must not contain executable criteria or hints");
            }
            return;
        }

        // status == "ready"
        if (clarification != null) {
            throw new IllegalArgumentException("ready plan must not include a clarification payload");
        }
        if (requiredGroups.isEmpty() || requiredGroups.size() > MAX_REQUIRED_GROUPS) {
            throw new IllegalArgumentException("Invalid required_groups count");
        }
        if (preferenceGroups.size() > MAX_PREFERENCE_GROUPS) {
            throw new IllegalArgumentException("Invalid preference_groups count");
        }
        if (atoms.isEmpty() || atoms.size() > MAX_ATOMS) {
            throw new IllegalArgumentException("Invalid atoms count");
        }

        Set<String> atomIds = new HashSet<>();
        for (Atom atom : atoms) {
            validateAtom(atom, atomIds);
        }

        Map<String, Integer> groupBranchCounts = new HashMap<>();
        Set<String> referencedAtoms = new HashSet<>();
        validateGroups(requiredGroups, "g", atomIds, groupBranchCounts, referencedAtoms);
        validateGroups(preferenceGroups, "p", atomIds, groupBranchCounts, referencedAtoms);

        if (!referencedAtoms.equals(atomIds)) {
            throw new IllegalArgumentException("Every atom must be referenced by at least one group");
        }

        Set<String> saIds = new HashSet<>();
        for (SharedActivityConstraint constraint : sharedActivityConstraints) {
            if (isBlank(constraint.id()) || !SA_ID_PATTERN.matcher(constraint.id()).matches()
                    || !saIds.add(constraint.id())) {
                throw new IllegalArgumentException("Invalid or duplicate shared_activity_constraint ID");
            }
            if (constraint.atomIds() == null || constraint.atomIds().size() < 2
                    || new HashSet<>(constraint.atomIds()).size() != constraint.atomIds().size()) {
                throw new IllegalArgumentException("Shared activity constraint requires >=2 distinct atoms");
            }
            for (String aid : constraint.atomIds()) {
                if (!atomIds.contains(aid)) {
                    throw new IllegalArgumentException("Shared activity constraint references unknown atom: " + aid);
                }
            }
            if (constraint.allowedActivityKinds() == null || constraint.allowedActivityKinds().isEmpty()) {
                throw new IllegalArgumentException("Shared activity constraint requires allowed_activity_kinds");
            }
            validateSpans(constraint.sourceSpans());
        }

        Set<String> hintIds = new HashSet<>();
        for (SemanticHint hint : semanticHints) {
            if (isBlank(hint.id()) || !HINT_ID_PATTERN.matcher(hint.id()).matches()
                    || !hintIds.add(hint.id()) || isBlank(hint.text())) {
                throw new IllegalArgumentException("Invalid semantic hint");
            }
            Integer branchCount = groupBranchCounts.get(hint.groupId());
            if (branchCount == null || hint.branchIndex() == null
                    || hint.branchIndex() < 0 || hint.branchIndex() >= branchCount) {
                throw new IllegalArgumentException("Semantic hint references invalid group or branch");
            }
            if (hint.atomIds() == null || hint.atomIds().isEmpty()) {
                throw new IllegalArgumentException("Semantic hint requires atom_ids");
            }
            for (String aid : hint.atomIds()) {
                if (!atomIds.contains(aid)) {
                    throw new IllegalArgumentException("Semantic hint references unknown atom: " + aid);
                }
            }
        }
    }

    private void validateAtom(Atom atom, Set<String> atomIds) {
        if (atom == null || isBlank(atom.id()) || !ATOM_ID_PATTERN.matcher(atom.id()).matches()
                || !atomIds.add(atom.id())) {
            throw new IllegalArgumentException("Invalid or duplicate atom ID");
        }
        if (atom.polarity() == null || !VALID_POLARITIES.contains(atom.polarity())) {
            throw new IllegalArgumentException("Invalid atom polarity");
        }
        if (atom.evidencePolicy() == null || !VALID_EVIDENCE_POLICIES.contains(atom.evidencePolicy())) {
            throw new IllegalArgumentException("Invalid atom evidence_policy");
        }
        if (atom.retrievalMode() == null || !VALID_RETRIEVAL_MODES.contains(atom.retrievalMode())) {
            throw new IllegalArgumentException("Invalid atom retrieval_mode");
        }
        if (atom.v9Target() == null || !VALID_V9_TARGETS.contains(atom.v9Target())) {
            throw new IllegalArgumentException("Invalid atom v9_target");
        }
        if (atom.condition() == null || !atom.condition().type().equals(atom.kind())) {
            throw new IllegalArgumentException("Atom kind and condition.type must match");
        }
        validateSpans(atom.sourceSpans());
        validateCondition(atom.condition());
    }

    private void validateCondition(AtomCondition condition) {
        if (condition instanceof ResidenceCondition r) {
            if (isBlank(r.cityKey()) && isBlank(r.countryKey())) {
                throw new IllegalArgumentException("ResidenceCondition requires city_key or country_key");
            }
        } else if (condition instanceof RoleCondition r) {
            if (isBlank(r.normalizedText()) || r.requiresActivityEvidence() == null) {
                throw new IllegalArgumentException("Invalid RoleCondition");
            }
            if (!Set.of("practical_capability", "exact_declared_title").contains(r.matchMode())) {
                throw new IllegalArgumentException("Invalid role match_mode");
            }
            if ("exact_declared_title".equals(r.matchMode())
                    && r.allowedRoleSignals() != null && !r.allowedRoleSignals().isEmpty()) {
                throw new IllegalArgumentException("Exact title cannot allow derived role signals");
            }
        } else if (condition instanceof SkillCondition s) {
            if (isBlank(s.canonicalKey()) || isBlank(s.displayName())
                    || s.allowedContexts() == null || s.allowedContexts().isEmpty()) {
                throw new IllegalArgumentException("Invalid SkillCondition");
            }
        } else if (condition instanceof ExperienceDurationCondition e) {
            if (e.comparison() == null || !VALID_COMPARATORS.contains(e.comparison())) {
                throw new IllegalArgumentException("Invalid duration comparison operator");
            }
            if (e.months() == null || e.months() < 1) {
                throw new IllegalArgumentException("Experience duration months must be >= 1");
            }
            boolean hasRel = e.allowedRelationships() != null && !e.allowedRelationships().isEmpty();
            boolean hasProj = e.allowedProjectCategories() != null && !e.allowedProjectCategories().isEmpty();
            if (!hasRel && !hasProj) {
                throw new IllegalArgumentException("ExperienceDurationCondition requires an explicit scope");
            }
            if (e.allowedRelationships() != null && !VALID_RELATIONSHIPS.containsAll(e.allowedRelationships())) {
                throw new IllegalArgumentException("Unsupported activity relationship in duration condition");
            }
            if (e.allowedProjectCategories() != null
                    && !VALID_PROJECT_CATEGORIES.containsAll(e.allowedProjectCategories())) {
                throw new IllegalArgumentException("Unsupported project category in duration condition");
            }
        } else if (condition instanceof LanguageCondition l) {
            if (isBlank(l.languageCode()) || isBlank(l.displayName())) {
                throw new IllegalArgumentException("Invalid LanguageCondition");
            }
            if (l.cefrLevel() != null) {
                if (!VALID_CEFR.contains(l.cefrLevel())
                        || l.cefrComparison() == null || !VALID_LANG_COMPARATORS.contains(l.cefrComparison())
                        || l.orderedAllowedCefr() == null || l.orderedAllowedCefr().isEmpty()) {
                    throw new IllegalArgumentException("Invalid CEFR language constraint");
                }
            }
        } else if (condition instanceof EducationCondition ed) {
            if (isBlank(ed.qualificationLabel()) || !Boolean.TRUE.equals(ed.noAutomaticEquivalence())) {
                throw new IllegalArgumentException("Invalid EducationCondition");
            }
        } else if (condition instanceof CertificationCondition cert) {
            if (isBlank(cert.certificationLabel()) || !Boolean.TRUE.equals(cert.requiresExplicitCredential())) {
                throw new IllegalArgumentException("Invalid CertificationCondition");
            }
        } else if (condition instanceof SemanticCapabilityCondition sem) {
            if (isBlank(sem.capabilityText())) {
                throw new IllegalArgumentException("Invalid SemanticCapabilityCondition");
            }
        }
    }

    private void validateGroups(
            List<CriterionGroup> groups,
            String prefix,
            Set<String> atomIds,
            Map<String, Integer> groupBranchCounts,
            Set<String> referencedAtoms) {
        var pattern = "g".equals(prefix) ? REQ_GROUP_ID_PATTERN : PREF_GROUP_ID_PATTERN;
        for (CriterionGroup group : groups) {
            if (group == null || isBlank(group.id()) || !pattern.matcher(group.id()).matches()
                    || groupBranchCounts.containsKey(group.id())) {
                throw new IllegalArgumentException("Invalid or duplicate group ID");
            }
            if (group.anyOf() == null || group.anyOf().isEmpty() || group.anyOf().size() > MAX_BRANCHES_PER_GROUP) {
                throw new IllegalArgumentException("Invalid branch count in group " + group.id());
            }
            groupBranchCounts.put(group.id(), group.anyOf().size());
            for (Branch branch : group.anyOf()) {
                if (branch == null || branch.allOf() == null || branch.allOf().isEmpty()) {
                    throw new IllegalArgumentException("Empty branch in group " + group.id());
                }
                Set<String> seenInBranch = new HashSet<>();
                for (String aid : branch.allOf()) {
                    if (!atomIds.contains(aid)) {
                        throw new IllegalArgumentException("Dangling atom ID in group " + group.id() + ": " + aid);
                    }
                    if (!seenInBranch.add(aid)) {
                        throw new IllegalArgumentException("Duplicate atom ID inside branch of " + group.id());
                    }
                    referencedAtoms.add(aid);
                }
            }
        }
    }

    private void validateSpans(List<SourceSpan> spans) {
        if (spans == null || spans.isEmpty()) {
            throw new IllegalArgumentException("source_spans must be non-empty");
        }
        int totalCodePoints = originalQuery.codePointCount(0, originalQuery.length());
        for (SourceSpan span : spans) {
            if (span == null || isBlank(span.text()) || span.start() == null || span.end() == null) {
                throw new IllegalArgumentException("Invalid source span");
            }
            if (span.start() < 0 || span.end() <= span.start() || span.end() > totalCodePoints) {
                throw new IllegalArgumentException("Source span code-point offsets out of bounds");
            }
            int charStart = originalQuery.offsetByCodePoints(0, span.start());
            int charEnd = originalQuery.offsetByCodePoints(0, span.end());
            if (!originalQuery.substring(charStart, charEnd).equals(span.text())) {
                throw new IllegalArgumentException("Source span text does not match original_query at offsets");
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

package ma.sirh.backend.search.v2.planning;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.Atom;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.AtomCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.Branch;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.CertificationCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.CriterionGroup;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.EducationCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.ExperienceDurationCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.LanguageCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.ResidenceCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.RoleCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.SemanticCapabilityCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.SemanticHint;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.SharedActivityConstraint;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.SkillCondition;
import ma.sirh.backend.search.v2.planning.SearchPlanV2.SourceSpan;

import static ma.sirh.backend.search.v2.planning.SearchPlanV2.EXPECTED_SCHEMA_VERSION;
import static ma.sirh.backend.search.v2.planning.SearchPlanV2.MAX_ATOMS;
import static ma.sirh.backend.search.v2.planning.SearchPlanV2.MAX_BRANCHES_PER_GROUP;
import static ma.sirh.backend.search.v2.planning.SearchPlanV2.MAX_PREFERENCE_GROUPS;
import static ma.sirh.backend.search.v2.planning.SearchPlanV2.MAX_REQUIRED_GROUPS;

/** Validates the private AI search-plan contract independently of its wire records. */
final class SearchPlanValidator {
    private final SearchPlanV2 plan;

    SearchPlanValidator(SearchPlanV2 plan) {
        this.plan = plan;
    }

    private static final java.util.regex.Pattern ATOM_ID_PATTERN = java.util.regex.Pattern.compile("^r[1-9]\\d*$");
    private static final java.util.regex.Pattern REQ_GROUP_ID_PATTERN = java.util.regex.Pattern.compile("^g[1-9]\\d*$");
    private static final java.util.regex.Pattern PREF_GROUP_ID_PATTERN = java.util.regex.Pattern.compile("^p[1-9]\\d*$");
    private static final java.util.regex.Pattern SA_ID_PATTERN = java.util.regex.Pattern.compile("^sa[1-9]\\d*$");
    private static final java.util.regex.Pattern HINT_ID_PATTERN = java.util.regex.Pattern.compile("^h[1-9]\\d*$");

    private static final Set<String> VALID_LANGUAGES = Set.of("fr", "en");
    private static final Set<String> VALID_STATUSES = Set.of("ready", "needs_clarification");
    private static final Set<String> VALID_POLARITIES = Set.of("positive", "exclude");
    private static final Set<String> VALID_COMPARATORS = Set.of("eq", "gte", "gt", "lte", "lt");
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

    /** Validate every structural, version, reference, operator, and Unicode span invariant. */
    void validate(String expectedQuery) {
        if (!EXPECTED_SCHEMA_VERSION.equals(plan.schemaVersion())) {
            throw new IllegalArgumentException("Unsupported search plan schema_version");
        }
        if (isBlank(plan.plannerModel()) || isBlank(plan.promptVersion()) || isBlank(plan.normalizationRulesVersion())) {
            throw new IllegalArgumentException("Search plan metadata fields are required");
        }
        if (plan.queryLanguage() == null || !VALID_LANGUAGES.contains(plan.queryLanguage())) {
            throw new IllegalArgumentException("Unsupported query_language");
        }
        if (plan.originalQuery() == null || plan.originalQuery().isBlank() || plan.originalQuery().length() > 1500) {
            throw new IllegalArgumentException("Invalid original_query");
        }
        if (expectedQuery != null && !expectedQuery.equals(plan.originalQuery())) {
            throw new IllegalArgumentException("Search plan original_query does not match submitted query");
        }
        if (plan.status() == null || !VALID_STATUSES.contains(plan.status())) {
            throw new IllegalArgumentException("Unsupported search plan status");
        }
        if (plan.requiredGroups() == null || plan.preferenceGroups() == null || plan.atoms() == null
                || plan.sharedActivityConstraints() == null || plan.semanticHints() == null) {
            throw new IllegalArgumentException("Search plan lists must not be null");
        }

        if ("needs_clarification".equals(plan.status())) {
            if (plan.clarification() == null || isBlank(plan.clarification().question())
                    || plan.clarification().reasonCode() == null
                    || !VALID_REASON_CODES.contains(plan.clarification().reasonCode())) {
                throw new IllegalArgumentException("Invalid clarification payload");
            }
            if (!plan.requiredGroups().isEmpty() || !plan.preferenceGroups().isEmpty() || !plan.atoms().isEmpty()
                    || !plan.sharedActivityConstraints().isEmpty() || !plan.semanticHints().isEmpty()) {
                throw new IllegalArgumentException(
                        "needs_clarification plan must not contain executable criteria or hints");
            }
            return;
        }

        // status == "ready"
        if (plan.clarification() != null) {
            throw new IllegalArgumentException("ready plan must not include a clarification payload");
        }
        if (plan.requiredGroups().isEmpty() || plan.requiredGroups().size() > MAX_REQUIRED_GROUPS) {
            throw new IllegalArgumentException("Invalid required_groups count");
        }
        if (plan.preferenceGroups().size() > MAX_PREFERENCE_GROUPS) {
            throw new IllegalArgumentException("Invalid preference_groups count");
        }
        if (plan.atoms().isEmpty() || plan.atoms().size() > MAX_ATOMS) {
            throw new IllegalArgumentException("Invalid atoms count");
        }

        Set<String> atomIds = new HashSet<>();
        for (Atom atom : plan.atoms()) {
            validateAtom(atom, atomIds);
        }

        Map<String, Integer> groupBranchCounts = new HashMap<>();
        Set<String> referencedAtoms = new HashSet<>();
        validateGroups(plan.requiredGroups(), "g", atomIds, groupBranchCounts, referencedAtoms);
        validateGroups(plan.preferenceGroups(), "p", atomIds, groupBranchCounts, referencedAtoms);

        if (!referencedAtoms.equals(atomIds)) {
            throw new IllegalArgumentException("Every atom must be referenced by at least one group");
        }

        Set<String> saIds = new HashSet<>();
        for (SharedActivityConstraint constraint : plan.sharedActivityConstraints()) {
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
        for (SemanticHint hint : plan.semanticHints()) {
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
            if (e.months() == null || e.months() < 0) {
                throw new IllegalArgumentException("Experience duration months must be >= 0");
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
        int totalCodePoints = plan.originalQuery().codePointCount(0, plan.originalQuery().length());
        for (SourceSpan span : spans) {
            if (span == null || isBlank(span.text()) || span.start() == null || span.end() == null) {
                throw new IllegalArgumentException("Invalid source span");
            }
            if (span.start() < 0 || span.end() <= span.start() || span.end() > totalCodePoints) {
                throw new IllegalArgumentException("Source span code-point offsets out of bounds");
            }
            int charStart = plan.originalQuery().offsetByCodePoints(0, span.start());
            int charEnd = plan.originalQuery().offsetByCodePoints(0, span.end());
            if (!plan.originalQuery().substring(charStart, charEnd).equals(span.text())) {
                throw new IllegalArgumentException("Source span text does not match original_query at offsets");
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

-- Read-only Step 04 diagnostic queries (no personal contact details returned).

-- 1. Normalized V2 coverage across candidates, analyses, passages, and fact sets
SELECT
    (SELECT count(*) FROM candidates) AS total_candidates,
    (SELECT count(*) FROM cv_analyses) AS total_analyses,
    (SELECT count(*) FROM cv_analyses WHERE NOT (profile ? 'extraction_v2')) AS v1_analyses,
    (SELECT count(*) FROM cv_analyses WHERE profile ? 'extraction_v2' AND (profile->'extraction_v2') ? 'normalized') AS normalized_v2_analyses,
    (SELECT count(*) FROM cv_fact_sets) AS projected_fact_sets,
    (SELECT count(*) FROM cv_passages) AS total_passages;

-- 2. Candidate-scoped normalized summary (no raw email/phone/CV prose)
SELECT
    fs.candidate_id,
    fs.schema_version,
    fs.normalization_version,
    fs.rules_version,
    fs.projection_version,
    r.city_key AS approved_residence_city,
    (SELECT count(*) FROM cv_activities a WHERE a.candidate_id = fs.candidate_id) AS activity_count,
    (SELECT count(*) FROM cv_skill_facts sf WHERE sf.candidate_id = fs.candidate_id) AS skill_count,
    (SELECT count(*) FROM cv_languages l WHERE l.candidate_id = fs.candidate_id) AS language_rows,
    jsonb_array_length(fs.issues) AS issue_count
FROM cv_fact_sets fs
LEFT JOIN cv_residences r ON r.candidate_id = fs.candidate_id
ORDER BY fs.candidate_id;

-- 3. Skill occurrences joined strictly to their own candidate's activities with evidence pointers
SELECT
    so.candidate_id,
    so.canonical_key,
    so.context,
    so.activity_id,
    a.activity_kind,
    a.relationship,
    a.project_category,
    a.start_value,
    a.end_value,
    a.end_state,
    so.evidence_pointer,
    so.evidence_block_id,
    so.needs_review
FROM cv_skill_occurrences so
LEFT JOIN cv_activities a
       ON a.candidate_id = so.candidate_id
      AND a.activity_id = so.activity_id
ORDER BY so.candidate_id, so.canonical_key, so.context, so.activity_id NULLS FIRST;

-- 4. Counterexample check: Java in confirmed salaried employment vs project vs internship vs declared-only
SELECT
    so.candidate_id,
    count(*) FILTER (WHERE so.context = 'employment' AND a.relationship = 'employment') AS java_employment_rows,
    count(*) FILTER (WHERE so.context = 'internship' AND a.relationship = 'internship') AS java_internship_rows,
    count(*) FILTER (WHERE so.context = 'project' AND a.activity_kind = 'project') AS java_project_rows,
    count(*) FILTER (WHERE so.context = 'declared_skill' AND so.activity_id IS NULL) AS java_declared_rows
FROM cv_skill_occurrences so
LEFT JOIN cv_activities a
       ON a.candidate_id = so.candidate_id
      AND a.activity_id = so.activity_id
WHERE so.canonical_key = 'java'
GROUP BY so.candidate_id
ORDER BY so.candidate_id;

-- 5. Orphan and duplicate integrity checks (all counts must be 0)
SELECT
    (SELECT count(*) FROM cv_fact_sets fs LEFT JOIN cv_analyses a ON a.candidate_id = fs.candidate_id WHERE a.candidate_id IS NULL) AS orphan_fact_sets,
    (SELECT count(*) FROM cv_skill_occurrences so LEFT JOIN cv_skill_facts sf ON sf.candidate_id = so.candidate_id AND sf.canonical_key = so.canonical_key WHERE sf.candidate_id IS NULL) AS orphan_skill_occurrences,
    (SELECT count(*) FROM cv_skill_occurrences so LEFT JOIN cv_activities a ON a.candidate_id = so.candidate_id AND a.activity_id = so.activity_id AND a.activity_kind = so.activity_kind WHERE so.activity_id IS NOT NULL AND a.activity_id IS NULL) AS mismatched_activity_occurrences,
    (SELECT count(*) FROM (
        SELECT candidate_id, canonical_key, context, activity_id, evidence_pointer, evidence_block_id
        FROM cv_skill_occurrences
        GROUP BY candidate_id, canonical_key, context, activity_id, evidence_pointer, evidence_block_id
        HAVING count(*) > 1
    ) dup) AS duplicate_skill_occurrences;

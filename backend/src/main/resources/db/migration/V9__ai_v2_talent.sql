CREATE SCHEMA ai_v2;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE ai_v2.cv_jobs (
    id uuid PRIMARY KEY,
    sha256 char(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    pipeline_version text NOT NULL,
    state text NOT NULL CHECK (state IN ('PENDING','PROCESSING','DONE','NEEDS_REVIEW','FAILED')),
    pdf bytea CHECK (octet_length(pdf) <= 10485760),
    candidate_id bigint REFERENCES candidates(id) ON DELETE CASCADE,
    attempts integer NOT NULL DEFAULT 0,
    lease_until timestamptz,
    lease_token uuid,
    reason text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ai_v2_jobs_reusable ON ai_v2.cv_jobs(sha256, pipeline_version)
    WHERE state <> 'FAILED';
CREATE INDEX ai_v2_jobs_queue ON ai_v2.cv_jobs(state, created_at);

CREATE TABLE ai_v2.profiles (
    candidate_id bigint PRIMARY KEY REFERENCES candidates(id) ON DELETE CASCADE,
    profile jsonb NOT NULL,
    blocks jsonb NOT NULL,
    legacy_projection jsonb NOT NULL,
    derived jsonb NOT NULL,
    search_text tsvector NOT NULL,
    profile_embedding vector(4096) NOT NULL,
    pipeline_version text NOT NULL,
    rules_version text NOT NULL,
    prompt_version text NOT NULL,
    extraction_model text NOT NULL,
    embedding_model text NOT NULL,
    indexed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ai_v2_profiles_fts ON ai_v2.profiles USING gin(search_text);

CREATE TABLE ai_v2.experiences (
    candidate_id bigint NOT NULL REFERENCES ai_v2.profiles(candidate_id) ON DELETE CASCADE,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    experience jsonb NOT NULL,
    embedding vector(4096) NOT NULL,
    PRIMARY KEY(candidate_id, ordinal)
);

CREATE TABLE ai_v2.entities (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('skill','company','school','title','language','location')),
    canonical_key text NOT NULL CHECK (canonical_key <> ''),
    label text NOT NULL,
    UNIQUE(kind, canonical_key)
);
CREATE TABLE ai_v2.aliases (
    entity_id bigint NOT NULL REFERENCES ai_v2.entities(id) ON DELETE CASCADE,
    raw_label text NOT NULL,
    alias_key text NOT NULL,
    PRIMARY KEY(entity_id, raw_label)
);
CREATE INDEX ai_v2_alias_keys ON ai_v2.aliases(alias_key);
CREATE TABLE ai_v2.entity_links (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    candidate_id bigint NOT NULL REFERENCES ai_v2.profiles(candidate_id) ON DELETE CASCADE,
    entity_id bigint REFERENCES ai_v2.entities(id),
    kind text NOT NULL,
    raw_label text NOT NULL,
    raw_key text NOT NULL,
    provenance jsonb NOT NULL,
    method text NOT NULL,
    confidence double precision CHECK (confidence >= 0 AND confidence <= 1),
    suggestions jsonb NOT NULL DEFAULT '[]'
);
CREATE INDEX ai_v2_entity_review ON ai_v2.entity_links(id) WHERE entity_id IS NULL;
CREATE INDEX ai_v2_entity_candidate ON ai_v2.entity_links(candidate_id, kind);
CREATE INDEX ai_v2_entity_fuzzy ON ai_v2.entities USING gin(canonical_key gin_trgm_ops);
CREATE TABLE ai_v2.entity_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operation text NOT NULL,
    kept_id bigint NOT NULL,
    previous_id bigint,
    reviewed_link_id bigint,
    actor text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ai_v2.search_events (
    id uuid PRIMARY KEY,
    decision text NOT NULL,
    metrics jsonb NOT NULL,
    prompt_version text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ai_v2.backfill_reviews (
    candidate_id bigint PRIMARY KEY REFERENCES candidates(id) ON DELETE CASCADE,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ai_v2.search_candidates (
    search_id uuid NOT NULL REFERENCES ai_v2.search_events(id) ON DELETE CASCADE,
    candidate_id bigint NOT NULL REFERENCES candidates(id) ON DELETE CASCADE,
    status text NOT NULL,
    PRIMARY KEY(search_id, candidate_id)
);
CREATE TABLE ai_v2.recruiter_actions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    search_id uuid NOT NULL,
    candidate_id bigint NOT NULL,
    action text NOT NULL CHECK (action IN ('SHORTLIST','REJECT')),
    reason_code text CHECK (reason_code IN ('REQUIREMENTS','RELEVANCE','AVAILABILITY')),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY(search_id, candidate_id) REFERENCES ai_v2.search_candidates ON DELETE CASCADE,
    CHECK ((action='REJECT')=(reason_code IS NOT NULL))
);

CREATE FUNCTION ai_v2.resolve_review(link_id bigint, kept bigint, reviewer text)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE link ai_v2.entity_links;
BEGIN
    SELECT * INTO STRICT link FROM ai_v2.entity_links WHERE id = link_id FOR UPDATE;
    PERFORM id FROM ai_v2.entities WHERE id = kept AND kind = link.kind FOR UPDATE;
    IF NOT FOUND OR link.entity_id IS NOT NULL THEN RAISE EXCEPTION 'Invalid review decision'; END IF;
    UPDATE ai_v2.entity_links SET entity_id = kept, method = 'human', confidence = 1 WHERE id = link_id;
    INSERT INTO ai_v2.aliases VALUES (kept, link.raw_label, link.raw_key) ON CONFLICT DO NOTHING;
    INSERT INTO ai_v2.entity_audit(operation, kept_id, reviewed_link_id, actor)
        VALUES ('review', kept, link_id, reviewer);
END;
$$;

CREATE FUNCTION ai_v2.review_candidates(link_id bigint, fuzzy_floor real DEFAULT 0.35)
RETURNS TABLE(id bigint, label text, confidence real) LANGUAGE sql STABLE AS $$
    SELECT e.id, e.label, ranked.confidence
    FROM ai_v2.entity_links l JOIN ai_v2.entities e USING (kind)
    CROSS JOIN LATERAL (
        SELECT greatest(similarity(l.raw_key,e.canonical_key), COALESCE((
            SELECT max(similarity(l.raw_key,a.alias_key)) FROM ai_v2.aliases a WHERE a.entity_id=e.id
        ),0)) AS confidence
    ) ranked
    WHERE l.id=link_id AND l.entity_id IS NULL
      AND (ranked.confidence>=fuzzy_floor OR l.suggestions ? e.label)
    ORDER BY ranked.confidence DESC, e.id LIMIT 5;
$$;

CREATE FUNCTION ai_v2.merge_entities(discarded bigint, kept bigint, reviewer text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    PERFORM id FROM ai_v2.entities WHERE id IN (discarded, kept) ORDER BY id FOR UPDATE;
    IF discarded = kept OR NOT EXISTS (
        SELECT 1 FROM ai_v2.entities a JOIN ai_v2.entities b USING (kind)
        WHERE a.id = discarded AND b.id = kept
    ) THEN RAISE EXCEPTION 'Invalid entity merge'; END IF;
    INSERT INTO ai_v2.aliases SELECT kept, raw_label, alias_key FROM ai_v2.aliases
        WHERE entity_id = discarded ON CONFLICT DO NOTHING;
    INSERT INTO ai_v2.aliases SELECT kept, label, canonical_key FROM ai_v2.entities
        WHERE id = discarded ON CONFLICT DO NOTHING;
    UPDATE ai_v2.entity_links SET entity_id = kept WHERE entity_id = discarded;
    DELETE FROM ai_v2.entities WHERE id = discarded;
    INSERT INTO ai_v2.entity_audit(operation, kept_id, previous_id, actor)
        VALUES ('merge', kept, discarded, reviewer);
END;
$$;

-- Each criterion yields MET, MISSING or UNVERIFIED before vector retrieval.
CREATE FUNCTION ai_v2.filter_status(p ai_v2.profiles, criterion jsonb)
RETURNS text LANGUAGE sql STABLE AS $$
WITH input AS (
    SELECT criterion->>'kind' AS kind, criterion->>'key' AS key,
           (criterion->>'minimum')::integer AS minimum, criterion->>'operator' AS operator,
           p.derived AS d
), entity AS (
    SELECT EXISTS (
        SELECT FROM ai_v2.entity_links l JOIN ai_v2.entities e ON e.id = l.entity_id
        WHERE l.candidate_id = p.candidate_id AND l.kind = input.kind
          AND (e.canonical_key = input.key OR EXISTS (
              SELECT FROM ai_v2.aliases a WHERE a.entity_id = e.id AND a.alias_key = input.key
              AND NOT EXISTS (SELECT FROM ai_v2.aliases collision
                  JOIN ai_v2.entities other ON collision.entity_id = other.id
                  WHERE collision.alias_key = input.key AND other.kind = e.kind AND other.id <> e.id)
          ))
    ) AS confirmed
    FROM input
), seen_language AS (
    SELECT CASE WHEN count(DISTINCT value->>'normalized_level')
                    FILTER (WHERE value->>'normalized_level'<>'unspecified') <= 1
                THEN MAX(array_position(ARRAY['A1','A2','B1','B2','C1','C2'], value->>'normalized_level'))
                ELSE NULL END AS level
    FROM input CROSS JOIN LATERAL jsonb_array_elements(d->'normalized_languages')
    WHERE value->>'key' = input.key OR EXISTS (
        SELECT FROM ai_v2.entity_links l JOIN ai_v2.entities e ON e.id = l.entity_id
        WHERE l.candidate_id = p.candidate_id AND l.kind = 'language' AND l.raw_label = value->>'raw'
          AND (e.canonical_key = input.key OR EXISTS (
            SELECT FROM ai_v2.aliases a WHERE a.entity_id=e.id AND a.alias_key=input.key
          ))
    )
), numeric_value AS (
    SELECT CASE kind
        WHEN 'professional' THEN (d->>'professional_experience_months')::integer
        WHEN 'combined' THEN (d->>'professional_with_internships_months')::integer
        WHEN 'internship' THEN (d->>'counted_internship_months')::integer
        WHEN 'seniority' THEN array_position(ARRAY['junior','mid','senior','lead'], d->>'seniority_by_years')
    END AS observed,
    CASE
        WHEN kind = 'combined' THEN d->'incomplete_experience' ?| (CASE WHEN (d->>'apprenticeship_as_internship')::boolean
            THEN ARRAY['professional','internship','apprenticeship'] ELSE ARRAY['professional','internship'] END)
        WHEN kind = 'internship' THEN d->'incomplete_experience' ?| (CASE WHEN (d->>'apprenticeship_as_internship')::boolean
            THEN ARRAY['internship','apprenticeship'] ELSE ARRAY['internship'] END)
        ELSE d->'incomplete_experience' ? 'professional'
    END AS incomplete
    FROM input
)
SELECT CASE
    WHEN kind IN ('professional','combined','internship','seniority') THEN
        CASE WHEN observed IS NULL THEN 'UNVERIFIED'
             WHEN operator = 'eq' AND observed = minimum AND NOT incomplete THEN 'MET'
             WHEN operator = 'lte' AND observed <= minimum AND NOT incomplete THEN 'MET'
             WHEN operator IN ('eq','lte') AND observed > minimum THEN 'MISSING'
             WHEN COALESCE(operator,'gte') = 'gte' AND observed >= minimum THEN 'MET'
             WHEN incomplete THEN 'UNVERIFIED' ELSE 'MISSING' END
    WHEN kind = 'language' AND confirmed THEN
        CASE WHEN minimum IS NULL THEN 'MET' WHEN level IS NULL THEN 'UNVERIFIED'
             WHEN level >= minimum THEN 'MET' ELSE 'MISSING' END
    WHEN kind IN ('skill','location') AND confirmed THEN 'MET'
    WHEN kind = 'location' AND EXISTS (SELECT FROM ai_v2.entity_links l
        WHERE l.candidate_id = p.candidate_id AND l.kind = 'location' AND l.entity_id IS NOT NULL) THEN 'MISSING'
    ELSE 'UNVERIFIED'
END
FROM input CROSS JOIN entity CROSS JOIN numeric_value CROSS JOIN seen_language;
$$;

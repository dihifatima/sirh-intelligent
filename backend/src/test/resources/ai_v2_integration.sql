-- Run only on a disposable database migrated through V9.
BEGIN;
INSERT INTO candidates(id, full_name) OVERRIDING SYSTEM VALUE VALUES
    (90001,'Fixture A'),(90002,'Fixture B'),(90003,'Fixture C');
INSERT INTO ai_v2.profiles(candidate_id,profile,blocks,legacy_projection,derived,search_text,profile_embedding,
                           pipeline_version,rules_version,prompt_version,extraction_model,embedding_model)
SELECT id, '{}', '[]', '{}',
       CASE id WHEN 90001 THEN '{"professional_experience_months":48,"incomplete_experience":[],
           "seniority_by_years":"mid","normalized_languages":[{"key":"french","raw":"Français","normalized_level":"C1"}]}'
       WHEN 90002 THEN '{"professional_experience_months":12,"incomplete_experience":["professional"],
           "normalized_languages":[{"key":"french","raw":"Français","normalized_level":"unspecified"}]}'
       ELSE '{"professional_experience_months":12,"incomplete_experience":[]}' END::jsonb,
       to_tsvector('simple','Python API PostgreSQL'),
       (ARRAY[1::real] || array_fill(0::real,ARRAY[4095]))::vector,
       'ai-v2.1','rules-v2.1','profile-v2.1','fixture','qwen/qwen3-embedding-8b'
FROM candidates WHERE id IN (90001,90002,90003);
INSERT INTO ai_v2.entities(kind,canonical_key,label) VALUES ('language','french','French'),
    ('skill','python','Python'),('skill','python duplicate','Python duplicate');
INSERT INTO ai_v2.entity_links(candidate_id,entity_id,kind,raw_label,raw_key,provenance,method)
SELECT candidates.id,e.id,'language','Français','francais','[]','alias' FROM candidates
CROSS JOIN ai_v2.entities e WHERE candidates.id IN (90001,90002) AND e.canonical_key='french';
INSERT INTO ai_v2.entity_links(candidate_id,kind,raw_label,raw_key,provenance,method)
VALUES (90001,'skill','PY','py','[]','review');
INSERT INTO ai_v2.cv_jobs(id,sha256,pipeline_version,state,pdf)
VALUES ('8b18e4cd-c57c-41b8-a053-2515271333c2',repeat('b',64),'ai-v2.1','PENDING','\x255044462d');
INSERT INTO ai_v2.cv_jobs(id,sha256,pipeline_version,state,pdf)
VALUES ('8d9ecfd6-3823-4fdb-a7bb-73a40b12b552',repeat('b',64),'ai-v2.2','PENDING','\x255044462d');
DO $$
DECLARE kept bigint;
DECLARE duplicate bigint;
DECLARE link bigint;
BEGIN
    SELECT id INTO kept FROM ai_v2.entities WHERE canonical_key='python';
    SELECT id INTO duplicate FROM ai_v2.entities WHERE canonical_key='python duplicate';
    SELECT id INTO link FROM ai_v2.entity_links WHERE raw_key='py';
    IF NOT EXISTS (SELECT FROM ai_v2.review_candidates(link, 0.05) WHERE id=kept) THEN
        RAISE EXCEPTION 'Database shortlist failed';
    END IF;
    PERFORM ai_v2.resolve_review(link,duplicate,'synthetic-test');
    PERFORM ai_v2.merge_entities(duplicate,kept,'synthetic-test');
    IF NOT EXISTS (SELECT FROM ai_v2.aliases WHERE entity_id=kept AND alias_key='py')
       OR (SELECT count(*) FROM ai_v2.entity_audit WHERE actor='synthetic-test') <> 2 THEN
        RAISE EXCEPTION 'Review or merge lost provenance';
    END IF;
END $$;
DO $$
DECLARE actual text[];
BEGIN
    SELECT array_agg(ai_v2.filter_status(p,'{"kind":"professional","minimum":36}') ORDER BY candidate_id)
    INTO actual FROM ai_v2.profiles p WHERE candidate_id BETWEEN 90001 AND 90003;
    IF actual IS DISTINCT FROM ARRAY['MET','UNVERIFIED','MISSING'] THEN
        RAISE EXCEPTION 'Unexpected duration verdicts %',actual;
    END IF;
    SELECT array_agg(ai_v2.filter_status(p,'{"kind":"language","minimum":5,"key":"french"}') ORDER BY candidate_id)
    INTO actual FROM ai_v2.profiles p WHERE candidate_id BETWEEN 90001 AND 90003;
    IF actual IS DISTINCT FROM ARRAY['MET','UNVERIFIED','UNVERIFIED'] THEN
        RAISE EXCEPTION 'Unexpected language verdicts %',actual;
    END IF;
    IF (SELECT ai_v2.filter_status(p,'{"kind":"skill","key":"py"}') FROM ai_v2.profiles p WHERE candidate_id=90001)
        IS DISTINCT FROM 'MET' THEN RAISE EXCEPTION 'Missing human-reviewed alias'; END IF;
    IF (SELECT count(*) FROM ai_v2.profiles p WHERE p.candidate_id BETWEEN 90001 AND 90003
        AND ai_v2.filter_status(p,'{"kind":"professional","minimum":600}')='MET') <> 0 THEN
        RAISE EXCEPTION 'Unexpected suitable candidate';
    END IF;
    IF (SELECT count(*) FROM ai_v2.profiles p CROSS JOIN websearch_to_tsquery('simple','Python') keywords
        WHERE p.candidate_id BETWEEN 90001 AND 90003 AND p.search_text @@ keywords) <> 3 THEN
        RAISE EXCEPTION 'Full-text retrieval failed';
    END IF;
    IF (SELECT profile_embedding <=> profile_embedding FROM ai_v2.profiles WHERE candidate_id=90001) <> 0 THEN
        RAISE EXCEPTION 'Cosine self-distance failed';
    END IF;
END $$;
DO $$
BEGIN
    BEGIN
        INSERT INTO ai_v2.cv_jobs(id,sha256,pipeline_version,state,pdf)
        VALUES ('cc4ce593-7bd7-44a8-9752-39f62183d245',repeat('b',64),'ai-v2.1','PENDING','\x255044462d');
        RAISE EXCEPTION 'Duplicate compatible job was accepted';
    EXCEPTION WHEN unique_violation THEN
        NULL;
    END;
END $$;
ROLLBACK;
